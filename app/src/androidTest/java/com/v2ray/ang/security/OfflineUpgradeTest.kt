package com.v2ray.ang.security

import android.net.ConnectivityManager
import android.os.Build
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkInfo
import androidx.work.WorkManager
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.*
import com.v2ray.ang.ui.premium.SKRYON_ACTIVATION_CODE_PREF
import com.v2ray.ang.ui.premium.SKRYON_CONFIG_REVISION_PREF
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.TimeUnit

/** Paired with an external runner which replaces the package and reboots the guest. */
@RunWith(AndroidJUnit4::class)
class OfflineUpgradeTest {
    @Test fun checkPhase() {
        val phase = InstrumentationRegistry.getArguments().getString("isolatedUpgrade")
        assumeTrue(phase != null)
        check(Build.HARDWARE == "ranchu")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val network = context.getSystemService(ConnectivityManager::class.java)
        check(network.activeNetwork == null)
        val version = context.packageManager.getPackageInfo(context.packageName, 0).versionName
        val key = "AVD-UPGRADE"
        if (phase == "prepare") {
            check(version == "2.1.15")
            check(MmkvManager.decodeSettingsString(AppConfig.PREF_EMERY_ACCESS_KEY).isNullOrEmpty())
            // Persist only synthetic data. No dependency on newer client APIs in this phase.
            MmkvManager.encodeSettings(AppConfig.PREF_EMERY_ACCESS_KEY, key)
            MmkvManager.encodeSettings(AppConfig.PREF_EMERY_EXPIRES_AT, "2030-01-01")
            MmkvManager.encodeSettings(AppConfig.PREF_EMERY_PLAN_NAME, "qa")
            MmkvManager.encodeSettings(AppConfig.PREF_EMERY_VPN_ENABLED, true)
            MmkvManager.encodeSettings(SKRYON_ACTIVATION_CODE_PREF, key)
            MmkvManager.encodeSettings(SKRYON_CONFIG_REVISION_PREF, 7L)
            MmkvManager.encodeSettings("SKRYON_USER_PINNED_REGION_ID", 21L)
            MmkvManager.encodeSettings("SKRYON_USER_REQUESTED_VPN", true)
            MmkvManager.encodeStartOnBoot(true)
            Log.i("SkUpgradeQA", "PASS prepare $version")
            return
        }
        check(version == "2.1.20-qa")
        assertEquals(key, EmeryAccessManager.loadProfile()?.accessKey)
        assertEquals(key, MmkvManager.decodeSettingsString(SKRYON_ACTIVATION_CODE_PREF))
        assertEquals(7L, MmkvManager.decodeSettingsLong(SKRYON_CONFIG_REVISION_PREF, -1L))
        assertEquals(21L, SkryonRegionPreference.pinnedServerId())
        assertTrue(MmkvManager.decodeStartOnBoot())
        assertFalse(SkryonVpnConnectionIntent.isVpnServiceAlive())
        val manager = WorkManager.getInstance(context)
        val jobs = listOf("once", "periodic", "network_ready")
        fun active(suffix: String) = manager.getWorkInfosForUniqueWork("skryon_vpn_auto_connect_$suffix")
            .get(5, TimeUnit.SECONDS).filterNot { it.state.isFinished }
        if (phase == "off") {
            assertFalse(SkryonVpnConnectionIntent.isArmed())
            assertTrue(jobs.all { active(it).isEmpty() })
            Log.i("SkUpgradeQA", "PASS off $version no active jobs")
            return
        }
        check(phase == "replaced" || phase == "boot")
        assertTrue(SkryonVpnConnectionIntent.isArmed())
        for (name in jobs.take(2)) {
            val item = active(name).single()
            assertEquals(WorkInfo.State.ENQUEUED, item.state)
            assertEquals(0, item.runAttemptCount)
        }
        // Leave the intent armed after replacement but clear both queues to prove
        // a real reboot creates fresh work. Explicitly turn it off after boot.
        if (phase == "boot") SkryonVpnConnectionIntent.markUserDisconnected()
        jobs.forEach { manager.cancelUniqueWork("skryon_vpn_auto_connect_$it").result.get(5, TimeUnit.SECONDS) }
        assertTrue(jobs.all { active(it).isEmpty() })
        assertNull(network.activeNetwork)
        Log.i("SkUpgradeQA", "PASS $phase $version profile intact, 2 queued jobs, 0 attempts")
    }
}
