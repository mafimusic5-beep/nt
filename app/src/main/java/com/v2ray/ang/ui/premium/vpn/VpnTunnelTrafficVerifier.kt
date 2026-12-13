package com.v2ray.ang.ui.premium.vpn

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.SettingsManager
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.Socket
import java.net.URL
import javax.net.ssl.HttpsURLConnection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

internal data class VpnTunnelProbe(
    val ok: Boolean,
    val attempt: Int,
    val stage: String,
    val reason: String,
)

/**
 * Try the dedicated health endpoint first, then the main Skryon site.
 * A 404 on /health must not be confused with a broken VPN tunnel.
 * Both requests still travel through the local SOCKS proxy.
 */
internal fun probeSkryonEndpoints(
    attempt: Int,
    probe: (String, Int, String) -> VpnTunnelProbe,
    onProbe: (VpnTunnelProbe) -> Unit = {},
): VpnTunnelProbe {
    var last = VpnTunnelProbe(false, attempt, "traffic", "no_probe_endpoint")
    for ((index, url) in SKRYON_PROBE_URLS.withIndex()) {
        val stage = if (index == 0) "skryon_health_via_socks" else "skryon_home_via_socks"
        val result = probe(url, attempt, stage)
        onProbe(result)
        if (result.ok) {
            return VpnTunnelProbe(true, attempt, "traffic", "vpn_https_verified_via_socks")
        }
        last = result
    }
    return last
}

internal val SKRYON_PROBE_URLS: List<String> =
    listOf("https://skryon.ru/health", "https://skryon.ru/")

internal class VpnTunnelTrafficVerifier(context: Context) {
    private val connectivityManager =
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager

    suspend fun verify(onProbe: (VpnTunnelProbe) -> Unit = {}): VpnTunnelProbe = withContext(Dispatchers.IO) {
        val manager = connectivityManager
            ?: return@withContext VpnTunnelProbe(false, 0, "network", "connectivity_manager_unavailable")

        var last = VpnTunnelProbe(false, 0, "network", "vpn_network_not_found")
        for (attempt in 1..MAX_ATTEMPTS) {
            if (findVpnNetwork(manager) == null) {
                last = VpnTunnelProbe(false, attempt, "vpn_network", "vpn_network_not_found")
                onProbe(last)
                delay(RETRY_DELAY_MS)
                continue
            }

            val socksFailure = checkLocalSocks(attempt)
            if (socksFailure != null) {
                last = socksFailure
                onProbe(last)
                delay(RETRY_DELAY_MS)
                continue
            }

            val result = probeSkryonEndpoints(
                attempt = attempt,
                probe = { url, number, stage -> probeThroughLocalSocks(url, number, stage) },
                onProbe = onProbe,
            )
            if (result.ok) return@withContext result

            last = result
            delay(RETRY_DELAY_MS)
        }
        last
    }

    /** Background checks use the existing SOCKS path, without recreating the TUN.
     * A failure of just one origin is not evidence that the tunnel is broken.
     */
    suspend fun backgroundRound(): Pair<VpnTunnelProbe, VpnTunnelProbe> = withContext(Dispatchers.IO) {
        val primary = probeThroughLocalSocks(SKRYON_PROBE_URLS[0], 1, "background_primary", 5_000, 7_000)
        val skryon = if (primary.reason in setOf("http_404", "http_405")) {
            probeThroughLocalSocks(SKRYON_PROBE_URLS[1], 1, "background_fallback", 5_000, 7_000)
        } else {
            primary
        }
        val independent = probeThroughLocalSocks(
            "https://www.google.com/generate_204", 1, "background_independent", 5_000, 7_000,
        )
        skryon to independent
    }

    // Unlike the traffic probe, this checks for a TUN even without internet.
    // null means Android did not provide a reliable answer, not that it died.
    fun vpnTransportPresent(): Boolean? = runCatching {
        val manager = connectivityManager ?: return@runCatching null
        manager.allNetworks.any { network ->
            manager.getNetworkCapabilities(network)
                ?.hasTransport(NetworkCapabilities.TRANSPORT_VPN) == true
        }
    }.getOrNull()

