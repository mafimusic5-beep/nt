package com.v2ray.ang.handler

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlinx.coroutines.launch

class SkryonVpnAcquireRetryTest {
    @Test
    fun `in progress assignment can complete without a second tap`() {
        for (reason in listOf(
            "assignment_install_in_progress",
            "assignment_maintenance_in_progress",
            "assignment_state_changed_retry",
            "traffic_policy_not_applied",
        )) {
            assertTrue(shouldRetrySkryonAcquire(reason, 0))
            assertTrue(shouldRetrySkryonAcquire(reason, 1))
            assertFalse(shouldRetrySkryonAcquire(reason, 2))
        }
    }

    @Test
    fun `ambiguous failures must not duplicate a possibly acquired lease`() {
        for (reason in listOf(
            "timeout", "http_500", "http_503", "invalid_session_response",
            "pool_backend_unreachable", "credential_install_failed",
            "invalid_or_expired_key", "device_mismatch", "device_replay_detected", "device_signature_invalid", "device_timestamp_invalid", "concurrent_limit_reached",
            null,
        )) {
            assertFalse(shouldRetrySkryonAcquire(reason, 0))
        }
    }

    @Test
    fun transportRecoveryIsBounded() {
        assertTrue(shouldRetrySkryonAcquire("network", 0))
        assertFalse(shouldRetrySkryonAcquire("network", 1))
        assertFalse(shouldRetrySkryonAcquire("network", 2))
    }

    @Test
    fun lostResponseRecoversWithoutSecondClick() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val waits = mutableListOf<Long>()
        val result = retrySkryonAcquire(wait = { waits.add(it); Unit }) {
            calls++
            if (calls == 1) Result.failure(IllegalStateException("network")) else Result.success("same-device-lease")
        }
        org.junit.Assert.assertEquals("same-device-lease", result.getOrThrow())
        org.junit.Assert.assertEquals(2, calls)
        org.junit.Assert.assertEquals(listOf(2000L), waits)
    }

    @Test
    fun temporaryPolicyAcknowledgementFailureRecovers() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val waits = mutableListOf<Long>()
        val result = retrySkryonAcquire(wait = { waits.add(it); Unit }) {
            calls++
            if (calls == 1) {
                Result.failure(IllegalStateException("traffic_policy_not_applied"))
            } else {
                Result.success("confirmed-policy-config")
            }
        }
        org.junit.Assert.assertEquals("confirmed-policy-config", result.getOrThrow())
        org.junit.Assert.assertEquals(2, calls)
        org.junit.Assert.assertEquals(listOf(1_000L), waits)
    }

    @Test
    fun persistentOutageStopsAfterOneRetry() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val result = retrySkryonAcquire<String>(wait = {}) {
            calls++
            Result.failure(IllegalStateException("network"))
        }
        assertTrue(result.isFailure)
        org.junit.Assert.assertEquals(2, calls)
    }

    @Test
    fun securityFailureIsNeverRetried() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val result = retrySkryonAcquire<String>(wait = { error("must not retry") }) {
            calls++
            Result.failure(IllegalStateException("device_replay_detected"))
        }
        assertTrue(result.isFailure)
        org.junit.Assert.assertEquals(1, calls)
    }

    @Test
    fun cancellationDuringBackoffPreventsRetry() = kotlinx.coroutines.runBlocking {
        var calls = 0
        val job = launch {
            retrySkryonAcquire<String>(wait = { kotlinx.coroutines.awaitCancellation() }) {
                calls++
                Result.failure(IllegalStateException("network"))
            }
        }
        kotlinx.coroutines.yield()
        job.cancel()
        job.join()
        org.junit.Assert.assertEquals(1, calls)
    }
}
