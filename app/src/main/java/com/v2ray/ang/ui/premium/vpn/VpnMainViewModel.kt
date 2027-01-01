package com.v2ray.ang.ui.premium.vpn

import android.app.Application
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.v2ray.ang.AppConfig
import com.v2ray.ang.handler.AngConfigManager
import com.v2ray.ang.handler.EmeryAccessManager
import com.v2ray.ang.handler.EmeryVpnSync
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.RegionalPolicyManager
import com.v2ray.ang.handler.SkryonRegionPreference
import com.v2ray.ang.handler.chooseRegionPoolId
import com.v2ray.ang.handler.SkryonVpnConnectionIntent
import com.v2ray.ang.handler.SkryonVpnAutoConnectScheduler
import com.v2ray.ang.handler.V2RayServiceManager
import com.v2ray.ang.network.EmeryBackendClient
import com.v2ray.ang.security.EmeryDeviceGateConfig
import com.v2ray.ang.ui.premium.SKRYON_ACTIVATION_CODE_LENGTH
import com.v2ray.ang.ui.premium.SKRYON_ACTIVATION_CODE_PREF
import com.v2ray.ang.ui.premium.SKRYON_ACTIVATION_CONFIG_PREF
import com.v2ray.ang.ui.premium.SKRYON_CONFIG_REVISION_PREF
import com.v2ray.ang.ui.premium.SKRYON_SERVER_GUID_PREF
import com.v2ray.ang.ui.premium.SKRYON_SERVER_ID_PREF
import com.v2ray.ang.ui.premium.SKRYON_VPN_SESSION_ID_PREF
import com.v2ray.ang.ui.premium.activateSkryonCode
import com.v2ray.ang.ui.premium.clearActivatedSkryonConfig
import com.v2ray.ang.ui.premium.formatSkryonActivationCode
import com.v2ray.ang.ui.premium.sanitizeSkryonActivationCode
import com.v2ray.ang.ui.premium.saveActivatedSkryonConfig
import com.v2ray.ang.ui.premium.syncSkryonConfig
import com.v2ray.ang.util.AgentDebugNdjsonLogger
import com.v2ray.ang.util.MessageUtil
import com.v2ray.ang.util.Utils
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject

class VpnMainViewModel(application: Application) : AndroidViewModel(application) {

    private companion object {
        // Availability is authoritative only while a recent HTTP response exists.
        // Keep names visible from the local snapshot when connectivity fails.
        const val DEFAULT_ACCESS_KEY = "DEV"
        const val DEFAULT_REGION_TITLE = "Регион"
        const val SERVICE_STATE_RECHECK_DELAY_MS = 1_500L
        const val STALE_RUNTIME_STOP_TIMEOUT_MS = 10_000L
        const val STALE_RUNTIME_SETTLE_DELAY_MS = 300L
        const val CONFIG_SYNC_RETRY_DELAY_MS = 3_000L
        const val CONFIG_SYNC_POLL_DELAY_MS = 30_000L
        const val CONFIG_SYNC_ACCESS_RETRY_DELAY_MS = 30_000L
        const val TUNNEL_VERIFY_TIMEOUT_MS = 12_000L
        const val SERVICE_LIVENESS_CHECK_SECONDS = 5L
    }

    private val _uiState = MutableStateFlow(
        VpnMainUiState(
            activationKey = savedActivationCode().ifBlank { DEFAULT_ACCESS_KEY },
            randomRegion = SkryonRegionPreference.isRandom(),
        )
    )
    val uiState: StateFlow<VpnMainUiState> = _uiState.asStateFlow()

    private val tunnelVerifier = VpnTunnelTrafficVerifier(application)

    private var connectJob: Job? = null
    private var autoReconnectJob: Job? = null
    private var timerJob: Job? = null
    private var serversJob: Job? = null
    private var configSyncJob: Job? = null
    private var serviceStateRecheckJob: Job? = null
    private var trafficVerificationJob: Job? = null
    private var serviceReceiverRegistered = false

    @Volatile
    private var daemonRunning: Boolean? = null
    private var stopWaiter: CompletableDeferred<Boolean>? = null
    private var stateWaiter: CompletableDeferred<Boolean>? = null
    private var connectionAttempt: Long = 0L
    private var preserveConnectionFailure = false
    private var stopRequested = false
    private var awaitingStartConfirmation = false

    private val serviceStateReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val key = intent?.getIntExtra("key", 0) ?: return
            VpnUiDebugLogger.log(
                hypothesisId = "H-LIFECYCLE",
                location = "VpnMainViewModel.kt:serviceStateReceiver",
                message = "premium service event received",
                runId = "vpn-lifecycle",
                data = JSONObject()
                    .put("key", key)
                    .put("event", serviceEventName(key))
                    .put("state", _uiState.value.connectionState.name),
            )

