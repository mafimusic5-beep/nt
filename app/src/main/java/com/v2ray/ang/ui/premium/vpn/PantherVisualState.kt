package com.v2ray.ang.ui.premium.vpn

import com.v2ray.ang.R

internal enum class PantherVisualState(val drawableId: Int, val description: String) {
    Disconnected(R.drawable.skryon_panther_disconnected, "VPN выключен"),
    Connecting(R.drawable.skryon_panther_connecting, "Подключение VPN"),
    Connected(R.drawable.skryon_panther_connected, "VPN подключён"),
    NoInternet(R.drawable.skryon_panther_no_internet, "Нет сети"),
}

// Pure presentation mapping: use the screen's existing physical-link signal.
// Never alter the service, session, connection state or retry decisions.
internal fun pantherVisualState(
    connectionState: VpnConnectionState,
    physicalLinkAvailable: Boolean,
): PantherVisualState = if (!physicalLinkAvailable) {
    PantherVisualState.NoInternet
} else {
    when (connectionState) {
        VpnConnectionState.Disconnected -> PantherVisualState.Disconnected
        VpnConnectionState.Connecting -> PantherVisualState.Connecting
        VpnConnectionState.Connected -> PantherVisualState.Connected
    }
}
