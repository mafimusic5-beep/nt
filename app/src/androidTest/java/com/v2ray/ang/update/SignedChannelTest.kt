package com.v2ray.ang.update

import android.util.Base64
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.security.KeyPairGenerator
import java.security.Signature

@RunWith(AndroidJUnit4::class)
class SignedChannelTest {
    @Test fun apkStreamMatchesDigestAndRejectsDamage() = kotlinx.coroutines.runBlocking {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val file = java.io.File.createTempFile("update-test", ".apk", ctx.cacheDir)
        try {
            val data = ByteArray(150000) { it.toByte() }
            val hash = java.security.MessageDigest.getInstance("SHA-256").digest(data).joinToString("") { "%02x".format(it) }
            val progress = mutableListOf<Int>()
            AndroidUpdates.copyVerified(data.inputStream(), data.size.toLong(), hash, file) { progress.add(it) }
            assertArrayEquals(data, file.readBytes())
            assertEquals(100, progress.last())
            data[0] = 4
            assertTrue(runCatching { AndroidUpdates.copyVerified(data.inputStream(), data.size.toLong(), hash, file) {} }.isFailure)
            assertTrue(runCatching { AndroidUpdates.copyVerified(data.inputStream(), data.size.toLong()+1, hash, file) {} }.isFailure)
        } finally { file.delete() }
    }

    @Test fun persistedRequirementSurvivesOfflineCheckWithoutChangingPreferences() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = java.io.File(ctx.noBackupFilesDir, "updates-" + AndroidUpdates.channel(ctx))
        dir.mkdirs()
        val marker = java.io.File(dir, Int.MAX_VALUE.toString())
        assertTrue(marker.createNewFile())
        try { assertTrue(AndroidUpdates.blocked(ctx)) } finally { marker.delete() }
        assertFalse(AndroidUpdates.blocked(ctx))
    }

    @Test fun signedPolicyIsBoundToDeviceChannelAndRelease() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val channel = AndroidUpdates.channel(ctx)
        val key = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
        fun b64(value: ByteArray) = Base64.encodeToString(value, Base64.NO_WRAP)
        fun sign(value: String) = b64(Signature.getInstance("SHA256withECDSA").run {
            initSign(key.private); update(value.toByteArray()); sign()
        })
        val digest = "a".repeat(64)
        val url = "https://updates.skryon.ru/v1/${channel}/download/${digest}"
        val text = "skryon-${channel}-update-v1\nversion_code=42\nversion=2.1.16\ndownload_url=${url}\nsha256=${digest}"
        val json = JSONObject().put("versionCode",42).put("version","2.1.16").put("downloadUrl",url)
            .put("sha256",digest).put("signature",sign(text))
        fun read(ch: String = channel) = AndroidUpdates.verify(json.toString().toByteArray(), ch, b64(key.public.encoded))
        assertFalse(read().critical)
        assertTrue(runCatching { read(if(channel=="android") "android-tv" else "android") }.isFailure)
        json.put("updateType","critical")
        assertTrue(runCatching { read() }.isFailure)
        json.put("policySignature",sign(text+"\nupdate_type=critical"))
        assertTrue(read().critical)
        json.put("versionCode",43)
        assertTrue(runCatching { read() }.isFailure)
    }
}
