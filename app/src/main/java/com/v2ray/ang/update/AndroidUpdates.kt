package com.v2ray.ang.update

import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.util.Base64
import com.v2ray.ang.handler.SkryonVpnConnectionIntent
import com.v2ray.ang.handler.V2RayServiceManager
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.KeyFactory
import java.security.MessageDigest
import java.security.Signature
import java.security.spec.X509EncodedKeySpec

internal data class Offer(val code: Int, val version: String, val url: String, val sha: String, val critical: Boolean)

internal object AndroidUpdates {
    private const val HOST = "https://updates.skryon.ru/v1/"
    private const val KEY = "MFkwEwYHKoZIzj0CAQYIKoZIzj0DAQcDQgAETxGHQgaATere1BFfKQLU9gZzvqesNsAtZoo+0YDYhn/gfPdhvh/ooV+b4WeAlSL+e35ODRckNozzr/uc9HJs9w=="
    private const val MAX_APK = 512L * 1024 * 1024
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var observedMinimum = 0
    @Volatile var latestRequired: Offer? = null
        private set
    private var pending: Deferred<Offer?>? = null
    private val required = MutableStateFlow(false)
    val mandatory = required.asStateFlow()
    val postponed = mutableSetOf<Int>() // foreground UI thread; reset at process exit
    internal fun channel(c: Context) = if (c.packageManager.hasSystemFeature(PackageManager.FEATURE_LEANBACK) ||
        (c.resources.configuration.uiMode and Configuration.UI_MODE_TYPE_MASK) == Configuration.UI_MODE_TYPE_TELEVISION)
        "android-tv" else "android"

    @Suppress("DEPRECATION")
    private fun installed(c: Context) = c.packageManager.getPackageInfo(c.packageName, 0).versionCode
    private fun directory(c: Context) = File(c.noBackupFilesDir, "updates-" + channel(c))
    private fun floor(c: Context): Int {
        val dir = directory(c)
        val entries = dir.list()
        if (entries == null && dir.exists()) return Int.MAX_VALUE
        return maxOf(observedMinimum, entries?.mapNotNull { it.toIntOrNull() }?.maxOrNull() ?: 0)
    }
    fun blocked(c: Context) = floor(c) > installed(c)

    private fun connection(url: String, timeout: Int) = (URL(url).openConnection() as HttpURLConnection).apply {
        instanceFollowRedirects = false
        connectTimeout = timeout
        readTimeout = timeout
        useCaches = false
        setRequestProperty("Accept-Encoding", "identity")
    }

    internal fun verify(raw: ByteArray, platform: String, key: String = KEY): Offer {
        val json = JSONObject(raw.toString(Charsets.UTF_8))
        val code = json.get("versionCode") as? Int ?: error("Invalid APK version code")
        val version = json.getString("version")
        val sha = json.getString("sha256")
        val url = json.getString("downloadUrl")
        require(code > 0 && version.matches(Regex("""\d+\.\d+\.\d+""")) &&
            sha.matches(Regex("[0-9a-f]{64}")) && url == "${HOST}${platform}/download/${sha}")
        val canonical = "skryon-${platform}-update-v1\nversion_code=${code}\nversion=${version}\ndownload_url=${url}\nsha256=${sha}"
        val pub = KeyFactory.getInstance("EC").generatePublic(X509EncodedKeySpec(Base64.decode(key, Base64.DEFAULT)))
        fun validate(text: String, field: String) {
            require(Signature.getInstance("SHA256withECDSA").run {
                initVerify(pub); update(text.toByteArray()); verify(Base64.decode(json.getString(field), Base64.DEFAULT))
            })
        }
        validate(canonical, "signature")
        val critical = json.has("updateType") || json.has("policySignature")
        if (critical) {
            require(json.getString("updateType") == "critical")
            validate("${canonical}\nupdate_type=critical", "policySignature")
        }
        return Offer(code, version, url, sha, critical)
    }

