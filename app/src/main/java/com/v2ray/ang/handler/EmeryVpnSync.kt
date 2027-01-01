package com.v2ray.ang.handler

import android.util.Log
import com.v2ray.ang.AppConfig
import com.v2ray.ang.dto.SubscriptionItem
import com.v2ray.ang.network.EmeryBackendClient
import com.v2ray.ang.network.EmeryPoolClient
import com.v2ray.ang.security.EmeryDeviceGateConfig
import com.v2ray.ang.ui.premium.SKRYON_SERVER_ID_PREF
import com.v2ray.ang.ui.premium.SKRYON_VPN_SESSION_ID_PREF
import com.v2ray.ang.ui.premium.SKRYON_VPN_IMPORT_FINGERPRINT_PREF
import com.v2ray.ang.service.vpnImportFingerprint
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject

/**
 * One bounded transport recovery for the same device, region and policy.
 * The acquire endpoint reuses the device's active lease. Each invocation
 * builds a fresh proof; the HTTP layer may never resend that proof.
 * Do not retry authentication, capacity, or ambiguous HTTP 5xx failures.
 */
internal fun shouldRetrySkryonAcquire(reason: String?, retriesDone: Int): Boolean =
    when (reason?.trim()?.lowercase(java.util.Locale.ROOT)) {
        "network" -> retriesDone == 0
        "assignment_install_in_progress",
        "assignment_maintenance_in_progress",
        "assignment_state_changed_retry",
        // The API releases the lease when the pool has not confirmed the policy.
        "traffic_policy_not_applied" -> retriesDone < 2
        else -> false
    }

internal suspend fun <T> retrySkryonAcquire(
    wait: suspend (Long) -> Unit = { delay(it) },
    acquire: suspend () -> Result<T>,
): Result<T> {
    kotlinx.coroutines.currentCoroutineContext().ensureActive()
    var result = acquire()
    var retriesDone = 0
    while (result.isFailure && shouldRetrySkryonAcquire(result.exceptionOrNull()?.message, retriesDone)) {
        val transportFailure = result.exceptionOrNull()?.message == "network"
        retriesDone++
        wait(if (transportFailure) 2_000L else 1_000L * retriesDone)
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        result = acquire()
    }
    return result
}

object EmeryVpnSync {
    internal val connectionMutex = Mutex()
    internal const val SESSION_POLICY_PREF = "SKRYON_VPN_SESSION_POLICY"

    private fun ensureEmerySubscription() {
        val id = AppConfig.EMERY_BACKEND_SUBSCRIPTION_ID
        if (MmkvManager.decodeSubscription(id) != null) {
            return
        }
        val item = SubscriptionItem()
        item.remarks = "Skryon Pool"
        item.url = ""
        item.enabled = false
        item.autoUpdate = false
        MmkvManager.encodeSubscription(id, item)
    }

    private fun ensureEmeryServerSelected(): Boolean {
        val subId = AppConfig.EMERY_BACKEND_SUBSCRIPTION_ID
        val servers = MmkvManager.decodeServerList(subId)
        if (servers.isEmpty()) {
            Log.e(AppConfig.TAG, "Emery sync: no servers in Emery subscription")
            return false
        }
        for (guid in servers) {
            val config = MmkvManager.decodeServerConfig(guid)
            if (config != null) {
                MmkvManager.setSelectServer(guid)
                Log.i(AppConfig.TAG, "Emery sync: selected server $guid (${config.remarks})")
                return true
            }
        }
        Log.e(AppConfig.TAG, "Emery sync: all servers in Emery subscription are invalid")
        return false
    }

    data class ConnectServerResult(
        val serverId: Long,
        val city: String,
        val selectedGuid: String,
        val sessionId: String,
    )

