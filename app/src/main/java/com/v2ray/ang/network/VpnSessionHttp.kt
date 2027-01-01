package com.v2ray.ang.network

import com.google.gson.GsonBuilder
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParseException
import com.google.gson.Strictness
import java.io.IOException
import java.io.InterruptedIOException
import okhttp3.Response

/** Only fixed protocol codes may reach diagnostics, retry decisions and the UI. */
internal object VpnSessionHttp {
    private const val MAX_BYTES = 1024L * 1024
    private val gson = GsonBuilder().setStrictness(Strictness.STRICT).create()
    private val accessFailures = setOf(
        "not_found", "expired", "banned", "blocked", "revoked", "invalid_or_expired_key",
        "vpn_disabled", "upgrade_required", "device_timestamp_invalid", "device_signature_invalid",
        "device_signature_algorithm_invalid", "device_nonce_invalid", "device_replay_detected",
        "device_not_registered", "device_confirmation_missing", "device_mismatch",
        "device_inventory_mismatch", "device_counter_missing", "device_counter_mismatch",
        "device_proof_mismatch", "device_key_mismatch", "device_key_revoked", "plan_limit_mismatch",
    )
    private val reasons = accessFailures + setOf(
        "server_not_found", "no_server", "no_healthy_node", "server_unavailable", "assigned_node_missing",
        "server_capacity_unavailable", "concurrent_limit_reached", "vpn_session_acquire_rate_limited",
        "too_many_attempts", "device_assignment_region_locked", "assignment_node_mismatch",
        "assignment_install_in_progress", "assignment_maintenance_in_progress", "assignment_state_changed_retry",
        "traffic_policy_not_applied", "credential_install_failed", "device_gate_not_ready",
        "direct_ingress_not_blocked", "server_config_unavailable", "pool_backend_unreachable",
        "server_list_unavailable", "vpn_session_expired", "vpn_session_mismatch",
        "temporarily_unavailable", "pool_no_healthy_nodes", "no_healthy_nodes",
    )

    private fun JsonObject.string(key: String) =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isString }?.asString?.trim()

    private fun JsonObject.number(key: String) =
        get(key)?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isNumber }?.asString

    private fun JsonObject.reason() =
        sequenceOf("reason", "error", "detail").mapNotNull { string(it) }.firstOrNull { it in reasons }

    private fun <T> failure(reason: String): Result<T> = Result.failure(IllegalStateException(reason))

    fun acquire(response: Response, serverId: Long, trace: (String) -> Unit): Result<EmeryBackendClient.ConnectPayload> =
        decode(response, trace) { body ->
            val config = body.string("import_text")
            val session = body.string("session_id")
            val id = body.number("server_id")?.toLongOrNull() ?: if (!body.has("server_id")) serverId else 0L
            if (config.isNullOrEmpty() || session == null || session.length !in 16..128 || id <= 0) {
                return@decode failure("invalid_session_response")
            }
            Result.success(EmeryBackendClient.ConnectPayload(
                serverId = id,
                city = body.string("city")?.ifBlank { "Unknown" } ?: "Unknown",
                importText = config,
                sessionId = session,
                activeConnections = body.number("active_connections")?.toIntOrNull() ?: 1,
                connectionsLimit = body.number("connections_limit")?.toIntOrNull() ?: 1,
            ))
        }

    fun control(response: Response, trace: (String) -> Unit): Result<Unit> =
        decode(response, trace) { Result.success(Unit) }

    private fun fallbackReason(status: Int): String = when (status) {
        401 -> "invalid_or_expired_key"
        404 -> "server_not_found"
        409 -> "server_config_unavailable"
        in 200..299 -> "invalid_session_response"
        else -> "http_$status"
    }

    private fun <T> decode(response: Response, trace: (String) -> Unit, success: (JsonObject) -> Result<T>): Result<T> {
        val fallback = fallbackReason(response.code)
        val type = response.body.contentType()
        val mime = when {
            type == null -> "missing"
            type.type == "application" && type.subtype == "json" -> "application/json"
            type.type == "application" && type.subtype.endsWith("+json") -> "application/*+json"
            type.type == "text" && type.subtype in setOf("plain", "html") -> "text/${type.subtype}"
            else -> "other"
        }
        fun report(shape: String) = trace("status=${response.code} type=$mime shape=$shape")
        // Limit decompressed bytes, including chunked responses. Never log the body or headers.
        val raw = try {
            if (response.body.source().request(MAX_BYTES + 1)) {
                report("oversize")
                return failure(fallback)
            }
            response.body.string()
        } catch (e: IOException) {
            report("read_error")
            throw e
        }
        val root = try {
            gson.fromJson(raw, JsonElement::class.java)
        } catch (_: JsonParseException) {
            null
        }
        report(when {
            raw.isBlank() -> "empty"
            root == null -> if (raw.trimStart().startsWith("<")) "markup" else "non_json"
            root.isJsonObject -> "object"
            root.isJsonArray -> "array"
            root.isJsonNull -> "null"
            root.asJsonPrimitive.isString -> "string"
            else -> "scalar"
        })
        if (root == null || !root.isJsonObject || !mime.startsWith("application/")) return failure(fallback)
        val body = root.asJsonObject
        val ok = body["ok"]?.takeIf { it.isJsonPrimitive && it.asJsonPrimitive.isBoolean }?.asBoolean
        if (!response.isSuccessful || ok != true) {
            val reason = body.reason() ?: return failure(fallback)
            // Do not let a conflicting JSON body reverse an HTTP access denial
            // or turn a temporary upstream failure into a revoked/expired lease.
            when (response.code) {
                401, 403 -> if (reason !in accessFailures) return failure(fallback)
                408, 425, 429, in 500..599 -> if (reason in accessFailures ||
                    reason == "vpn_session_expired" || reason == "vpn_session_mismatch"
                ) return failure(fallback)
            }
            return failure(reason)
        }
        return success(body)
    }

    fun <T> execute(call: () -> Response, decode: (Response) -> Result<T>): Result<T> =
        try {
            call().use { response ->
                try {
                    decode(response)
                } catch (e: IOException) {
                    // A broken error page must not turn a known denial into a transport retry.
                    if (response.isSuccessful) throw e
                    failure(fallbackReason(response.code))
                }
            }
        } catch (_: InterruptedIOException) {
            failure("timeout")
        } catch (_: IOException) {
            failure("network")
        }
}