    suspend fun check(context: Context): Offer? {
        val c = context.applicationContext
        if (c.packageName != "com.skryon.shield") return null
        val task = synchronized(this) {
            pending?.takeUnless { it.isCompleted } ?: scope.async { fetch(c) }.also { pending = it }
        }
        return task.await()
    }

    private fun fetch(c: Context): Offer? {
        val platform = channel(c)
        val offer = runCatching {
            val http = connection(HOST + platform + "/latest", 4500)
            try {
                if (http.responseCode != 200) return@runCatching null
                val raw = ByteArrayOutputStream()
                http.inputStream.use { input ->
                    val buf = ByteArray(4096)
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        require(raw.size() + n <= 12288)
                        raw.write(buf, 0, n)
                    }
                }
                verify(raw.toByteArray(), platform)
            } finally { http.disconnect() }
        }.getOrNull()?.takeIf { it.code > installed(c) }
        val wasBlocked = blocked(c)
        if (offer?.critical == true) {
            observedMinimum = maxOf(observedMinimum, offer.code)
            val dir = directory(c)
            try {
                dir.mkdirs()
                File(dir, offer.code.toString()).createNewFile()
            } catch (e: java.io.IOException) {
                android.util.Log.e("SkryonUpdate", "Could not persist minimum version", e)
            }
        }
        val locked = blocked(c)
        if (locked && offer != null && offer.code >= floor(c)) latestRequired = offer
        required.value = locked
        if (locked && (!wasBlocked || SkryonVpnConnectionIntent.isVpnServiceAlive())) V2RayServiceManager.stopVService(c)
        return offer?.takeIf { it.code >= floor(c) }
    }

    internal suspend fun copyVerified(inputStream: InputStream, total: Long, expectedSha: String, file: File,
                                      onBytes: (Long, Long) -> Unit = { _, _ -> }, progress: (Int) -> Unit) {
        require(total in 1..MAX_APK)
        val digest = MessageDigest.getInstance("SHA-256")
        var bytes = 0L
        var last = -1
        inputStream.use { input -> file.outputStream().use { out ->
            val buf = ByteArray(65536)
            while (true) {
                currentCoroutineContext().ensureActive()
                val n = input.read(buf)
                if (n < 0) break
                bytes += n
                require(bytes <= total)
                digest.update(buf, 0, n); out.write(buf, 0, n)
                val percent = (100 * bytes / total).toInt()
                if (percent != last) { last = percent; progress(percent); onBytes(bytes, total) }
            }
        } }
        require(bytes == total && digest.digest().joinToString("") { "%02x".format(it) } == expectedSha)
    }

    @Suppress("DEPRECATION")
    suspend fun download(c: Context, offer: Offer, onBytes: (Long, Long) -> Unit = { _, _ -> }, progress: (Int) -> Unit): File = withContext(Dispatchers.IO) {
        require(offer.code > installed(c) && offer.code >= floor(c))
        val http = connection(offer.url, 20000)
        val file = File.createTempFile("skryon-update-", ".apk", c.cacheDir)
        try {
            require(http.responseCode == 200)
            val total = http.getHeaderField("Content-Length")?.toLongOrNull() ?: -1L
            require(total in 1..MAX_APK)
            copyVerified(http.inputStream, total, offer.sha, file, onBytes, progress)
            val pm = c.packageManager
            val archive = requireNotNull(pm.getPackageArchiveInfo(file.path, PackageManager.GET_SIGNATURES))
            val local = pm.getPackageInfo(c.packageName, PackageManager.GET_SIGNATURES)
            val signers = local.signatures.orEmpty().toSet()
            require(archive.packageName == local.packageName && archive.versionCode == offer.code &&
                archive.versionName == offer.version && archive.versionCode > local.versionCode &&
                signers.isNotEmpty() && signers == archive.signatures.orEmpty().toSet() && offer.code >= floor(c))
            file
        } catch (e: Throwable) { file.delete(); throw e } finally { http.disconnect() }
    }
}
