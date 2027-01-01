package com.v2ray.ang.network

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CancellationException

class VpnSessionHttpTest {
    private val request = Request.Builder().url("https://example.invalid/api/vpn/session/acquire").build()

    private fun response(status: Int, body: String, mime: String = "application/json"): Response =
        Response.Builder()
            .request(request)
            .protocol(Protocol.HTTP_1_1)
            .code(status)
            .message("test")
            .body(body.toResponseBody(mime.toMediaType()))
            .build()

    private fun acquire(status: Int, body: String, mime: String = "application/json", trace: (String) -> Unit = {}):
        Result<EmeryBackendClient.ConnectPayload> =
        VpnSessionHttp.execute({ response(status, body, mime) }) { VpnSessionHttp.acquire(it, 2, trace) }

    private fun control(status: Int, body: String, mime: String = "application/json"): Result<Unit> =
        VpnSessionHttp.execute({ response(status, body, mime) }) { VpnSessionHttp.control(it) {} }

    private fun reason(result: Result<*>): String? {
        assertTrue("expected failure", result.isFailure)
        return result.exceptionOrNull()?.message
    }

    @Test fun nonObjectHttp500ReproducesTclFailureWithoutThrowing() {
        for ((body, mime) in listOf(
            "Internal Server Error" to "text/plain",
            "\"Internal Server Error\"" to "application/json",
            "<html>gateway error</html>" to "text/html",
            "" to "application/json",
            "[]" to "application/json",
            "null" to "application/json",
            "{bad-json" to "application/json",
        )) {
            assertEquals("http_500", reason(acquire(500, body, mime)))
            assertEquals("http_500", reason(control(500, body, mime)))
        }
    }

    @Test fun validSuccessPreservesServerConfigAndLeaseFields() {
        val result = acquire(200, """{"ok":true,"server_id":2,"city":"Istanbul","import_text":"test-config","session_id":"0123456789abcdef","active_connections":2,"connections_limit":3}""")
        val payload = result.getOrThrow()
        assertEquals(2L, payload.serverId)
        assertEquals("Istanbul", payload.city)
        assertEquals("test-config", payload.importText)
        assertEquals("0123456789abcdef", payload.sessionId)
        assertEquals(2, payload.activeConnections)
        assertEquals(3, payload.connectionsLimit)
        assertTrue(control(200, """{"ok":true,"expires_at_epoch":1234}""").isSuccess)
        assertTrue(control(200, """{"ok":true,"cleanup_pending":true}""").isSuccess)
    }

    @Test fun malformedSuccessIsNeverAValidLeaseOrHeartbeat() {
        for (body in listOf(
            "", "\"not-an-object\"", "[]", "true", "null", "{}",
            """{"ok":false}""",
            """{"ok":"true"}""",
            """{"ok":true,"import_text":"","session_id":"0123456789abcdef"}""",
            """{"ok":true,"import_text":"test-config","session_id":"short"}""",
            """{"ok":true,"import_text":"test-config","session_id":"0123456789abcdef","server_id":-2}""",
            """{"ok":true,"import_text":"test-config","session_id":"0123456789abcdef","server_id":"invalid"}""",
        )) {
            assertEquals("invalid_session_response", reason(acquire(200, body)))
        }
        for (body in listOf("{}", "{\"ok\":false}", "\"ok\"", "null", "")) {
            assertEquals("invalid_session_response", reason(control(200, body)))
        }
        assertEquals("invalid_session_response", reason(acquire(200, """{"ok":true,"import_text":"test-config","session_id":"0123456789abcdef"}""", "text/html")))
    }

    @Test fun knownAuthAndProvisioningFailuresPreserveProtocolReasons() {
        assertEquals("device_signature_invalid", reason(acquire(401, """{"ok":false,"reason":"device_signature_invalid"}""")))
        assertEquals("invalid_or_expired_key", reason(acquire(401, "Denied", "text/plain")))
        assertEquals("server_not_found", reason(acquire(404, "Not Found", "text/plain")))
        assertEquals("server_config_unavailable", reason(acquire(409, "")))
        assertEquals("assignment_install_in_progress", reason(acquire(409, """{"ok":false,"reason":"assignment_install_in_progress"}""")))
        assertEquals("traffic_policy_not_applied", reason(acquire(503, """{"ok":false,"error":"traffic_policy_not_applied"}""")))
        assertEquals("vpn_session_expired", reason(control(409, """{"ok":false,"detail":"vpn_session_expired"}""")))
        assertEquals("concurrent_limit_reached", reason(acquire(409, """{"ok":false,"reason":"concurrent_limit_reached"}""")))
    }

    @Test fun logsHaveOnlyStatusTypeAndShapeNeverRawBodiesOrCredentials() {
        val traces = mutableListOf<String>()
        val secret = "sensitive-test-token"
        assertEquals("http_500", reason(acquire(500, """{"ok":false,"reason":"$secret","message":"$secret"}""", trace = traces::add)))
        assertEquals(listOf("status=500 type=application/json shape=object"), traces)
        assertFalse(traces.joinToString().contains(secret))
        traces.clear()
        assertEquals("http_500", reason(acquire(500, "x".repeat(1024 * 1024 + 1), "text/plain", traces::add)))
        assertEquals(listOf("status=500 type=text/plain shape=oversize"), traces)
    }

    @Test fun networkTimeoutAndKnownHttpStatusStayDistinct() {
        assertEquals("network", reason(VpnSessionHttp.execute<Unit>({ throw IOException("secret") }) { error("must not decode") }))
        assertEquals("timeout", reason(VpnSessionHttp.execute<Unit>({ throw InterruptedIOException("secret") }) { error("must not decode") }))
        assertEquals("invalid_or_expired_key", reason(VpnSessionHttp.execute<Unit>({ response(401, "") }) { throw IOException("secret") }))
        assertEquals("http_500", reason(VpnSessionHttp.execute<Unit>({ response(500, "") }) { throw IOException("secret") }))
    }

    @Test fun cancellationIsNotConvertedToARecoverableFailure() {
        val cancellation = CancellationException("cancelled")
        try {
            VpnSessionHttp.execute<Unit>({ throw cancellation }) { error("must not decode") }
            fail("Cancellation must propagate")
        } catch (e: CancellationException) {
            assertSame(cancellation, e)
        }
    }

    @Test fun denialCannotBeTurnedIntoARetryByAnInconsistentBody() {
        assertEquals("invalid_or_expired_key",
            reason(acquire(401, """{"ok":false,"reason":"assignment_install_in_progress"}""")))
        assertEquals("http_403",
            reason(control(403, """{"ok":false,"reason":"vpn_session_expired"}""")))
        assertEquals("device_not_registered",
            reason(acquire(403, """{"ok":false,"reason":"device_not_registered"}""")))
    }

    @Test fun serverErrorCannotRevokeOrReplaceAnExistingLease() {
        for (code in listOf("expired", "blocked", "device_not_registered", "vpn_session_mismatch")) {
            val body = """{"ok":false,"reason":"$code"}"""
            assertEquals("http_503", reason(control(503, body)))
            assertEquals("http_503", reason(acquire(503, body)))
        }
    }
}
