package com.v2ray.ang.security

import android.os.Build
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.v2ray.ang.handler.RegionalPolicyManager
import com.v2ray.ang.handler.RegionalPolicyMode
import com.v2ray.ang.service.vpnImportFingerprint
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.net.HttpURLConnection
import java.net.Proxy
import java.net.URL
import java.util.UUID

/** Android's real keystore proofs against the isolated orchestrator and a simulated pool. */
@RunWith(AndroidJUnit4::class)
class SignedLeaseAcceptanceTest {
    private data class Reply(val status: Int, val body: JSONObject)

    private fun request(
        port: Int,
        path: String,
        method: String = "GET",
        headers: Map<String, String> = emptyMap(),
        payload: JSONObject? = null,
    ): Reply {
        val connection = URL("http://10.0.2.2:$port$path")
            .openConnection(Proxy.NO_PROXY) as HttpURLConnection
        connection.requestMethod = method
        connection.instanceFollowRedirects = false
        connection.connectTimeout = 5_000
        connection.readTimeout = 5_000
        headers.forEach { (key, value) -> connection.setRequestProperty(key, value) }
        try {
            if (payload != null) {
                connection.doOutput = true
                connection.setRequestProperty("Content-Type", "application/json")
                connection.outputStream.use { it.write(payload.toString().toByteArray(Charsets.UTF_8)) }
            }
            val status = connection.responseCode
            val stream = if (status < 400) connection.inputStream else connection.errorStream
            val response = checkNotNull(stream) { "No fixture response from $path" }
                .bufferedReader().use { it.readText() }
            return Reply(status, JSONObject(response))
        } finally {
            connection.disconnect()
        }
    }

    private fun proofHeaders(
        deviceId: String,
        timestamp: String,
        nonce: String,
        signature: String,
        algorithm: String,
    ) = mapOf(
        "X-Emery-Device-Id" to deviceId,
        "X-Emery-Timestamp" to timestamp,
        "X-Emery-Nonce" to nonce,
        "X-Emery-Signature" to signature,
        "X-Emery-Signature-Algorithm" to algorithm,
    )

