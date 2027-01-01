package com.v2ray.ang.security

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import com.v2ray.ang.handler.*
import com.v2ray.ang.receiver.BootReceiver
import com.v2ray.ang.ui.premium.syncSkryonConfig
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/** Opt in on a disposable, offline AVD with an empty app profile only. */
@RunWith(AndroidJUnit4::class)
class OfflineBootTest {
    @Test fun offlineSyncAndBootScheduling() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("isolatedBoot") == "1")
        check(Build.HARDWARE == "ranchu")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val network = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        check(network.activeNetwork == null) { "Guest has connectivity" }
        check(EmeryAccessManager.loadProfile() == null)
        check(!SkryonVpnConnectionIntent.isArmed())
        val manager = WorkManager.getInstance(context)
        val once = "skryon_vpn_auto_connect_once"
        val periodic = "skryon_vpn_auto_connect_periodic"
        fun active(name: String) = manager.getWorkInfosForUniqueWork(name)
            .get(5, TimeUnit.SECONDS).filterNot { it.state.isFinished }.map { it.id }
        fun boot(action: String = Intent.ACTION_BOOT_COMPLETED) {
            BootReceiver().onReceive(context, Intent(action))
            Thread.sleep(700)
        }
        check(active(once).isEmpty() && active(periodic).isEmpty())
        val key = "AVD-OFFLINE"
        try {
            EmeryAccessManager.saveProfile(EmeryAccessProfile(key,true,false,"2030-01-01","qa"))
            MmkvManager.encodeStartOnBoot(true)
            SkryonVpnConnectionIntent.markUserDisconnected()
            boot()
            assertTrue(active(once).isEmpty() && active(periodic).isEmpty())
            Log.i("SkOfflineQA","PASS manual OFF suppresses boot work")
            check(runCatching { InetAddress.getAllByName("skryon.ru") }.exceptionOrNull() is UnknownHostException)
            check(network.activeNetwork == null)
            EmeryDeviceIdentity.buildRequestProof("POST","/api/config/sync",key)
            val result = runBlocking { syncSkryonConfig(context,key,7) }
            assertFalse(result.ok)
            assertTrue(result.reason.isBlank() && result.config.isBlank() && result.error.isNotBlank())
            assertEquals(key, EmeryAccessManager.loadProfile()?.accessKey)
            Log.i("SkOfflineQA","PASS DNS unavailable, signed sync failed without deletion")
            SkryonVpnConnectionIntent.armForAutoStart()
            MmkvManager.encodeStartOnBoot(false)
            boot()
            assertTrue(active(once).isEmpty() && active(periodic).isEmpty())
            MmkvManager.encodeStartOnBoot(true)
            boot()
            val one = active(once)
            val recurring = active(periodic)
            assertEquals(1,one.size)
            assertEquals(1,recurring.size)
            boot(Intent.ACTION_MY_PACKAGE_REPLACED)
            assertEquals(one,active(once))
            assertEquals(recurring,active(periodic))
            assertFalse(SkryonVpnConnectionIntent.shouldRetry(false,false))
            Log.i("SkOfflineQA","PASS enabled boot queues work, replacement keeps same jobs")
            SkryonVpnConnectionIntent.markUserConnected()
            val started = checkNotNull(SkryonVpnConnectionIntent.markAutoConnectionStarting())
            assertTrue(SkryonVpnConnectionIntent.isConnectionAttemptCurrent(started))
            SkryonVpnConnectionIntent.markUserDisconnected()
            SkryonVpnAutoConnectScheduler.cancel(context)
            Thread.sleep(800)
            assertFalse(SkryonVpnConnectionIntent.isConnectionAttemptCurrent(started))
            assertFalse(SkryonVpnConnectionIntent.shouldRetry(true,false))
            assertTrue(active(once).isEmpty() && active(periodic).isEmpty())
            assertTrue(network.activeNetwork == null)
            Log.i("SkOfflineQA","PASS cancel invalidates attempt and clears pending jobs")
        } finally {
            SkryonVpnConnectionIntent.markUserDisconnected()
            SkryonVpnAutoConnectScheduler.cancel(context)
            MmkvManager.encodeStartOnBoot(false)
            EmeryAccessManager.clearSession()
        }
    }
}