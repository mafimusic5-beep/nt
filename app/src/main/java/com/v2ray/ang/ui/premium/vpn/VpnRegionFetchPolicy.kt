package com.v2ray.ang.ui.premium.vpn

/** Transport-only retries for the PUBLIC directory; never bypasses session/device validation. */
internal object VpnRegionFetchPolicy {
    // Cold television Wi-Fi and first DNS/TLS handshake can exceed six seconds.
    // Fast responses still return immediately; retry only transport failures.
    const val REQUEST_TIMEOUT_MS = 6_500L
    const val RETRY_DELAY_MS = 350L
    const val MAX_ATTEMPTS = 2
    const val STATUS_MAX_AGE_MS = 30_000L

    fun shouldRetry(error: Throwable?, attemptIndex: Int): Boolean {
        if (attemptIndex >= MAX_ATTEMPTS - 1) return false
        return error?.message !in setOf("http_400", "http_401", "http_403", "http_404", "http_426")
    }

    /** Valid only in this process, until a network-loss event invalidates it. */
    fun isFresh(fetchedAtMillis: Long, nowMillis: Long): Boolean =
        fetchedAtMillis > 0L && nowMillis >= fetchedAtMillis &&
            nowMillis - fetchedAtMillis <= STATUS_MAX_AGE_MS
}