    @Test
    fun signedRegistrationReplayLeaseReplacementAndPolicyAcknowledgement() = runBlocking {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val arg = InstrumentationRegistry.getArguments().getString("signedFixturePort")
        assumeTrue(arg != null)
        assertEquals("Use a disposable Android emulator", "ranchu", Build.HARDWARE)
        val port = requireNotNull(arg).toInt()
        require(port in 1024..65535)
        val app = instrumentation.targetContext.applicationContext
        val fixture = request(port, "/__qa/new-profile").body
        val accessKey = fixture.getString("access_key")
        val gateKey = fixture.getString("fixture_gate_key")

        fun signed(method: String, path: String, signingPath: String = path): Map<String, String> {
            val proof = EmeryDeviceIdentity.buildRequestProof(method, signingPath, accessKey)
            return proofHeaders(proof.deviceId, proof.timestampMillis, proof.nonce, proof.signatureBase64, proof.signatureAlgorithm) +
                ("Authorization" to "Bearer $accessKey")
        }

        val registrationPath = "/api/device/register"
        val registration = EmeryDeviceIdentity.buildActivationProof(registrationPath, accessKey)
        val register = request(
            port, registrationPath, "POST",
            proofHeaders(registration.deviceId, registration.timestampMillis, registration.nonce, registration.signatureBase64, registration.signatureAlgorithm),
            JSONObject()
                .put("key", accessKey)
                .put("device_id", registration.deviceId)
                .put("device_name", registration.deviceName)
                .put("client_public_key", registration.publicKeyBase64)
                .put("timestamp", registration.timestampMillis)
                .put("nonce", registration.nonce)
                .put("signature", registration.signatureBase64)
                .put("signature_algorithm", registration.signatureAlgorithm),
        )
        assertEquals("Device registration", 200, register.status)

        val profilePath = "/api/device/profile"
        val profileProof = signed("GET", profilePath)
        assertEquals("First use of the proof", 200, request(port, profilePath, headers = profileProof).status)
        val replay = request(port, profilePath, headers = profileProof)
        assertTrue("Replayed proof must be rejected", replay.status in 400..499)
        assertEquals("device_replay_detected", replay.body.getString("reason"))
        val wrongPath = request(port, profilePath, headers = signed("GET", profilePath, "/qa-wrong-path"))
        assertTrue("Proof signed for another path must be rejected", wrongPath.status in 400..499)
        assertEquals("device_signature_invalid", wrongPath.body.getString("reason"))

        val sessionPath = "/api/vpn/session"
        fun acquire(): Reply {
            val path = "$sessionPath/acquire"
            val payload = JSONObject().put("access_key", accessKey).put("server_id", 3)
                .put("traffic_policy", RegionalPolicyManager.connectionPolicy())
            return request(port, path, "POST", signed("POST", path), payload)
        }
        fun control(action: String, session: String): Reply {
            val path = "$sessionPath/$action"
            return request(port, path, "POST", signed("POST", path), JSONObject().put("session_id", session))
        }

        fun gateProof(pin: String = "a".repeat(64)): JSONObject {
            val host = "gate.fixture.invalid"
            val issued = System.currentTimeMillis().toString()
            val nonce = UUID.randomUUID().toString()
            val proof = EmeryDeviceIdentity.buildGatewayProof(17, 3, host, pin, issued, nonce)
            return JSONObject()
                .put("assignment_id", 17)
                .put("node_id", 3)
                .put("gate_server_name", host)
                .put("gate_spki_sha256", pin)
                .put("server_issued_at", issued)
                .put("server_nonce", nonce)
                .put("device_id", proof.deviceId)
                .put("timestamp", proof.timestampMillis)
                .put("client_nonce", proof.clientNonce)
                .put("signature", proof.signatureBase64)
                .put("signature_algorithm", proof.signatureAlgorithm)
        }
        fun authorize(proof: JSONObject, trustedGateway: Boolean = true): Reply {
            val headers = if (trustedGateway) mapOf("X-Device-Gate-Key" to gateKey) else emptyMap()
            return request(port, "/api/device-gate/authorize", "POST", headers, proof)
        }

        val previousMode = RegionalPolicyManager.readMode()
        try {
            RegionalPolicyManager.apply(app, RegionalPolicyMode.International).getOrThrow()
            val first = acquire()
            assertEquals("Initial signed acquire", 200, first.status)
            val original = first.body.getString("session_id")
            val fingerprint = vpnImportFingerprint(first.body.getString("import_text"))
            val renewed = control("heartbeat", original)
            assertEquals("Renewal of current lease", 200, renewed.status)
            assertTrue(renewed.body.getBoolean("ok"))
            val gate = gateProof()
            assertEquals("The gateway requires its own credential", 403, authorize(gate, trustedGateway = false).status)
            val tunnelAuthorization = authorize(gate)
            assertEquals("The active signed lease is eligible for a new gateway connection", 200, tunnelAuthorization.status)
            assertTrue(tunnelAuthorization.body.getBoolean("allowed"))
            assertEquals("Gateway proof is single-use", "device_replay_detected", authorize(gate).body.getString("reason"))
            assertEquals("Gateway pin belongs to the assignment", 403, authorize(gateProof("b".repeat(64))).status)
            val expire = request(
                port, "/__qa/expire", "POST",
                payload = JSONObject().put("session_id", original),
            )
            assertEquals("Expire only the test lease", 1, expire.body.getInt("changed"))
            val expired = control("heartbeat", original)
            assertEquals(409, expired.status)
            assertEquals("vpn_session_expired", expired.body.getString("reason"))
            assertEquals("An expired session cannot authorize a new gateway connection", 403, authorize(gateProof()).status)
            val replacement = acquire()
            assertEquals("Signed re-acquire after expiry", 200, replacement.status)
            val current = replacement.body.getString("session_id")
            assertNotEquals("Expired lease must be replaced", original, current)
            assertEquals(first.body.getInt("server_id"), replacement.body.getInt("server_id"))
            assertEquals("Same tunnel configuration", fingerprint, vpnImportFingerprint(replacement.body.getString("import_text")))
            assertEquals("Old lease must not release its replacement", 409, control("release", original).status)
            assertEquals("Replacement still renews", 200, control("heartbeat", current).status)
            assertEquals("The replacement authorizes the same gateway", 200, authorize(gateProof()).status)
            assertEquals("Release the active lease", 200, control("release", current).status)

            RegionalPolicyManager.apply(app, RegionalPolicyMode.Russia).getOrThrow()
            val denied = acquire()
            assertEquals(503, denied.status)
            assertEquals("traffic_policy_not_applied", denied.body.getString("reason"))
            assertFalse("No configuration before policy acknowledgement", denied.body.has("import_text"))
            val allowed = acquire()
            assertEquals("A fresh proof succeeds after policy acknowledgement", 200, allowed.status)
            val trace = request(port, "/__qa/policy-attempts").body.getJSONArray("attempted")
            assertEquals(listOf("international", "international", "russia", "russia"), (0 until trace.length()).map(trace::getString))
            assertEquals(200, control("release", allowed.body.getString("session_id")).status)
        } finally {
            RegionalPolicyManager.apply(app, previousMode ?: RegionalPolicyMode.International).getOrThrow()
        }
        Unit
    }
}
