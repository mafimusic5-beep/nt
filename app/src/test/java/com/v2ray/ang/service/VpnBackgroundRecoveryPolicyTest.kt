package com.v2ray.ang.service

import org.junit.Assert.*
import org.junit.Test

class VpnBackgroundRecoveryPolicyTest {
    private fun recover(
        rounds: Int = 3, duration: Long = 45_000L, validated: Boolean = true,
        renewals: Int = 2, age: Long = 10_000L, armed: Boolean = true,
        cooldown: Boolean = true,
    ) = shouldRecoverBackgroundTraffic(rounds, duration, validated, renewals, age, armed, cooldown)

    @Test fun sustainedStallWithHealthySignedControlPlaneRecovers() = assertTrue(recover())
    @Test fun transientFailureKeepsTunnel() {
        assertFalse(recover(rounds = 2))
        assertFalse(recover(duration = 44_999L))
    }
    @Test fun unstableOrAbsentNetworkDoesNotRestart() {
        assertFalse(recover(validated = false))
        assertFalse(recover(renewals = 1))
        assertFalse(recover(age = 20_001L))
        assertFalse(recover(age = -1L))
    }
    @Test fun manualOffAndCooldownPreventRestart() {
        assertFalse(recover(armed = false))
        assertFalse(recover(cooldown = false))
    }
}
