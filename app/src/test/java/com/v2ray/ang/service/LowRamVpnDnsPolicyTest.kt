package com.v2ray.ang.service

import org.junit.Assert.assertEquals
import org.junit.Test

class LowRamVpnDnsPolicyTest {
    @Test fun addsRedundantResolversForDefaultPremiumTv() {
        assertEquals(listOf("1.1.1.1", "1.0.0.1", "8.8.8.8"),
            lowRamVpnDnsServers(listOf("1.1.1.1"), true, true))
    }

    @Test fun preservesCustomAndManualSettings() {
        val custom = listOf("9.9.9.9")
        assertEquals(custom, lowRamVpnDnsServers(custom, true, true))
        assertEquals(listOf("1.1.1.1"),
            lowRamVpnDnsServers(listOf("1.1.1.1"), false, true))
        assertEquals(listOf("1.1.1.1"),
            lowRamVpnDnsServers(listOf("1.1.1.1"), true, false))
    }
}
