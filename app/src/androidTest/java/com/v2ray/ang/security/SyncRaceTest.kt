package com.v2ray.ang.security

import android.app.Application
import android.net.ConnectivityManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import androidx.lifecycle.ViewModelStoreOwner
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.v2ray.ang.handler.EmeryAccessManager
import com.v2ray.ang.handler.EmeryAccessProfile
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.SkryonRegionPreference
import com.v2ray.ang.ui.premium.*
import com.v2ray.ang.ui.premium.vpn.*
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** Only for an empty, offline, read-only emulator. Use the unmodified debug app. */
@RunWith(AndroidJUnit4::class)
class SyncRaceTest {
    @Test fun delayedDeletionOnlyAppliesToCurrentCode() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("isolatedRace") == "1")
        check(Build.HARDWARE == "ranchu")
        val inst = InstrumentationRegistry.getInstrumentation()
        val app = inst.targetContext.applicationContext as Application
        val network = app.getSystemService(ConnectivityManager::class.java)
        check(network.activeNetwork == null)
        check(EmeryAccessManager.loadProfile() == null && MmkvManager.getSelectServer().isNullOrEmpty())
        check(MmkvManager.decodeSettingsString(SKRYON_ACTIVATION_CODE_PREF).isNullOrBlank())
        check(VpnRegionDirectoryCache.load().isEmpty() && SkryonRegionPreference.isRandom())

        // Test-only seam for this debug APK. Do not send requests to a real endpoint.
        val client = Class.forName("com.v2ray.ang.ui.premium.SkryonActivationClientKt")
            .getDeclaredMethod("getConfigSyncClient").apply { isAccessible = true }
            .invoke(null) as OkHttpClient
        val interceptors = OkHttpClient::class.java.getDeclaredField("interceptors")
            .apply { isAccessible = true }
        val original = client.interceptors
        val store = object : ViewModelStoreOwner { override val viewModelStore = ViewModelStore() }
        val arrivals = List(2) { CountDownLatch(1) }
        val replies = List(2) { CountDownLatch(1) }
        val sequence = AtomicInteger()
        val codes = listOf("QA-PREVIOUS", "QA-CURRENT")
        val transport = Interceptor { chain ->
            val request = chain.request()
            val n = sequence.getAndIncrement()
            check(request.url.encodedPath == "/api/config/sync" && request.method == "POST")
            check(!request.header("X-Emery-Signature").isNullOrBlank())
            val body = Buffer().also { checkNotNull(request.body).writeTo(it) }
            val json = JSONObject(body.readUtf8())
            check(json.getString("code") == codes[n] && json.getLong("revision") == 7L + n)
            arrivals[n].countDown()
            check(replies[n].await(10, TimeUnit.SECONDS))
            Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body("""{"ok":true,"changed":true,"revision":9,"server":null}""".toResponseBody())
                .build()
        }
        fun activate(n: Int) {
            EmeryAccessManager.saveProfile(EmeryAccessProfile(codes[n], true, false, "2030-01-01", "qa"))
            MmkvManager.encodeSettings(SKRYON_ACTIVATION_CODE_PREF, codes[n])
            MmkvManager.encodeSettings(SKRYON_CONFIG_REVISION_PREF, 7L + n)
            MmkvManager.encodeSettings(SKRYON_ACTIVATION_CONFIG_PREF, "vless://fixture$n")
            MmkvManager.encodeSettings(SKRYON_SERVER_ID_PREF, 20L + n)
        }
        try {
            interceptors.set(client, listOf(transport))
            check(client.interceptors.single() === transport)
            lateinit var vm: VpnMainViewModel
            inst.runOnMainSync {
                activate(0)
                VpnRegionDirectoryCache.save(listOf(VpnLocationOption(id = "21", title = "Fixture")))
                val factory = ViewModelProvider.AndroidViewModelFactory.getInstance(app)
                vm = ViewModelProvider(store, factory)[VpnMainViewModel::class.java]
            }
            assertTrue("first signed sync did not start", arrivals[0].await(12, TimeUnit.SECONDS))
            inst.runOnMainSync {
                activate(1)
                vm.onLocationSelected("21")
                vm.markRegionsUnverifiedAfterNetworkLoss()
            }
            assertEquals(21L, SkryonRegionPreference.pinnedServerId())
            assertEquals("21", vm.uiState.value.selectedLocation.id)
            assertEquals(VpnRegionAvailability.CHECKING, vm.uiState.value.selectedLocation.availability)
            Log.i("SkRaceQA", "PASS offline pin remains unverified")
            val start = SystemClock.elapsedRealtime()
            replies[0].countDown()
            assertTrue("superseded response blocked retry", arrivals[1].await(12, TimeUnit.SECONDS))
            assertEquals(codes[1], EmeryAccessManager.loadProfile()?.accessKey)
            assertEquals(8L, MmkvManager.decodeSettingsLong(SKRYON_CONFIG_REVISION_PREF, -1L))
            assertEquals("vless://fixture1", MmkvManager.decodeSettingsString(SKRYON_ACTIVATION_CONFIG_PREF))
            assertEquals(21L, MmkvManager.decodeSettingsLong(SKRYON_SERVER_ID_PREF, -1L))
            Log.i("SkRaceQA", "PASS stale deletion ignored, signed retry ms=" + (SystemClock.elapsedRealtime() - start))
            inst.runOnMainSync { vm.onLocationSelected(SkryonRegionPreference.RANDOM_REGION_ID) }
            assertTrue(vm.uiState.value.randomRegion && SkryonRegionPreference.isRandom())
            Log.i("SkRaceQA", "PASS random clears manual pin")
            replies[1].countDown()
            val deadline = SystemClock.elapsedRealtime() + 5000
            while (EmeryAccessManager.loadProfile() != null && SystemClock.elapsedRealtime() < deadline) {
                Thread.sleep(25)
            }
            assertNull(EmeryAccessManager.loadProfile())
            assertEquals(9L, MmkvManager.decodeSettingsLong(SKRYON_CONFIG_REVISION_PREF, -1L))
            assertEquals("", MmkvManager.decodeSettingsString(SKRYON_ACTIVATION_CONFIG_PREF))
            assertEquals(-1L, MmkvManager.decodeSettingsLong(SKRYON_SERVER_ID_PREF, -1L))
            assertEquals(2, sequence.get())
            assertNull(network.activeNetwork)
            Log.i("SkRaceQA", "PASS current deletion applied")
        } finally {
            inst.runOnMainSync { store.viewModelStore.clear() }
            replies.forEach { it.countDown() }
            interceptors.set(client, original)
            VpnRegionDirectoryCache.save(emptyList())
            SkryonRegionPreference.selectRandom()
            MmkvManager.encodeSettings(SKRYON_ACTIVATION_CODE_PREF, "")
            MmkvManager.encodeSettings(SKRYON_CONFIG_REVISION_PREF, -1L)
            clearActivatedSkryonConfig()
        }
    }
}
