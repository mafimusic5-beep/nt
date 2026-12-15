package com.v2ray.ang.ui.premium.vpn

/** A failed traffic probe is not permission to tear down an already running Android TUN. */
internal fun shouldRetainVpnAfterProbeFailure(
    daemonRunning: Boolean,
    serviceHeartbeatAlive: Boolean,
    userWantsVpn: Boolean,
    stopRequested: Boolean,
): Boolean = daemonRunning && serviceHeartbeatAlive && userWantsVpn && !stopRequested

/**
 * Only a missing service heartbeat AND a failed direct core-state query prove
 * that a previously verified VPN is no longer alive. Never guess from a
 * failed HTTPS probe or stop a functioning tunnel to check it.
 */
internal fun shouldReportUnexpectedVpnStop(
    wasConnected: Boolean,
    serviceHeartbeatAlive: Boolean,
    coreRespondedRunning: Boolean,
    userWantsVpn: Boolean,
    stopRequested: Boolean,
): Boolean = wasConnected && !serviceHeartbeatAlive && !coreRespondedRunning &&
    userWantsVpn && !stopRequested

/** Reuse a live TUN, but do not mistake a persisted pulse for a live daemon.
 * A fresh core reply or a new heartbeat proves liveness even when Android
 * hides its own VPN network or the physical network is offline.
 */
internal fun shouldResumeExistingVpnTunnel(
    serviceAlive: Boolean,
    sessionPresent: Boolean,
    stopRequested: Boolean,
    coreRespondedRunning: Boolean?,
    vpnTransportPresent: Boolean?,
    heartbeatAdvanced: Boolean,
): Boolean = sessionPresent && !stopRequested && (
    coreRespondedRunning == true || heartbeatAdvanced ||
        (coreRespondedRunning == null && serviceAlive && vpnTransportPresent == true)
    )

/** Retry indefinitely but at a bounded rate until traffic is actually verified or the user stops. */
internal fun vpnProbeRetryDelayMs(failedChecks: Int): Long {
    val exponent = (failedChecks.coerceAtLeast(1) - 1).coerceAtMost(4)
    return (2_000L shl exponent).coerceAtMost(30_000L)
}