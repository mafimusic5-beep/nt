package com.v2ray.ang.service

// Only extend Skryon's stock resolver on low-memory devices. Explicit custom
// DNS remains untouched; all three DNS destinations use the existing VPN route.
internal fun lowRamVpnDnsServers(
    configured: List<String>,
    lowRam: Boolean,
    premium: Boolean,
): List<String> =
    if (lowRam && premium && configured == listOf("1.1.1.1")) {
        listOf("1.1.1.1", "1.0.0.1", "8.8.8.8")
    } else configured