    suspend fun syncProfileAndVpnConfig(accessKey: String): Result<EmeryAccessProfile> = withContext(Dispatchers.IO) {
        Log.i(AppConfig.TAG, "EmerySync[H1]: starting sync, baseUrl=${EmeryApiConfig.baseUrl()}")
        val profileResult = EmeryBackendClient.fetchProfile(accessKey)
        val profile = profileResult.getOrElse {
            Log.e(AppConfig.TAG, "EmerySync[H1]: fetchProfile failed: ${it.message}")
            return@withContext Result.failure(it)
        }
        EmeryAccessManager.saveProfile(profile)

        ensureEmerySubscription()

        val poolImportText = EmeryPoolClient.fetchPoolImportText(accessKey).getOrElse { poolError ->
            Log.w(AppConfig.TAG, "Emery sync: pool config unavailable (${poolError.message}), trying legacy config")
            val legacyResult = EmeryBackendClient.fetchVpnConfigImportText(accessKey)
            legacyResult.getOrElse { legacyError ->
                when (legacyError.message) {
                    "no_allocation", "no_import_text", "no_vpn_config", "no_active_allocation", "vpn_disabled" -> {
                        Log.w(AppConfig.TAG, "Emery sync: no VPN config yet (${legacyError.message}), keeping activation successful")
                        return@withContext Result.success(profile)
                    }
                    "network" -> {
                        Log.w(AppConfig.TAG, "Emery sync: VPN config fetch failed (network), keeping activation successful")
                        return@withContext Result.success(profile)
                    }
                    else -> {
                        Log.w(AppConfig.TAG, "Emery sync: VPN import skipped (${legacyError.message})")
                        return@withContext Result.failure(IllegalStateException("import_failed: ${legacyError.message}"))
                    }
                }
            }
        }

        val preparedImportText = runCatching {
            EmeryDeviceGateConfig.prepareImportText(poolImportText)
        }.getOrElse { error ->
            Log.e(AppConfig.TAG, "Emery sync: rejected unsafe device-gate config", error)
            return@withContext Result.failure(IllegalStateException("device_gate_config_invalid"))
        }
        val (count, _) = AngConfigManager.importBatchConfig(
            preparedImportText,
            AppConfig.EMERY_BACKEND_SUBSCRIPTION_ID,
            append = false,
        )
        Log.i(AppConfig.TAG, "Emery sync: imported $count Skryon pool profile(s)")

        if (count <= 0) {
            Log.e(AppConfig.TAG, "EmerySync[H2]: import returned count=$count, failing")
            return@withContext Result.failure(IllegalStateException("import_failed"))
        }

        if (!ensureEmeryServerSelected()) {
            Log.e(AppConfig.TAG, "EmerySync[H3]: ensureEmeryServerSelected returned false")
            return@withContext Result.failure(IllegalStateException("server_not_selected"))
        }

        Log.i(AppConfig.TAG, "EmerySync: sync complete, count=$count, selected=${MmkvManager.getSelectServer()}")
        Result.success(profile)
    }

