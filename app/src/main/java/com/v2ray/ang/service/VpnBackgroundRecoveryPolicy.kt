package com.v2ray.ang.service

/** Restart only after prolonged total probe failure despite a healthy,
 * recently authenticated control plane. User preference and a persistent
 * cooldown prevent automatic reconnect storms.
 */
internal fun shouldRecoverBackgroundTraffic(
    failedRounds: Int,
    failureDurationMs: Long,
    physicalValidated: Boolean,
    consecutiveSignedRenewals: Int,
    lastSignedRenewalAgeMs: Long,
    autoRecoveryAllowed: Boolean,
    cooldownElapsed: Boolean,
): Boolean = failedRounds >= 3 && failureDurationMs >= 45_000L &&
    physicalValidated && consecutiveSignedRenewals >= 2 &&
    lastSignedRenewalAgeMs in 0..20_000L && autoRecoveryAllowed && cooldownElapsed
