package com.v2ray.ang.ui.premium.vpn

import org.junit.Assert.assertEquals
import org.junit.Test

class PantherVisualStateTest {
    @Test
    fun `online image follows actual VPN state`() {
        assertEquals(PantherVisualState.Disconnected, pantherVisualState(VpnConnectionState.Disconnected, true))
        assertEquals(PantherVisualState.Connecting, pantherVisualState(VpnConnectionState.Connecting, true))
        assertEquals(PantherVisualState.Connected, pantherVisualState(VpnConnectionState.Connected, true))
    }

    @Test
    fun `physical network loss takes visual precedence without changing VPN state`() {
        VpnConnectionState.entries.forEach {
            assertEquals(PantherVisualState.NoInternet, pantherVisualState(it, false))
        }
    }
}