    suspend fun connectToServer(accessKey: String, serverId: Long): Result<ConnectServerResult> = withContext(Dispatchers.IO) {
        ensureEmerySubscription()
        val trafficPolicy = RegionalPolicyManager.connectionPolicy()
        val connectResult = retrySkryonAcquire {
            if (!SkryonVpnConnectionIntent.isArmed() || RegionalPolicyManager.connectionPolicy() != trafficPolicy) {
                Result.failure(IllegalStateException("vpn_request_superseded"))
            } else {
                // Capture a response even if cancellation arrives after the
                // server creates the lease. The finally block can then release it.
                withContext(NonCancellable) {
                    EmeryBackendClient.connectServer(accessKey, serverId, trafficPolicy)
                }
            }
        }
        val payload = connectResult.getOrElse { err ->
            val code = when (err.message) {
                "server_config_unavailable" -> ManualDiagnosticCodes.SERVER_CONFIG_UNAVAILABLE
                "network" -> ManualDiagnosticCodes.SERVER_LIST_FETCH_FAILED
                else -> ManualDiagnosticCodes.VPN_SERVICE_START_FAILED
            }
            ManualModeDiagnostics.reportError(
                code = code,
                message = "Failed to fetch server config",
                source = "EmeryVpnSync.connectToServer",
                details = "serverId=$serverId policy=$trafficPolicy reason=${err.message}",
            )
            ManualModeDebugLogger.log(
                hypothesisId = "H2",
                location = "EmeryVpnSync.kt:connectToServer",
                message = "connect endpoint failed",
                data = JSONObject()
                    .put("serverId", serverId)
                    .put("trafficPolicy", trafficPolicy)
                    .put("reason", err.message ?: "unknown"),
            )
            return@withContext Result.failure(err)
        }

        var retained = false
        try {
            currentCoroutineContext().ensureActive()
            if (!SkryonVpnConnectionIntent.isArmed() || RegionalPolicyManager.connectionPolicy() != trafficPolicy) {
                return@withContext Result.failure(IllegalStateException("vpn_request_superseded"))
            }
            val preparedImportText = try {
                EmeryDeviceGateConfig.prepareImportText(payload.importText)
            } catch (error: Exception) {
                ManualModeDiagnostics.reportError(
                    code = ManualDiagnosticCodes.VPN_IMPORT_FAILED,
                    message = "Device-bound server config was rejected",
                    source = "EmeryVpnSync.connectToServer",
                    details = "serverId=$serverId reason=${error.javaClass.simpleName}",
                )
                return@withContext Result.failure(IllegalStateException("device_gate_config_invalid"))
            }
            val (count, _) = AngConfigManager.importBatchConfig(
                preparedImportText,
                AppConfig.EMERY_BACKEND_SUBSCRIPTION_ID,
                append = false,
            )
            if (count <= 0) {
                ManualModeDiagnostics.reportError(
                    code = ManualDiagnosticCodes.VPN_IMPORT_FAILED,
                    message = "Import returned zero profiles",
                    source = "EmeryVpnSync.connectToServer",
                    details = "serverId=$serverId",
                )
                return@withContext Result.failure(IllegalStateException("import_failed"))
            }

            val selectedGuid = MmkvManager.decodeServerList(AppConfig.EMERY_BACKEND_SUBSCRIPTION_ID).firstOrNull().orEmpty()
            if (selectedGuid.isBlank()) {
                ManualModeDiagnostics.reportError(
                    code = ManualDiagnosticCodes.SELECTED_SERVER_MISSING,
                    message = "Imported profile not selected",
                    source = "EmeryVpnSync.connectToServer",
                    details = "serverId=$serverId",
                )
                return@withContext Result.failure(IllegalStateException("selected_server_missing"))
            }
            MmkvManager.setSelectServer(selectedGuid)
            MmkvManager.encodeSettings(SKRYON_SERVER_ID_PREF, payload.serverId)
            // Reacquiring a lease after a long offline period may return a changed
            // server profile. Keep a hash of the *running* profile so the service
            // cannot silently pair an old tunnel with a new server assignment.
            MmkvManager.encodeSettings(SKRYON_VPN_IMPORT_FINGERPRINT_PREF, vpnImportFingerprint(payload.importText))
            MmkvManager.encodeSettings(SESSION_POLICY_PREF, trafficPolicy)
            MmkvManager.encodeSettings(SKRYON_VPN_SESSION_ID_PREF, payload.sessionId)
            retained = true
            ManualModeDiagnostics.clearError()
            ManualModeDiagnostics.recordSuccessStep("Server selected: ${payload.city}")
            ManualModeDebugLogger.log(
                hypothesisId = "H4",
                location = "EmeryVpnSync.kt:connectToServer",
                message = "server imported and selected",
                data = JSONObject()
                    .put("serverId", payload.serverId)
                    .put("city", payload.city)
                    .put("trafficPolicy", trafficPolicy)
                    .put("selectedGuid", selectedGuid),
            )
            Result.success(
                ConnectServerResult(
                    serverId = payload.serverId,
                    city = payload.city,
                    selectedGuid = selectedGuid,
                    sessionId = payload.sessionId,
                )
            )
        } finally {
            if (!retained) {
                withContext(NonCancellable) {
                    EmeryBackendClient.releaseVpnSession(accessKey, payload.sessionId)
                }
            }
        }
    }
}