    private fun findVpnNetwork(manager: ConnectivityManager): Network? {
        return manager.allNetworks.firstOrNull { network ->
            val capabilities = manager.getNetworkCapabilities(network) ?: return@firstOrNull false
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN) &&
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
        }
    }

    private fun checkLocalSocks(attempt: Int): VpnTunnelProbe? {
        return try {
            Socket().use { socket ->
                socket.connect(
                    InetSocketAddress(AppConfig.LOOPBACK, SettingsManager.getSocksPort()),
                    SOCKS_CONNECT_TIMEOUT_MS,
                )
            }
            null
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            VpnTunnelProbe(
                ok = false,
                attempt = attempt,
                stage = "local_socks",
                reason = "socks_unreachable:${safeReason(error)}",
            )
        }
    }

    private fun probeThroughLocalSocks(
        url: String,
        attempt: Int,
        stage: String,
        connectTimeoutMs: Int = CONNECT_TIMEOUT_MS,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
    ): VpnTunnelProbe {
        val proxy = Proxy(
            Proxy.Type.SOCKS,
            InetSocketAddress(AppConfig.LOOPBACK, SettingsManager.getSocksPort()),
        )
        val connection = try {
            URL(url).openConnection(proxy) as? HttpsURLConnection
                ?: return VpnTunnelProbe(false, attempt, stage, "not_https_connection")
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            return VpnTunnelProbe(false, attempt, stage, "open_failed:${safeReason(error)}")
        }

        return try {
            connection.connectTimeout = connectTimeoutMs
            connection.readTimeout = readTimeoutMs
            connection.requestMethod = "GET"
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.setRequestProperty("Cache-Control", "no-cache")
            connection.setRequestProperty("Connection", "close")
            connection.setRequestProperty("User-Agent", "Skryon-VPN-Probe/3")

            val code = connection.responseCode
            if (code in 200..299) {
                connection.inputStream.use { input ->
                    val buffer = ByteArray(64)
                    input.read(buffer)
                }
                VpnTunnelProbe(true, attempt, stage, "http_$code")
            } else {
                VpnTunnelProbe(false, attempt, stage, "http_$code")
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: java.net.UnknownHostException) {
            VpnTunnelProbe(false, attempt, stage, "dns_failed")
        } catch (error: Exception) {
            VpnTunnelProbe(false, attempt, stage, "request_failed:${safeReason(error)}")
        } finally {
            connection.disconnect()
        }
    }

    private fun safeReason(error: Exception): String {
        val parts = mutableListOf<String>()
        var current: Throwable? = error
        var depth = 0
        while (current != null && depth < MAX_CAUSE_DEPTH) {
            val type = current.javaClass.simpleName
                .replace(Regex("[^A-Za-z0-9_-]"), "")
                .take(48)
                .ifBlank { "Exception" }
            val message = current.message.orEmpty()
                .replace(Regex("[^A-Za-z0-9 ._:/-]"), " ")
                .replace(Regex("\\s+"), "_")
                .take(96)
                .trim('_')
            parts += if (message.isBlank()) type else "${type}_${message}"
            current = current.cause
            depth += 1
        }
        return parts.joinToString("__cause_").take(320).ifBlank { "exception" }
    }

    private companion object {
        // Android may expose TRANSPORT_VPN after the core has already signalled start.
        // Eight 200-ms checks give the first cold start only ~1.6 seconds to settle.
        // The ViewModel's 12-second tunnel-verification timeout is the overall bound.
        const val MAX_ATTEMPTS = 40
        const val RETRY_DELAY_MS = 200L
        const val SOCKS_CONNECT_TIMEOUT_MS = 1_000
        const val CONNECT_TIMEOUT_MS = 2_500
        const val READ_TIMEOUT_MS = 2_500
        const val MAX_CAUSE_DEPTH = 4
    }
}