            when (key) {
                AppConfig.MSG_STATE_RUNNING,
                AppConfig.MSG_STATE_START_SUCCESS -> {
                    daemonRunning = true
                    if (_uiState.value.disconnectInProgress) return
                    stopRequested = false
                    stateWaiter?.complete(true)
                    stateWaiter = null
                    onDaemonStarted()
                }

                AppConfig.MSG_STATE_NOT_RUNNING,
                AppConfig.MSG_STATE_STOP_SUCCESS -> {
                    val preStartStateReply = key == AppConfig.MSG_STATE_NOT_RUNNING &&
                        stateWaiter != null && stopWaiter == null && !awaitingStartConfirmation &&
                        _uiState.value.connectionState == VpnConnectionState.Connecting
                    val wasExpectedStop = stopRequested || stopWaiter != null
                    daemonRunning = false
                    stopRequested = false
                    stateWaiter?.complete(false)
                    stateWaiter = null
                    stopWaiter?.complete(true)
                    stopWaiter = null
                    if (!preStartStateReply) onDaemonStopped(wasExpectedStop)
                }

                AppConfig.MSG_STATE_START_FAILURE -> {
                    if (_uiState.value.disconnectInProgress) return
                    daemonRunning = false
                    awaitingStartConfirmation = false
                    stateWaiter?.complete(false)
                    stateWaiter = null
                    trafficVerificationJob?.cancel()
                    releaseLeaseUnlessAutoRecovery()
                    if (_uiState.value.connectionState != VpnConnectionState.Disconnected) {
                        setDisconnectedWithError("VPN-сервис остановился. Восстанавливаем подключение")
                    } else {
                        scheduleAutomaticRecovery()
                    }
                }
            }
        }
    }

    init {
        registerServiceStateReceiver()
        requestServiceState()
        val cached = VpnRegionDirectoryCache.load()
        if (cached.isNotEmpty()) applyLocations(cached, "")
        refreshLocations()
        startSkryonConfigSync()
    }

    private fun registerServiceStateReceiver() {
        if (serviceReceiverRegistered) return

        val application = getApplication<Application>()
        runCatching {
            ContextCompat.registerReceiver(
                application,
                serviceStateReceiver,
                IntentFilter(AppConfig.BROADCAST_ACTION_ACTIVITY),
                Utils.receiverFlags(),
            )
        }.onSuccess {
            serviceReceiverRegistered = true
        }.onFailure { error ->
            VpnUiDebugLogger.log(
                hypothesisId = "H10",
                location = "VpnMainViewModel.kt:registerServiceStateReceiver",
                message = "premium service-state receiver registration failed",
                data = JSONObject().put("error", error.message ?: "unknown"),
            )
        }
    }

    private fun requestServiceState() {
        MessageUtil.sendMsg2Service(
            getApplication(),
            AppConfig.MSG_REGISTER_CLIENT,
            "",
        )
    }

    private suspend fun refreshDaemonStateForConnect(): Boolean? {
        if (daemonRunning == false && !SkryonVpnConnectionIntent.isVpnServiceAlive()) return false
        val waiter = CompletableDeferred<Boolean>()
        stateWaiter = waiter
        requestServiceState()
        val response = try {
            withTimeoutOrNull(1_500L) { waiter.await() }
        } finally {
            if (stateWaiter === waiter) stateWaiter = null
        }
        VpnUiDebugLogger.log(
            hypothesisId = "H-LIFECYCLE",
            location = "VpnMainViewModel.kt:refreshDaemonStateForConnect",
            message = "daemon state refresh completed",
            runId = "vpn-connect",
            data = JSONObject()
                .put("runtimeRunning", response == true)
                .put("reason", if (response == null) "no_service_response" else "service_response"),
        )
        return response
    }

    /**
     * The UI lives in a different process from the VPN service. A remembered
     * daemonRunning=true is not proof that Android still has an active core.
     * If the MMKV liveness pulse expired, ask the core directly before
     * declaring the tunnel lost. Never stop the VPN just to run this check.
     */
    private suspend fun isVpnDaemonResponsive(): Boolean {
        if (SkryonVpnConnectionIntent.isVpnServiceAlive()) return true
        val waiter = CompletableDeferred<Boolean>()
        stateWaiter = waiter
        requestServiceState()
        val coreRespondedRunning = try {
            withTimeoutOrNull(SERVICE_STATE_RECHECK_DELAY_MS) { waiter.await() } == true
        } finally {
            if (stateWaiter === waiter) stateWaiter = null
        }
        return coreRespondedRunning || SkryonVpnConnectionIntent.isVpnServiceAlive()
    }


    private fun scheduleServiceStateRecheck() {
        serviceStateRecheckJob?.cancel()
        serviceStateRecheckJob = viewModelScope.launch {
            delay(SERVICE_STATE_RECHECK_DELAY_MS)
            if (_uiState.value.connectionState == VpnConnectionState.Connecting) {
                requestServiceState()
            }
        }
    }

    /**
     * When auto-reconnect owns recovery, leave the persisted lease in MMKV.
     * Its worker releases it synchronously BEFORE acquiring the next one.
     * A detached ViewModel release could otherwise race with reacquisition
     * and revoke the freshly reused server-side session ID.
     */
    private fun releaseLeaseUnlessAutoRecovery() {
        if (!SkryonVpnConnectionIntent.shouldRetry(
                networkAvailable = true,
                vpnAlreadyRunning = false,
            )
        ) {
            releaseCurrentVpnSession()
        }
    }

    private fun releaseCurrentVpnSession() {
        val accessKey = savedActivationCode()
        val sessionId = savedVpnSessionId()
        if (accessKey.isBlank() || sessionId.isBlank()) return
        viewModelScope.launch(Dispatchers.IO) {
            EmeryVpnSync.connectionMutex.withLock {
                if (savedVpnSessionId() == sessionId) releasePendingVpnSession(accessKey)
            }
        }
    }

    private fun savedVpnSessionId(): String =
        MmkvManager.decodeSettingsString(SKRYON_VPN_SESSION_ID_PREF, "")?.trim().orEmpty()

    private suspend fun releasePendingVpnSession(accessKey: String): Result<Unit> {
        val sessionId = savedVpnSessionId()
        if (sessionId.isBlank()) return Result.success(Unit)
        val released = EmeryBackendClient.releaseVpnSession(accessKey, sessionId)
        if (released.isSuccess ||
            released.exceptionOrNull()?.message in setOf("vpn_session_mismatch", "vpn_session_expired")
        ) {
            if (savedVpnSessionId() == sessionId) {
                MmkvManager.encodeSettings(SKRYON_VPN_SESSION_ID_PREF, "")
            }
            return Result.success(Unit)
        }
        // Keep the ID for a bounded retry when connectivity returns.
        return released
    }


    private fun onDaemonStarted() {
        serviceStateRecheckJob?.cancel()
        if (_uiState.value.connectionState == VpnConnectionState.Disconnected && connectionAttempt == 0L) {
            _uiState.update { state ->
                state.copy(
                    connectionState = VpnConnectionState.Connecting,
                    elapsedSeconds = 0L,
                    locationsError = "",
                )
            }
            VpnUiDebugLogger.log(
                hypothesisId = "H-LIFECYCLE",
                location = "VpnMainViewModel.kt:onDaemonStarted",
                message = "existing VPN runtime detected; verifying tunnel traffic",
                runId = "vpn-lifecycle",
                data = JSONObject().put("attempt", connectionAttempt),
            )
        }
        if (_uiState.value.connectionState != VpnConnectionState.Connecting) {
            return
        }

        if (connectionAttempt > 0L && !awaitingStartConfirmation) {
            VpnUiDebugLogger.log(
                hypothesisId = "H-LIFECYCLE",
                location = "VpnMainViewModel.kt:onDaemonStarted",
                message = "runtime event observed before current service start; waiting",
                runId = "vpn-connect",
                data = JSONObject().put("attempt", connectionAttempt),
            )
            return
        }

        val attempt = connectionAttempt
        if (trafficVerificationJob?.isActive == true) return

        VpnUiDebugLogger.log(
            hypothesisId = "H-TRAFFIC",
            location = "VpnMainViewModel.kt:onDaemonStarted",
            message = "VPN core started; verifying tunnel traffic",
            runId = "vpn-connect",
            data = JSONObject().put("attempt", attempt),
        )

        trafficVerificationJob = viewModelScope.launch {
            var failedChecks = 0
            // Once the TUN is established, a bad or absent radio link must
            // never trigger a STOP/start cycle. Wait for packets to flow again.
            while (isActive) {
                val result = withTimeoutOrNull(TUNNEL_VERIFY_TIMEOUT_MS) {
                    tunnelVerifier.verify { probe ->
                        VpnUiDebugLogger.log(
                            hypothesisId = "H-TRAFFIC",
                            location = "VpnTunnelTrafficVerifier.kt:verify",
                            message = "tunnel traffic probe",
                            runId = "vpn-connect",
                            data = JSONObject()
                                .put("attempt", probe.attempt)
                                .put("stage", probe.stage)
                                .put("reason", probe.reason)
                                .put("quality", if (probe.ok) "verified" else "pending"),
                        )
                    }
                }

                if (attempt != connectionAttempt || _uiState.value.connectionState != VpnConnectionState.Connecting) {
                    return@launch
                }

                if (result?.ok == true) {
                    awaitingStartConfirmation = false
                    preserveConnectionFailure = false
                    _uiState.update { state ->
                        state.copy(
                            activationKey = state.activationKey.ifBlank {
                                savedActivationCode().ifBlank { DEFAULT_ACCESS_KEY }
                            },
                            connectionState = VpnConnectionState.Connected,
                            locationsError = "",
                        )
                    }
                    SkryonVpnConnectionIntent.finishUserConnectionAttempt()
                    SkryonVpnAutoConnectScheduler.ensureScheduled(getApplication())
                    startTimer()
                    VpnUiDebugLogger.log(
                        hypothesisId = "H-TRAFFIC",
                        location = "VpnMainViewModel.kt:onDaemonStarted",
                        message = "tunnel traffic verified",
                        runId = "vpn-connect",
                        data = JSONObject()
                            .put("attempt", result.attempt)
                            .put("reason", result.reason)
                            .put("quality", "verified"),
                    )
                    return@launch
                } else {
                    awaitingStartConfirmation = false
                    // A transport outage is not a terminal connection failure.
                    // Preserve error state only if verification truly cannot continue.
                    val reason = result?.reason ?: "verification_timeout"
                    VpnUiDebugLogger.log(
                        hypothesisId = "H-TRAFFIC",
                        location = "VpnMainViewModel.kt:onDaemonStarted",
                        message = "tunnel traffic verification failed",
                        runId = "vpn-connect",
                        data = JSONObject()
                            .put("attempt", result?.attempt ?: 0)
                            .put("reason", reason)
                            .put("quality", "failed"),
                    )
                    val serviceResponsive = isVpnDaemonResponsive()
                    if (shouldRetainVpnAfterProbeFailure(
                            daemonRunning = daemonRunning == true,
                            serviceHeartbeatAlive = serviceResponsive,
                            userWantsVpn = SkryonVpnConnectionIntent.isArmed(),
                            stopRequested = stopRequested,
                        )
                    ) {
                        failedChecks++
                        _uiState.update { state ->
                            if (state.connectionState == VpnConnectionState.Connecting) {
                                state.copy(locationsError = "Туннель включён. Ожидаем восстановление интернета")
                            } else state
                        }
                        delay(vpnProbeRetryDelayMs(failedChecks))
                        continue
                    }
                    // Only an actual service stop, a manual OFF or revoked VPN
                    // permission may end verification. Do not stop a live TUN just
                    // because HTTPS was unreachable on a weak physical network.
                    preserveConnectionFailure = true
                    if (!serviceResponsive) daemonRunning = false
                    setDisconnectedWithError(
                        if (serviceResponsive) "VPN запущен, но трафик через туннель не проходит"
                        else "VPN-сервис перестал отвечать. Восстанавливаем подключение",
                    )
                    return@launch
                }
            }
        }
    }

    private fun onDaemonStopped(wasExpectedStop: Boolean) {
        if (wasExpectedStop) {
            VpnUiDebugLogger.log(
                hypothesisId = "H-LIFECYCLE",
                location = "VpnMainViewModel.kt:onDaemonStopped",
                message = "previous VPN runtime stopped; reconnect may continue",
                runId = "vpn-connect",
                data = JSONObject().put("attempt", connectionAttempt),
            )
            return
        }

        trafficVerificationJob?.cancel()
        timerJob?.cancel()
        releaseLeaseUnlessAutoRecovery()

        if (_uiState.value.connectionState == VpnConnectionState.Connecting) {
            VpnUiDebugLogger.log(
                hypothesisId = "H-LIFECYCLE",
                location = "VpnMainViewModel.kt:onDaemonStopped",
                message = "service stopped while connection attempt was active",
                runId = "vpn-connect",
                data = JSONObject().put("attempt", connectionAttempt),
            )
            if (!preserveConnectionFailure) {
                setDisconnectedWithError("VPN-сервис остановился во время подключения")
            }
            return
        }

        _uiState.update { state ->
            state.copy(
                activationKey = state.activationKey.ifBlank {
                    savedActivationCode().ifBlank { DEFAULT_ACCESS_KEY }
                },
                connectionState = VpnConnectionState.Disconnected,
                elapsedSeconds = 0L,
                locationsError = if (preserveConnectionFailure) state.locationsError else "",
            )
        }
        scheduleAutomaticRecovery()
    }

    private fun startSkryonConfigSync() {
        configSyncJob?.cancel()
        configSyncJob = viewModelScope.launch {
            while (isActive) {
                val code = savedActivationCode()
                if (code.isBlank()) {
                    delay(CONFIG_SYNC_RETRY_DELAY_MS)
                    continue
                }

                val activeSessionId = MmkvManager.decodeSettingsString(SKRYON_VPN_SESSION_ID_PREF, "")
                    ?.trim()
                    .orEmpty()
                if (
                    activeSessionId.isNotBlank() ||
                    _uiState.value.connectionState != VpnConnectionState.Disconnected
                ) {
                    delay(CONFIG_SYNC_RETRY_DELAY_MS)
                    continue
                }

                val knownRevision = MmkvManager.decodeSettingsLong(
                    SKRYON_CONFIG_REVISION_PREF,
                    -1L,
                )
                val result = syncSkryonConfig(
                    context = getApplication(),
                    code = code,
                    revision = knownRevision,
                )
                if (!isActive) return@launch
                // A connect or a change of subscription can supersede an in-flight sync.
                // Never replace the selected profile or clear its session mid-connect.
                if (
                    code != savedActivationCode() ||
                    _uiState.value.connectionState != VpnConnectionState.Disconnected ||
                    MmkvManager.decodeSettingsString(SKRYON_VPN_SESSION_ID_PREF, "").orEmpty().isNotBlank()
                ) {
                    delay(CONFIG_SYNC_RETRY_DELAY_MS)
                    continue
                }

                if (!result.ok) {
                    if (result.reason in setOf("not_found", "expired", "banned", "not_bound", "upgrade_required")) {
                        removeSyncedSkryonConfig(result.error.ifBlank { "Доступ к серверу отключён" })
                        delay(CONFIG_SYNC_ACCESS_RETRY_DELAY_MS)
                    } else {
                        delay(CONFIG_SYNC_RETRY_DELAY_MS)
                    }
                    continue
                }

                MmkvManager.encodeSettings(SKRYON_CONFIG_REVISION_PREF, result.revision)
                if (result.reason == "session_inactive") {
                    delay(CONFIG_SYNC_RETRY_DELAY_MS)
                    continue
                }
                if (result.reason == "no_server" && result.config.isBlank()) {
                    removeSyncedSkryonConfig("Сервер удалён администратором")
                } else {
                    applySyncedSkryonConfig(result.config, result.serverId)
                }
                // Successful sync must never spin in a tight loop and flood
                // /api/config/sync while VPN connect is using the same backend.
                delay(CONFIG_SYNC_POLL_DELAY_MS)
            }
        }
    }

    private fun applySyncedSkryonConfig(config: String, serverId: Long) {
        val savedConfig = MmkvManager.decodeSettingsString(SKRYON_ACTIVATION_CONFIG_PREF, "")
            ?.trim()
            .orEmpty()
        if (savedConfig == config) {
            MmkvManager.encodeSettings(SKRYON_SERVER_ID_PREF, serverId)
            val location = savedSkryonConfigLocation()
            if (location != null && _uiState.value.selectedLocation.id == "unavailable") {
                applyLocations(listOf(location), "")
            }
            return
        }

        if (savedConfig.isNotBlank() && daemonRunning == true) {
            V2RayServiceManager.stopVServiceRuntime(getApplication())
        }
        MmkvManager.removeServerViaSubid(AppConfig.EMERY_BACKEND_SUBSCRIPTION_ID)

        val guid = runCatching { saveActivatedSkryonConfig(config) }
            .getOrElse {
                setDisconnectedWithError("Не удалось обновить сервер")
                return
            }
        MmkvManager.encodeSettings(SKRYON_ACTIVATION_CONFIG_PREF, config)
        MmkvManager.encodeSettings(SKRYON_SERVER_GUID_PREF, guid)
        MmkvManager.encodeSettings(SKRYON_SERVER_ID_PREF, serverId)

        // Syncing one assigned VLESS config is NOT a directory update.
        // Never overwrite a fresh multi-region list with just this server.
        if (_uiState.value.locations.none { it.id.toLongOrNull() != null }) {
            savedSkryonConfigLocation()?.let { location ->
                applyLocations(listOf(location), "")
            }
        }
        timerJob?.cancel()
        _uiState.update { state ->
            state.copy(
                connectionState = VpnConnectionState.Disconnected,
                elapsedSeconds = 0L,
                locationsError = "",
            )
        }
    }

    private fun removeSyncedSkryonConfig(message: String) {
        if (daemonRunning == true) {
            V2RayServiceManager.stopVServiceRuntime(getApplication())
        }
        clearActivatedSkryonConfig()
        timerJob?.cancel()

        val unavailable = VpnDemoData.unavailableLocations
        _uiState.update { state ->
            state.copy(
                locations = unavailable,
                selectedLocation = unavailable.first(),
                connectionState = VpnConnectionState.Disconnected,
                elapsedSeconds = 0L,
                locationsLoading = false,
                locationsError = message,
            )
        }
    }

    fun refreshLocations() {
        // UI creation, lifecycle resume, and network callbacks can coincide.
        // Do not cancel a valid request and restart it repeatedly.
        if (serversJob?.isActive == true) return
        serversJob = viewModelScope.launch {
            val now = System.currentTimeMillis()
            _uiState.update { state ->
                val stale = !VpnRegionFetchPolicy.isFresh(state.regionsLastUpdatedAtMillis, now)
                state.copy(
                    activationKey = savedActivationCode().ifBlank {
                        state.activationKey.ifBlank { DEFAULT_ACCESS_KEY }
                    },
                    // Never hide a previously loaded directory behind a spinner.
                    locationsLoading = state.locations.none { it.id.toLongOrNull() != null },
                    locations = if (stale) state.locations.map { it.copy(
                        availability = VpnRegionAvailability.CHECKING,
                    ) } else state.locations,
                    selectedLocation = if (stale) state.selectedLocation.copy(
                        availability = VpnRegionAvailability.CHECKING,
                    ) else state.selectedLocation,
                    regionsLastUpdatedAtMillis = if (stale) 0L else state.regionsLastUpdatedAtMillis,
                )
            }

            // A TV may need a few seconds for its first DNS/TLS handshake.
            // Retry once immediately instead of leaving the picker disabled
            // until the next 15-second UI poll. Never invent online status.
            var result: Result<List<EmeryBackendClient.BackendServer>> =
                Result.failure(IllegalStateException("server_list_timeout"))
            for (attempt in 0 until VpnRegionFetchPolicy.MAX_ATTEMPTS) {
                result = withTimeoutOrNull(VpnRegionFetchPolicy.REQUEST_TIMEOUT_MS) {
                    EmeryBackendClient.fetchVpnServers()
                } ?: Result.failure(IllegalStateException("server_list_timeout"))
                if (result.isSuccess || !VpnRegionFetchPolicy.shouldRetry(result.exceptionOrNull(), attempt)) {
                    break
                }
                delay(VpnRegionFetchPolicy.RETRY_DELAY_MS)
            }
            result.fold(
                onSuccess = { servers ->
                    val updateMessage = servers
                        .firstOrNull { it.healthStatus == "upgrade_required" }
                        ?.city
                        ?.trim().orEmpty()
                    if (updateMessage.isNotBlank()) {
                        removeSyncedSkryonConfig(updateMessage)
                        return@fold
                    }
                    // A directory is NOT the same thing as a list of working
                    // endpoints: show offline regions too, with their real
                    // server-reported state. "Auto" is a pseudo-location, not a
                    // country; the picker already has "Random region".
                    val locations = servers
                        .asSequence()
                        .filter { it.id > 0L && !it.city.equals("auto", ignoreCase = true) }
                        .map { server ->
                            VpnLocationOption(
                                id = server.id.toString(),
                                title = serverRegionTitle(
                                    server.city.ifBlank { "Server #${server.id}" },
                                    server.id.toInt(),
                                ),
                                availability = if (
                                    server.isAvailable &&
                                    server.healthStatus.lowercase() in setOf("healthy", "degraded")
                                ) VpnRegionAvailability.AVAILABLE else VpnRegionAvailability.UNAVAILABLE,
                            )
                        }
                        .distinctBy { it.id }
                        .toList()
                    // A successful empty directory is authoritative too.
                    // Do not keep deleted regions visible forever from cache.
                    VpnRegionDirectoryCache.save(locations)
                    if (locations.isNotEmpty()) {
                        applyLocations(locations, "", System.currentTimeMillis())
                    } else {
                        applyLocations(
                            VpnDemoData.unavailableLocations,
                            "Серверы пока недоступны",
                            System.currentTimeMillis(),
                        )
                    }
                },
                onFailure = { error ->
                    VpnUiDebugLogger.log(
                        hypothesisId = "H6",
                        location = "VpnMainViewModel.kt:refreshLocations",
                        message = "live server list refresh failed",
                        data = JSONObject().put("error", error.message ?: "unknown"),
                    )
                    useCachedRegionsWithoutAvailability("Не удалось проверить доступность регионов")
                },
            )
        }
    }

    fun markRegionsUnverifiedAfterNetworkLoss() {
        // A live snapshot ceases to be authoritative when the underlay is
        // lost. Keep only public names; no offline region may appear online.
        serversJob?.cancel()
        useCachedRegionsWithoutAvailability("Нет сети. Проверим регионы после подключения")
    }

    private fun useCachedRegionsWithoutAvailability(error: String) {
        // A temporary HTTP hiccup must not discard a still-fresh verified
        // snapshot. A real network-loss event always revokes it immediately.
        if (error == "Не удалось проверить доступность регионов" &&
            VpnRegionFetchPolicy.isFresh(
                _uiState.value.regionsLastUpdatedAtMillis,
                System.currentTimeMillis(),
            )
        ) {
            _uiState.update { it.copy(locationsLoading = false, locationsError = "") }
            return
        }
        val previouslyShown = _uiState.value.locations
            .filter { it.id.toLongOrNull() != null }
            .map { it.copy(availability = VpnRegionAvailability.CHECKING) }
        val cached = previouslyShown.ifEmpty { VpnRegionDirectoryCache.load() }
        val fallback = cached.ifEmpty {
            listOfNotNull(savedSkryonConfigLocation()?.copy(
                availability = VpnRegionAvailability.CHECKING,
            ))
        }
        applyLocations(
            fallback.ifEmpty { VpnDemoData.unavailableLocations },
            error,
        )
    }

    private fun applyLocations(
        locations: List<VpnLocationOption>,
        error: String,
        fetchedAtMillis: Long = 0L,
    ) {
        val safeLocations = locations.ifEmpty { VpnDemoData.unavailableLocations }
        _uiState.update { state ->
            val pinnedId = SkryonRegionPreference.pinnedServerId()?.toString()
            val activeId = if (state.connectionState == VpnConnectionState.Connected || daemonRunning == true) {
                MmkvManager.decodeSettingsLong(SKRYON_SERVER_ID_PREF, -1L).toString()
            } else {
                null
            }
            val selected = safeLocations.firstOrNull { it.id == activeId }
                ?: safeLocations.firstOrNull { it.id == pinnedId }
                // An unavailable manually pinned server is NEVER presented as
                // some other country. Keep the chosen ID visible to the user.
                ?: pinnedId?.let { id ->
                    state.selectedLocation.takeIf { it.id == id }
                        ?.copy(availability = VpnRegionAvailability.CHECKING)
                        ?: VpnLocationOption(id = id, title = "Выбранный регион недоступен")
                }
                ?: safeLocations.firstOrNull { it.id == state.selectedLocation.id }
                ?: safeLocations.first()
            state.copy(
                randomRegion = pinnedId == null,
                activationKey = savedActivationCode().ifBlank { state.activationKey.ifBlank { DEFAULT_ACCESS_KEY } },
                locations = safeLocations,
                selectedLocation = selected,
                locationsLoading = false,
                locationsError = error,
                regionsLastUpdatedAtMillis = fetchedAtMillis,
            )
        }
    }

    private fun savedSkryonConfigLocation(): VpnLocationOption? {
        val config = MmkvManager.decodeSettingsString(SKRYON_ACTIVATION_CONFIG_PREF, "")
            ?.trim()
            .orEmpty()
        if (!isImportProfileLink(config)) {
            return null
        }
        val serverId = MmkvManager.decodeSettingsLong(SKRYON_SERVER_ID_PREF, -1L)
        if (serverId <= 0L) {
            return null
        }
        return VpnLocationOption(
            id = serverId.toString(),
            title = titleFromConfigLink(config, 1),
            importText = config,
        )
    }

    private fun savedActivationCode(): String {
        return MmkvManager.decodeSettingsString(SKRYON_ACTIVATION_CODE_PREF, "")
            ?.trim()
            .orEmpty()
    }

    private fun isImportProfileLink(link: String): Boolean {
        val value = link.trim().lowercase()
        return value.contains("://") && !value.startsWith("http://") && !value.startsWith("https://")
    }

    private fun titleFromConfigLink(link: String, index: Int): String {
        val rawTitle = link.substringAfter('#', "").trim()
        val decodedTitle = try {
            URLDecoder.decode(rawTitle, StandardCharsets.UTF_8.name()).trim()
        } catch (_: Exception) {
            rawTitle
        }

        val fromRemark = serverRegionTitleOrBlank(decodedTitle)
        if (fromRemark.isNotBlank()) return fromRemark

        val host = link.substringAfter('@', "")
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore(':')
            .trim()
        val fromHost = serverRegionTitleOrBlank(host)
        if (fromHost.isNotBlank()) return fromHost

        return decodedTitle.ifBlank { "$DEFAULT_REGION_TITLE #$index" }
    }

    private fun serverRegionTitle(raw: String, index: Int): String {
        return serverRegionTitleOrBlank(raw).ifBlank {
            raw.trim().takeIf { it.isNotBlank() } ?: "$DEFAULT_REGION_TITLE #$index"
        }
    }

    private fun serverRegionTitleOrBlank(raw: String): String {
        val value = raw.trim()
        if (value.isBlank()) return ""

        val lower = value.lowercase()
            .replace('_', '-')
            .replace('.', '-')
            .replace(' ', '-')

        val code = when {
            hasRegionToken(lower, "de") || lower.contains("germany") || lower.contains("deutschland") || lower.contains("герман") || lower.contains("frankfurt") || lower.contains("франкфурт") -> "DE"
            hasRegionToken(lower, "nl") || lower.contains("netherlands") || lower.contains("nederland") || lower.contains("нидер") || lower.contains("amsterdam") || lower.contains("амстердам") -> "NL"
            hasRegionToken(lower, "fr") || lower.contains("france") || lower.contains("франц") || lower.contains("paris") || lower.contains("париж") -> "FR"
            hasRegionToken(lower, "ru") || lower.contains("russia") || lower.contains("росси") || lower.contains("moscow") || lower.contains("москва") -> "RU"
            hasRegionToken(lower, "eu") || lower.contains("europe") || lower.contains("европ") -> "EU"
            hasRegionToken(lower, "pl") || lower.contains("poland") || lower.contains("польш") || lower.contains("warsaw") || lower.contains("варшав") -> "PL"
            hasRegionToken(lower, "uk") || hasRegionToken(lower, "gb") || lower.contains("united-kingdom") || lower.contains("london") || lower.contains("лондон") -> "UK"
            hasRegionToken(lower, "us") || hasRegionToken(lower, "usa") || lower.contains("united-states") || lower.contains("america") || lower.contains("new-york") -> "US"
            hasRegionToken(lower, "se") || lower.contains("sweden") || lower.contains("stockholm") -> "SE"
            hasRegionToken(lower, "fi") || lower.contains("finland") || lower.contains("helsinki") -> "FI"
            hasRegionToken(lower, "es") || lower.contains("spain") || lower.contains("madrid") -> "ES"
            hasRegionToken(lower, "it") || lower.contains("italy") || lower.contains("milan") || lower.contains("rome") -> "IT"
            hasRegionToken(lower, "tr") || lower.contains("turkey") || lower.contains("istanbul") -> "TR"
            hasRegionToken(lower, "sg") || lower.contains("singapore") -> "SG"
            else -> ""
        }

        return if (code.isBlank()) "" else "$DEFAULT_REGION_TITLE $code"
    }

    private fun hasRegionToken(value: String, token: String): Boolean {
        return Regex("(^|[^a-z0-9])${Regex.escape(token.lowercase())}([^a-z0-9]|$)").containsMatchIn(value)
    }

    fun onActivationKeyChanged(value: String) {
        VpnUiDebugLogger.log(
            hypothesisId = "H4",
            location = "VpnMainViewModel.kt:onActivationKeyChanged",
            message = "activation key changed",
            data = JSONObject().put("length", value.length),
        )
        _uiState.update { state ->
            state.copy(activationKey = value.ifBlank { DEFAULT_ACCESS_KEY })
        }
    }

    suspend fun activateReplacementCode(rawCode: String): Result<Unit> {
        if (_uiState.value.connectionState != VpnConnectionState.Disconnected || daemonRunning == true) {
            return Result.failure(IllegalStateException("Сначала отключите VPN"))
        }

        val normalized = sanitizeSkryonActivationCode(rawCode)
        if (normalized.length != SKRYON_ACTIVATION_CODE_LENGTH) {
            return Result.failure(IllegalArgumentException("Введите код полностью"))
        }
        val formatted = formatSkryonActivationCode(normalized)
        val activation = activateSkryonCode(
            context = getApplication(),
            code = normalized,
            formattedCode = formatted,
        )
        if (!activation.ok) {
            return Result.failure(
                IllegalStateException(activation.error.ifBlank { "Ошибка активации" }),
            )
        }

        return runCatching {
            val confirmedCode = activation.code.ifBlank { formatted }
            MmkvManager.decodeSettingsString(SKRYON_SERVER_GUID_PREF)?.let { oldGuid ->
                if (oldGuid.isNotBlank()) MmkvManager.removeServer(oldGuid)
            }
            MmkvManager.removeServerViaSubid(AppConfig.EMERY_BACKEND_SUBSCRIPTION_ID)
            MmkvManager.encodeSettings(SKRYON_ACTIVATION_CODE_PREF, confirmedCode)
            MmkvManager.encodeSettings(SKRYON_ACTIVATION_CONFIG_PREF, "")
            MmkvManager.encodeSettings(SKRYON_SERVER_GUID_PREF, "")
            MmkvManager.encodeSettings(SKRYON_SERVER_ID_PREF, -1L)
            MmkvManager.encodeSettings(SKRYON_CONFIG_REVISION_PREF, -1L)
            MmkvManager.encodeSettings(SKRYON_VPN_SESSION_ID_PREF, "")
            // A new activation code should not inherit a pin from somebody
            // else's subscription. Reset explicitly to Random.
            SkryonRegionPreference.selectRandom()

            _uiState.update { state ->
                state.copy(
                    activationKey = confirmedCode,
                    locations = VpnDemoData.unavailableLocations,
                    selectedLocation = VpnDemoData.unavailableLocations.first(),
                    randomRegion = true,
                    locationsLoading = true,
                    locationsError = "",
                )
            }
            refreshLocations()
            startSkryonConfigSync()
        }.onFailure { error ->
            VpnUiDebugLogger.log(
                hypothesisId = "H13",
                location = "VpnMainViewModel.kt:activateReplacementCode",
                message = "replacement activation failed locally",
                data = JSONObject().put("error", error.message ?: "unknown"),
            )
        }
    }

    fun onLocationSelected(location: String) {
        if (location == SkryonRegionPreference.RANDOM_REGION_ID) {
            SkryonRegionPreference.selectRandom()
            _uiState.update { it.copy(randomRegion = true) }
            return
        }
        val selected = _uiState.value.locations.firstOrNull {
            it.id == location || it.title == location
        } ?: return
        val poolId = selected.id.toLongOrNull() ?: return
        SkryonRegionPreference.pinServer(poolId)
        VpnUiDebugLogger.log(
            hypothesisId = "H5",
            location = "VpnMainViewModel.kt:onLocationSelected",
            message = "location selected",
            data = JSONObject()
                .put("location", selected.title)
                .put("serverId", selected.id),
        )
        _uiState.update { state ->
            state.copy(selectedLocation = selected, randomRegion = false)
        }
    }

    /** Background retry delegates pool selection to the capacity-aware worker. */
    fun onAutoReconnectClick() {
        // Physical connectivity just returned. A boot attempt may already be
        // awaiting WorkManager backoff after the TV's early Wi-Fi handshake.
        SkryonVpnAutoConnectScheduler.requestOnNetworkReady(getApplication())
    }

    fun onConnectClick(startVpnService: (String) -> Boolean = { true }) {
        if (_uiState.value.disconnectInProgress) return
        val currentState = _uiState.value.let { state ->
            state.copy(activationKey = state.activationKey.ifBlank { savedActivationCode().ifBlank { DEFAULT_ACCESS_KEY } })
        }
        AgentDebugNdjsonLogger.log(
            hypothesisId = "H1",
            location = "VpnMainViewModel.kt:onConnectClick",
            message = "premium_connect_clicked",
            runId = "dynamic-server-list",
            data = JSONObject()
                .put("state", currentState.connectionState.name)
                .put("activationKeyLen", currentState.activationKey.length)
                .put("activationKeyBlank", false)
                .put("selectedServerId", currentState.selectedLocation.id),
        )
        if (currentState.connectionState != VpnConnectionState.Disconnected) {
            VpnUiDebugLogger.log(
                hypothesisId = "H3",
                location = "VpnMainViewModel.kt:onConnectClick",
                message = "connect ignored due to state",
                data = JSONObject().put("state", currentState.connectionState.name),
            )
            return
        }

        // Only an explicit user connect (or approved automatic retry) may
        // re-arm background reconnection after a manual disconnect.
        SkryonVpnConnectionIntent.markUserConnected()
        // Recurring fallback must exist even if the FIRST connection fails
        // before a verified tunnel is established.
        SkryonVpnAutoConnectScheduler.ensureScheduled(getApplication())
        connectionAttempt += 1L
        val attempt = connectionAttempt
        preserveConnectionFailure = false
        awaitingStartConfirmation = false
        connectJob?.cancel()
        timerJob?.cancel()
        trafficVerificationJob?.cancel()
        serviceStateRecheckJob?.cancel()

        _uiState.update { state ->
            state.copy(
                activationKey = state.activationKey.ifBlank { savedActivationCode().ifBlank { DEFAULT_ACCESS_KEY } },
                connectionState = VpnConnectionState.Connecting,
                elapsedSeconds = 0L,
                locationsError = "",
            )
        }
        VpnUiDebugLogger.log(
            hypothesisId = "H3",
            location = "VpnMainViewModel.kt:onConnectClick",
            message = "state moved to connecting",
            runId = "vpn-connect",
            data = JSONObject().put("attempt", attempt),
        )

        connectJob = viewModelScope.launch {
            val updateContext = getApplication<android.app.Application>()
            com.v2ray.ang.update.AndroidUpdates.check(updateContext)
            if (com.v2ray.ang.update.AndroidUpdates.blocked(updateContext)) {
                setDisconnectedWithError("Требуется обновление Skryon.")
                return@launch
            }
            val heartbeatBeforeQuery = SkryonVpnConnectionIntent.vpnServiceHeartbeatAt()
            val coreResponse = refreshDaemonStateForConnect()
            val sessionPresent = !MmkvManager.decodeSettingsString(
                SKRYON_VPN_SESSION_ID_PREF, "",
            ).isNullOrBlank()
            val vpnTransport = tunnelVerifier.vpnTransportPresent()
            // A package update can kill the core without calling onDestroy.
            // A recent persisted heartbeat then survives for up to 20 seconds.
            // If Android cannot confirm the TUN, allow a running daemon one
            // heartbeat interval to prove it is still alive (no traffic needed).
            var heartbeatAdvanced = SkryonVpnConnectionIntent.isVpnServiceAlive() &&
                SkryonVpnConnectionIntent.vpnServiceHeartbeatAt() > heartbeatBeforeQuery
            if (sessionPresent && !stopRequested && coreResponse == null &&
                vpnTransport != true && !heartbeatAdvanced &&
                SkryonVpnConnectionIntent.isVpnServiceAlive()
            ) {
                repeat(12) {
                    if (!heartbeatAdvanced && !stopRequested) {
                        delay(500L)
                        heartbeatAdvanced = SkryonVpnConnectionIntent.isVpnServiceAlive() &&
                            SkryonVpnConnectionIntent.vpnServiceHeartbeatAt() > heartbeatBeforeQuery
                    }
                }
            }
            if (attempt != connectionAttempt ||
                _uiState.value.connectionState != VpnConnectionState.Connecting
            ) return@launch
            // A positive state event during the observation window is fresh.
            // A cached true value from before the query is not.
            val confirmedCore = coreResponse ?: if (heartbeatAdvanced) true else null
            val resume = shouldResumeExistingVpnTunnel(
                serviceAlive = SkryonVpnConnectionIntent.isVpnServiceAlive(),
                sessionPresent = sessionPresent,
                stopRequested = stopRequested,
                coreRespondedRunning = confirmedCore,
                vpnTransportPresent = vpnTransport,
                heartbeatAdvanced = heartbeatAdvanced,
            )
            VpnUiDebugLogger.log(
                hypothesisId = "H-LIFECYCLE",
                location = "VpnMainViewModel.kt:onConnectClick",
                message = "existing tunnel resume decision",
                runId = "vpn-connect",
                data = JSONObject()
                    .put("resume", resume)
                    .put("heartbeatAdvanced", heartbeatAdvanced)
                    .put("coreRespondedRunning", coreResponse == true)
                    .put("vpnTransportPresent", vpnTransport == true)
                    .put("sessionPresent", sessionPresent),
            )
            if (resume) {
                daemonRunning = true
                awaitingStartConfirmation = true
                onDaemonStarted()
                return@launch
            }
            // Never replace a visible tunnel solely because a liveness query
            // failed; let the service settle rather than overwrite its lease.
            if (sessionPresent && vpnTransport == true && coreResponse != false) {
                setDisconnectedWithError("VPN ещё восстанавливается. Повторите подключение")
                return@launch
            }
            // The old cached running flag cannot demand STOP of a dead core.
            if (coreResponse != true && vpnTransport == false && !heartbeatAdvanced) {
                daemonRunning = false
            }

            val accessVerification = EmeryBackendClient.fetchProfile(
                accessKey = currentState.activationKey,
                requireDeviceInventory = false,
            )
            accessVerification.fold(
                onSuccess = { profile ->
                    EmeryAccessManager.saveProfile(profile)
                    VpnUiDebugLogger.log(
                        hypothesisId = "H12",
                        location = "VpnMainViewModel.kt:onConnectClick",
                        message = "access refresh succeeded",
                        runId = "vpn-connect",
                        data = JSONObject().put("attempt", attempt),
                    )
                },
                onFailure = { error ->
                    val reason = error.message.orEmpty()
                    if (isBlockingAccessFailure(reason)) {
                        setDisconnectedWithError(deviceAccessError(reason))
                        VpnUiDebugLogger.log(
                            hypothesisId = "H12",
                            location = "VpnMainViewModel.kt:onConnectClick",
                            message = "access denied before VPN start",
                            runId = "vpn-connect",
                            data = JSONObject().put("error", reason.ifBlank { "unknown" }).put("attempt", attempt),
                        )
                        return@launch
                    }

                    VpnUiDebugLogger.log(
                        hypothesisId = "H12",
                        location = "VpnMainViewModel.kt:onConnectClick",
                        message = "optional access refresh unavailable; continuing with activated configuration",
                        runId = "vpn-connect",
                        data = JSONObject().put("error", reason.ifBlank { "unknown" }).put("attempt", attempt),
                    )
                },
            )

            val policyAssets = RegionalPolicyManager.prepareForConnection(getApplication())
            if (policyAssets.isFailure) {
                setDisconnectedWithError("Не удалось подготовить региональную политику")
                VpnUiDebugLogger.log(
                    hypothesisId = "H11",
                    location = "VpnMainViewModel.kt:onConnectClick",
                    message = "regional policy data refresh failed",
                    runId = "vpn-connect",
                    data = JSONObject()
                        .put("error", policyAssets.exceptionOrNull()?.message ?: "unknown")
                        .put("attempt", attempt),
                )
                return@launch
            }

            if (!stopStaleRuntimeBeforeProfileStart(attempt)) {
                if (attempt == connectionAttempt) {
                    setDisconnectedWithError("Не удалось остановить предыдущий VPN-сеанс")
                }
                return@launch
            }
            val result = EmeryVpnSync.connectionMutex.withLock {
                if (attempt != connectionAttempt || !SkryonVpnConnectionIntent.isArmed()) {
                    return@launch
                }
                releasePendingVpnSession(currentState.activationKey).fold(
                    onSuccess = { connectSelectedLocation(currentState) },
                    onFailure = { Result.failure(it) },
                )
            }
            result.fold(
                onSuccess = { payload ->
                    // A random assignment is visible as the real server once
                    // connected, but it must NOT pin a manual preference.
                    _uiState.update { state ->
                        val location = state.locations.firstOrNull { it.id == payload.serverId.toString() }
                            ?: VpnLocationOption(
                                id = payload.serverId.toString(),
                                title = serverRegionTitle(payload.city, payload.serverId.toInt()),
                            )
                        state.copy(selectedLocation = location)
                    }
                    if (attempt != connectionAttempt || _uiState.value.connectionState != VpnConnectionState.Connecting) {
                        releaseLeaseUnlessAutoRecovery()
                        return@fold
                    }

                    awaitingStartConfirmation = true
                    val serviceStartRequested = try {
                        startVpnService(payload.selectedGuid)
                    } catch (e: Exception) {
                        VpnUiDebugLogger.log(
                            hypothesisId = "H8",
                            location = "VpnMainViewModel.kt:onConnectClick",
                            message = "vpn service start threw",
                            runId = "vpn-connect",
                            data = JSONObject().put("error", e.message ?: "unknown").put("attempt", attempt),
                        )
                        false
                    }
                    if (!serviceStartRequested) {
                        awaitingStartConfirmation = false
                        releaseLeaseUnlessAutoRecovery()
                        setDisconnectedWithError("Не удалось запустить VPN-сервис")
                        VpnUiDebugLogger.log(
                            hypothesisId = "H8",
                            location = "VpnMainViewModel.kt:onConnectClick",
                            message = "vpn service start request failed",
                            runId = "vpn-connect",
                            data = JSONObject()
                                .put("serverId", payload.serverId)
                                .put("city", payload.city)
                                .put("attempt", attempt),
                        )
                        return@fold
                    }

                    VpnUiDebugLogger.log(
                        hypothesisId = "H10",
                        location = "VpnMainViewModel.kt:onConnectClick",
                        message = "VPN service start requested; waiting for runtime confirmation",
                        runId = "vpn-connect",
                        data = JSONObject()
                            .put("serverId", payload.serverId)
                            .put("city", payload.city)
                            .put("attempt", attempt),
                    )
                    scheduleServiceStateRecheck()
                },
                onFailure = { error ->
                    setDisconnectedWithError(vpnConnectError(error.message.orEmpty()))
                    VpnUiDebugLogger.log(
                        hypothesisId = "H7",
                        location = "VpnMainViewModel.kt:onConnectClick",
                        message = "connect failed",
                        runId = "vpn-connect",
                        data = JSONObject()
                            .put("serverId", currentState.selectedLocation.id)
                            .put("error", error.message ?: "unknown")
                            .put("attempt", attempt),
                    )
                },
            )
        }
    }

    private suspend fun stopStaleRuntimeBeforeProfileStart(attempt: Long): Boolean {
        if (daemonRunning != true) {
            VpnUiDebugLogger.log(
                hypothesisId = "H8",
                location = "VpnMainViewModel.kt:stopStaleRuntimeBeforeProfileStart",
                message = "no stale daemon reported before profile start",
                runId = "vpn-connect",
                data = JSONObject().put("attempt", attempt).put("runtimeRunning", false),
            )
            return true
        }

        val waiter = CompletableDeferred<Boolean>()
        stopWaiter = waiter
        stopRequested = true
        VpnUiDebugLogger.log(
            hypothesisId = "H8",
            location = "VpnMainViewModel.kt:stopStaleRuntimeBeforeProfileStart",
            message = "stopping stale VPN runtime before selected profile start",
            runId = "vpn-connect",
            data = JSONObject().put("attempt", attempt).put("runtimeRunning", true),
        )
        V2RayServiceManager.stopVServiceRuntime(getApplication())
        val stopped = withTimeoutOrNull(STALE_RUNTIME_STOP_TIMEOUT_MS) {
            waiter.await()
        } == true
        if (stopWaiter === waiter) {
            stopWaiter = null
        }
        if (stopped) {
            delay(STALE_RUNTIME_SETTLE_DELAY_MS)
        }
        return stopped
    }

    private fun isBlockingAccessFailure(reason: String): Boolean =
        isBlockingSkryonAccessFailure(reason)

    private fun deviceAccessError(reason: String): String =
        skryonAccessFailureMessage(reason)

    private fun vpnConnectError(reason: String): String =
        skryonConnectFailureMessage(reason)

    private fun scheduleAutomaticRecovery() {
        // A stale UI state is not evidence that the separate VPN process died.
        if (SkryonVpnConnectionIntent.isVpnServiceAlive()) return
        if (SkryonVpnConnectionIntent.shouldRetry(
                networkAvailable = true,
                vpnAlreadyRunning = false,
            )
        ) {
            SkryonVpnAutoConnectScheduler.ensureScheduled(getApplication())
            SkryonVpnAutoConnectScheduler.requestAfterUnexpectedStop(getApplication())
        }
    }

    private fun setDisconnectedWithError(message: String) {
        SkryonVpnConnectionIntent.finishUserConnectionAttempt()
        timerJob?.cancel()
        serviceStateRecheckJob?.cancel()
        _uiState.update { state ->
            state.copy(
                connectionState = VpnConnectionState.Disconnected,
                elapsedSeconds = 0L,
                locationsError = message,
            )
        }
        scheduleAutomaticRecovery()
    }

    private suspend fun connectSelectedLocation(
        state: VpnMainUiState,
    ): Result<EmeryVpnSync.ConnectServerResult> {
        val normalizedState = state.copy(
            activationKey = state.activationKey.ifBlank { savedActivationCode().ifBlank { DEFAULT_ACCESS_KEY } },
        )
        // The chooser may display offline and cached regions, but must
        // never send those IDs as an allegedly connectable pool.
        val availableIds = normalizedState.locations
            .filter { it.availability == VpnRegionAvailability.AVAILABLE }
            .mapNotNull { it.id.toLongOrNull() }
        val preferredId = if (normalizedState.randomRegion) null else SkryonRegionPreference.pinnedServerId()
        val serverId = chooseRegionPoolId(preferredId, availableIds)
            ?: return Result.failure(IllegalStateException("server_selection_refresh_required"))
        return EmeryVpnSync.connectToServer(normalizedState.activationKey, serverId)
    }

    fun onDisconnectClick(stopVpnService: () -> Unit = {}) {
        if (_uiState.value.disconnectInProgress) return
        SkryonVpnConnectionIntent.markUserDisconnected()
        SkryonVpnAutoConnectScheduler.cancel(getApplication())
        autoReconnectJob?.cancel()
        connectionAttempt += 1L
        preserveConnectionFailure = false
        awaitingStartConfirmation = false
        stopRequested = true
        val previousConnect = connectJob
        previousConnect?.cancel()
        timerJob?.cancel()
        trafficVerificationJob?.cancel()
        serviceStateRecheckJob?.cancel()

        val waiter = CompletableDeferred<Boolean>()
        stopWaiter = waiter
        _uiState.update { it.copy(disconnectInProgress = true, locationsError = "") }
        stopVpnService()
        // The daemon may still be starting and have no broadcast receiver.
        // Its onDestroy owns cleanup even in that case.
        val app = getApplication<Application>()
        val stoppingService = app.stopService(Intent(app, com.v2ray.ang.service.V2RayVpnService::class.java))
        viewModelScope.launch {
            val stopped = withTimeoutOrNull(STALE_RUNTIME_STOP_TIMEOUT_MS) {
                while (!waiter.isCompleted && (stoppingService || daemonRunning == true ||
                        SkryonVpnConnectionIntent.isVpnServiceAlive() || tunnelVerifier.vpnTransportPresent() != false)
                ) {
                    if (tunnelVerifier.vpnTransportPresent() == false &&
                        !SkryonVpnConnectionIntent.isVpnServiceAlive() && !isVpnDaemonResponsive()
                    ) break
                    delay(200L)
                }
                true
            } == true
            if (stopWaiter === waiter) stopWaiter = null
            if (!stopped) {
                _uiState.update {
                    it.copy(disconnectInProgress = false, locationsError = "Не удалось остановить предыдущий VPN-сеанс")
                }
                return@launch
            }
            daemonRunning = false
            _uiState.update {
                it.copy(connectionState = VpnConnectionState.Disconnected, elapsedSeconds = 0L)
            }
            previousConnect?.join()
            releaseCurrentVpnSession()
            _uiState.update { it.copy(disconnectInProgress = false) }
        }
    }


    private fun startTimer() {
        if (timerJob?.isActive == true) return
        timerJob = viewModelScope.launch {
            while (isActive) {
                delay(1000L)
                _uiState.update { state ->
                    if (state.connectionState == VpnConnectionState.Connected) {
                        state.copy(elapsedSeconds = state.elapsedSeconds + 1)
                    } else {
                        state.copy(
                            activationKey = state.activationKey.ifBlank {
                                savedActivationCode().ifBlank { DEFAULT_ACCESS_KEY }
                            },
                        )
                    }
                }

                // An Android service process may die without delivering a
                // STOP broadcast to this UI process. Catch it while Connected,
                // but do not mistake a failed website for a stopped VPN.
                val current = _uiState.value
                if (current.connectionState == VpnConnectionState.Connected &&
                    current.elapsedSeconds > 0L &&
                    current.elapsedSeconds % SERVICE_LIVENESS_CHECK_SECONDS == 0L &&
                    !SkryonVpnConnectionIntent.isVpnServiceAlive()
                ) {
                    val responsive = isVpnDaemonResponsive()
                    if (shouldReportUnexpectedVpnStop(
                            wasConnected = _uiState.value.connectionState == VpnConnectionState.Connected,
                            serviceHeartbeatAlive = SkryonVpnConnectionIntent.isVpnServiceAlive(),
                            coreRespondedRunning = responsive,
                            userWantsVpn = SkryonVpnConnectionIntent.isArmed(),
                            stopRequested = stopRequested,
                        )
                    ) {
                        VpnUiDebugLogger.log(
                            hypothesisId = "H-LIFECYCLE",
                            location = "VpnMainViewModel.kt:startTimer",
                            message = "verified tunnel service no longer responds; requesting recovery",
                            runId = "vpn-lifecycle",
                            data = JSONObject().put("elapsedSeconds", current.elapsedSeconds),
                        )
                        daemonRunning = false
                        // Leave the signed session to the recovery worker;
                        // an asynchronous release could revoke a new lease.
                        setDisconnectedWithError("VPN-сервис перестал отвечать. Восстанавливаем подключение")
                        return@launch
                    }
                }
            }
        }
    }

    private fun serviceEventName(key: Int): String {
        return when (key) {
            AppConfig.MSG_STATE_RUNNING -> "STATE_RUNNING"
            AppConfig.MSG_STATE_NOT_RUNNING -> "STATE_NOT_RUNNING"
            AppConfig.MSG_STATE_START_SUCCESS -> "START_SUCCESS"
            AppConfig.MSG_STATE_START_FAILURE -> "START_FAILURE"
            AppConfig.MSG_STATE_STOP_SUCCESS -> "STOP_SUCCESS"
            else -> "KEY_$key"
        }
    }

    override fun onCleared() {
        if (_uiState.value.connectionState == VpnConnectionState.Connecting && daemonRunning != true) {
            scheduleAutomaticRecovery()
        }
        connectionAttempt += 1L
        connectJob?.cancel()
        autoReconnectJob?.cancel()
        timerJob?.cancel()
        serversJob?.cancel()
        configSyncJob?.cancel()
        serviceStateRecheckJob?.cancel()
        trafficVerificationJob?.cancel()
        stopWaiter?.cancel()
        stateWaiter?.cancel()

        if (serviceReceiverRegistered) {
            MessageUtil.sendMsg2Service(getApplication(), AppConfig.MSG_UNREGISTER_CLIENT, "")
            runCatching {
                getApplication<Application>().unregisterReceiver(serviceStateReceiver)
            }
            serviceReceiverRegistered = false
        }

        super.onCleared()
    }
}
