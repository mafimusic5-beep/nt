package com.v2ray.ang.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.ProxyInfo
import android.net.VpnService
import android.os.Build
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.os.StrictMode
import android.util.Log
import androidx.annotation.RequiresApi
import com.v2ray.ang.AppConfig
import com.v2ray.ang.AppConfig.LOOPBACK
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.contracts.ServiceControl
import com.v2ray.ang.contracts.Tun2SocksControl
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.ManualDiagnosticCodes
import com.v2ray.ang.handler.ManualModeDebugLogger
import com.v2ray.ang.handler.ManualModeDiagnostics
import com.v2ray.ang.handler.NotificationManager
import com.v2ray.ang.handler.RegionalPolicyManager
import com.v2ray.ang.handler.EmeryAccessManager
import com.v2ray.ang.handler.EmeryVpnSync
import com.v2ray.ang.handler.SkryonVpnConnectionIntent
import com.v2ray.ang.handler.SkryonVpnAutoConnectScheduler
import com.v2ray.ang.handler.isPremiumVpnServiceStartAllowed
import com.v2ray.ang.handler.shouldAwaitAuthenticatedSystemStart
import com.v2ray.ang.handler.SettingsManager
import com.v2ray.ang.handler.V2RayServiceManager
import com.v2ray.ang.network.EmeryBackendClient
import com.v2ray.ang.ui.premium.SKRYON_ACTIVATION_CODE_PREF
import com.v2ray.ang.ui.premium.SKRYON_VPN_SESSION_ID_PREF
import com.v2ray.ang.ui.premium.SKRYON_VPN_IMPORT_FINGERPRINT_PREF
import com.v2ray.ang.ui.premium.SKRYON_SERVER_ID_PREF
import com.v2ray.ang.ui.premium.vpn.VpnTunnelTrafficVerifier
import com.v2ray.ang.security.DeviceBoundVlessProxy
import com.v2ray.ang.security.EmeryDeviceGateConfig
import com.v2ray.ang.util.MyContextWrapper
import com.v2ray.ang.util.MessageUtil
import com.v2ray.ang.util.Utils
import java.lang.ref.SoftReference
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@SuppressLint("VpnServicePolicy")
class V2RayVpnService : VpnService(), ServiceControl {
    private lateinit var mInterface: ParcelFileDescriptor
    @Volatile
    private var isRunning = false
    private var tun2SocksService: Tun2SocksControl? = null
    private var deviceGateProxy: DeviceBoundVlessProxy? = null
    private var pendingDeviceGate: DeviceBoundVlessProxy.ResolvedDescriptor? = null
    private val sessionScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var sessionHeartbeatJob: Job? = null
    private var serviceLivenessJob: Job? = null
    private var trafficWatchdogJob: Job? = null
    @Volatile
    private var lastSignedRenewalAt = 0L
    @Volatile
    private var consecutiveSignedRenewals = 0
    private var systemRecoveryJob: Job? = null
    @Volatile
    private var serviceLeaseId: String = ""
    // Network callbacks wake the retry loop immediately when Wi-Fi/mobile
    // returns instead of waiting for the next 5s/30s heartbeat tick.
    private val underlayChanges = Channel<Unit>(Channel.CONFLATED)
    private val trafficNetworkChanges = Channel<Unit>(Channel.CONFLATED)
    @Volatile
    private var stopInProgress = false
    @Volatile
    private var vpnInterfaceClosed = false

    /**destroy
     * Unfortunately registerDefaultNetworkCallback is going to return our VPN interface: https://android.googlesource.com/platform/frameworks/base/+/dda156ab0c5d66ad82bdcf76cda07cbc0a9c8a2e
     *
     * This makes doing a requestNetwork with REQUEST necessary so that we don't get ALL possible networks that
     * satisfies default network capabilities but only THE default network. Unfortunately we need to have
     * android.permission.CHANGE_NETWORK_STATE to be able to call requestNetwork.
     *
     * Source: https://android.googlesource.com/platform/frameworks/base/+/2df4c7d/services/core/java/com/android/server/ConnectivityService.java#887
     */
    @delegate:RequiresApi(Build.VERSION_CODES.P)
    private val defaultNetworkRequest by lazy {
        NetworkRequest.Builder()
            .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_RESTRICTED)
            // Never accidentally use our own VPN as its underlying network.
            .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
            .build()
    }

    private val connectivity by lazy { getSystemService(CONNECTIVITY_SERVICE) as ConnectivityManager }

    @delegate:RequiresApi(Build.VERSION_CODES.P)
    private val defaultNetworkCallback by lazy {
        object : ConnectivityManager.NetworkCallback() {
            private var currentUnderlay: Network? = null
            private var validated = false

            override fun onAvailable(network: Network) {
                if (currentUnderlay == network) return
                currentUnderlay = network
                validated = false
                setUnderlyingNetworks(arrayOf(network))
                signalNetworkChange()
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                if (currentUnderlay != network) return
                val isValidated = networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED)
                if (validated == isValidated) return
                validated = isValidated
                signalNetworkChange()
            }

            override fun onLost(network: Network) {
                if (currentUnderlay != network) return
                currentUnderlay = null
                validated = false
                // Let Android select the system default until the request
                // delivers the replacement Wi-Fi, Ethernet or cellular network.
                setUnderlyingNetworks(null)
                signalNetworkChange()
            }

            private fun signalNetworkChange() {
                underlayChanges.trySend(Unit)
                trafficNetworkChanges.trySend(Unit)
            }
        }
    }


    override fun onCreate() {
        super.onCreate()
        Log.i(AppConfig.TAG, "StartCore-VPN: Service created")
        val policy = StrictMode.ThreadPolicy.Builder().permitAll().build()
        StrictMode.setThreadPolicy(policy)
        V2RayServiceManager.serviceControl = SoftReference(this)
    }

    override fun onRevoke() {
        Log.w(AppConfig.TAG, "StartCore-VPN: Permission revoked")
        // Android revoked our permission, therefore this is not a transient
        // internet outage and the app must not attempt to restart silently.
        SkryonVpnConnectionIntent.markUserDisconnected()
        stopAllService()
    }

//    override fun onLowMemory() {
//        stopV2Ray()
//        super.onLowMemory()
//    }

    override fun onDestroy() {
        val wasAwaitingSystemRecovery = systemRecoveryJob != null
        systemRecoveryJob?.cancel()
        systemRecoveryJob = null
        if (isRunning || (::mInterface.isInitialized && !vpnInterfaceClosed)) {
            stopAllService(stopServiceInstance = false)
        }
        SkryonVpnConnectionIntent.clearVpnServiceHeartbeat()
        underlayChanges.close()
        trafficNetworkChanges.close()
        sessionScope.cancel()
        super.onDestroy()
        Log.i(AppConfig.TAG, "StartCore-VPN: Service destroyed")
        NotificationManager.cancelNotification()
        // Preserve the old signed lease identifier after an UNEXPECTED stop.
        // The scheduled worker must release it BEFORE requesting a new lease:
        // clearing it here would let a late server-side release revoke a
        // newly reacquired session for the same device.
        // The waiting-only service has already queued the recovery worker.
        // Do not generate another recovery chain merely because its wait expired.
        if (!wasAwaitingSystemRecovery && SkryonVpnConnectionIntent.shouldRetry(
                networkAvailable = true,
                vpnAlreadyRunning = false,
            )
        ) {
            SkryonVpnAutoConnectScheduler.ensureScheduled(applicationContext)
            SkryonVpnAutoConnectScheduler.requestAfterUnexpectedStop(applicationContext)
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (com.v2ray.ang.update.AndroidUpdates.blocked(this)) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        Log.i(AppConfig.TAG, "StartCore-VPN: Service command received")
        // Never start a cached signed Skryon pool config in legacy/manual mode
        // after the registered-device identity has been cleared or revoked.
        val selectedGuid = MmkvManager.getSelectServer()
        if (selectedGuid != null &&
            selectedGuid in MmkvManager.decodeServerList(AppConfig.EMERY_BACKEND_SUBSCRIPTION_ID) &&
            EmeryAccessManager.loadProfile() == null
        ) {
            Log.w(AppConfig.TAG, "StartCore-VPN: Cached Skryon pool lacks registered device")
            stopSelf(startId)
            return START_NOT_STICKY
        }
        // A repeated start (including an explicit Connect or OS replay) must
        // NEVER rebuild the live TUN. Re-establishing the interface closes the
        // old descriptor, disconnects every app and needlessly resets Xray.
        // Wi-Fi/mobile outages are already handled by the live service.
        if (stopInProgress) {
            Log.i(AppConfig.TAG, "StartCore-VPN: ignoring start during shutdown")
            return START_NOT_STICKY
        }
        if (shouldKeepExistingVpnInterface(isRunning, stopInProgress)) {
            Log.i(AppConfig.TAG, "StartCore-VPN: retaining live interface on duplicate start")
            return START_STICKY
        }
        // Android Always-on VPN can relaunch us after STOP. Respect the
        // explicitly persisted user preference before starting a new tunnel.
        if (EmeryAccessManager.loadProfile() != null) {
            // Android Always-on / OS restarts do not carry the internal start
            // marker. Do not boot a saved premium tunnel with an expired lease.
            // Only the signed backend acquire flow in AutoConnectWorker may
            // launch a background premium session.
            if (intent?.hasExtra(SkryonVpnConnectionIntent.EXTRA_EXPLICIT_VPN_CONNECT) != true) {
                // Android may start this service directly for Always-on or
                // START_STICKY recovery. Stay in a legitimate foreground state
                // while the existing authenticated worker obtains a new lease.
                // Never start the cached tunnel before that worker succeeds.
                return awaitAuthenticatedSystemStart(startId)
            }
            val explicitStart = intent?.getBooleanExtra(
                SkryonVpnConnectionIntent.EXTRA_EXPLICIT_VPN_CONNECT,
                false,
            ) == true
            if (!isPremiumVpnServiceStartAllowed(
                    userRequestedConnection = SkryonVpnConnectionIntent.isArmed(),
                    autoConnectEnabled = MmkvManager.decodeStartOnBoot(),
                    explicitUserStart = explicitStart,
                )
            ) {
                Log.i(AppConfig.TAG, "StartCore-VPN: Auto-start blocked by user settings")
                stopSelf(startId)
                return START_NOT_STICKY
            }
        }
        systemRecoveryJob?.cancel()
        systemRecoveryJob = null
        try {
            serviceLeaseId = MmkvManager.decodeSettingsString(SKRYON_VPN_SESSION_ID_PREF, "")
                ?.trim().orEmpty()
            // Become a foreground service before resolving the gateway,
            // preparing TUN, or loading the native environment.
            NotificationManager.showRecoveryNotification(restoring = false)
            Log.i(AppConfig.TAG, "StartCore-VPN: foreground established before native setup")
            if (!RegionalPolicyManager.isPolicyReadyForServiceStart(this)) {
                Log.e(AppConfig.TAG, "StartCore-VPN: Russia policy data is stale or incomplete")
                MessageUtil.sendMsg2UI(this, AppConfig.MSG_STATE_START_FAILURE, "")
                stopAllService()
                return START_NOT_STICKY
            }
            if (!prepareDeviceGate()) {
                Log.e(AppConfig.TAG, "StartCore-VPN: Device gate metadata is missing or invalid")
                MessageUtil.sendMsg2UI(this, AppConfig.MSG_STATE_START_FAILURE, "")
                stopAllService()
                return START_NOT_STICKY
            }
            if (setupVpnService()) {
                startService()
            }
        } catch (e: Throwable) {
            Log.e(AppConfig.TAG, "StartCore-VPN: Unhandled exception in onStartCommand", e)
            ManualModeDiagnostics.reportError(
                code = ManualDiagnosticCodes.UNKNOWN_EXCEPTION,
                message = "Unhandled exception while starting VPN service",
                source = "V2RayVpnService",
                details = e.message.orEmpty(),
            )
            MessageUtil.sendMsg2UI(this, AppConfig.MSG_STATE_START_FAILURE, "")
            stopAllService()
        }
        return START_STICKY
        //return super.onStartCommand(intent, flags, startId)
    }

    private fun awaitAuthenticatedSystemStart(startId: Int): Int {
        if (!shouldAwaitAuthenticatedSystemStart(
                autoConnectEnabled = MmkvManager.decodeStartOnBoot(),
                userRequestedConnection = SkryonVpnConnectionIntent.isArmed(),
                vpnPermissionGranted = VpnService.prepare(this) == null,
            )
        ) {
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (systemRecoveryJob?.isActive == true) return START_STICKY
        return try {
            NotificationManager.showRecoveryNotification()
            // This process owns the VPN core. Since it is not running, any
            // previous liveness pulse belongs to a dead instance.
            if (!V2RayServiceManager.isRunning()) {
                SkryonVpnConnectionIntent.clearVpnServiceHeartbeat()
            }
            SkryonVpnAutoConnectScheduler.ensureScheduled(applicationContext)
            SkryonVpnAutoConnectScheduler.requestOnce(applicationContext)
            systemRecoveryJob = sessionScope.launch(Dispatchers.Main) {
                repeat(18) {
                    delay(5_000L)
                    if (isRunning || stopInProgress) return@launch
                    if (!shouldAwaitAuthenticatedSystemStart(
                            MmkvManager.decodeStartOnBoot(),
                            SkryonVpnConnectionIntent.isArmed(),
                            VpnService.prepare(this@V2RayVpnService) == null,
                        )
                    ) {
                        stopSelf()
                        return@launch
                    }
                }
                // WorkManager remains responsible for constrained retries.
                // Do not keep a waiting-only process alive indefinitely.
                Log.i(AppConfig.TAG, "StartCore-VPN: system recovery wait expired")
                if (!isRunning && !stopInProgress) stopSelf()
            }
            Log.i(AppConfig.TAG, "StartCore-VPN: system foreground recovery waiting for authorized lease")
            START_STICKY
        } catch (error: Exception) {
            Log.w(AppConfig.TAG, "StartCore-VPN: system recovery scheduling failed (${error.javaClass.simpleName})")
            stopSelf(startId)
            START_NOT_STICKY
        }
    }

    override fun getService(): Service {
        return this
    }

    override fun startService() {
        if (!::mInterface.isInitialized) {
            Log.e(AppConfig.TAG, "StartCore-VPN: Interface not initialized")
            return
        }
        val resolvedGate = pendingDeviceGate
        if (resolvedGate != null) {
            val lowRam = (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).isLowRamDevice
            val proxy = DeviceBoundVlessProxy(lowRam = lowRam) { socket -> protect(socket) }
            if (!proxy.start(resolvedGate)) {
                Log.e(AppConfig.TAG, "StartCore-VPN: Device gate could not bind")
                proxy.stop()
                stopAllService()
                return
            }
            deviceGateProxy = proxy
        }
        if (!V2RayServiceManager.startCoreLoop(mInterface)) {
            Log.e(AppConfig.TAG, "StartCore-VPN: Failed to start core loop")
            stopAllService()
            return
        }
        startServiceLivenessHeartbeat()
        startSessionHeartbeat()
        startTrafficWatchdog()
    }

    override fun stopService() {
        stopAllService()
    }

    override fun vpnProtect(socket: Int): Boolean {
        return protect(socket)
    }

    override fun attachBaseContext(newBase: Context?) {
        val context = newBase?.let {
            MyContextWrapper.wrap(newBase, SettingsManager.getLocale())
        }
        super.attachBaseContext(context)
    }

    private fun prepareDeviceGate(): Boolean {
        deviceGateProxy?.stop()
        deviceGateProxy = null
        pendingDeviceGate = null
        val selectedGuid = MmkvManager.getSelectServer()?.trim().orEmpty()
        val profile = MmkvManager.decodeServerConfig(selectedGuid)
        if (!EmeryDeviceGateConfig.isGateProfile(profile)) {
            return true
        }
        val assignedPolicy = MmkvManager.decodeSettingsString(EmeryVpnSync.SESSION_POLICY_PREF, "")
        if (assignedPolicy != RegionalPolicyManager.connectionPolicy()) {
            Log.w(AppConfig.TAG, "StartCore-VPN: Assigned profile has a stale regional policy")
            return false
        }
        val descriptor = EmeryDeviceGateConfig.descriptorFor(profile) ?: return false
        return runCatching {
            pendingDeviceGate = DeviceBoundVlessProxy.resolve(descriptor)
            true
        }.getOrElse { error ->
            Log.e(AppConfig.TAG, "StartCore-VPN: Device gate address resolution failed", error)
            false
        }
    }

    /**
     * Sets up the VPN service.
     * Prepares the VPN and configures it if preparation is successful.
     */
    private fun setupVpnService(): Boolean {
        val prepare = prepare(this)
        if (prepare != null) {
            Log.e(AppConfig.TAG, "StartCore-VPN: Permission not granted")
            ManualModeDiagnostics.reportError(
                code = ManualDiagnosticCodes.VPN_PERMISSION_DENIED,
                message = "VPN permission is not granted",
                source = "V2RayVpnService",
                details = "prepare() returned non-null intent",
            )
            stopSelf()
            return false
        }

        if (configureVpnService() != true) {
            Log.e(AppConfig.TAG, "StartCore-VPN: Configuration failed")
            ManualModeDiagnostics.reportError(
                code = ManualDiagnosticCodes.VPN_SERVICE_START_FAILED,
                message = "VPN interface configuration failed",
                source = "V2RayVpnService",
                details = "configureVpnService returned false",
            )
            stopSelf()
            return false
        }

        return runTun2socks()
    }

    /**
     * Configures the VPN service.
     * @return True if the VPN service was configured successfully, false otherwise.
     */
    private fun configureVpnService(): Boolean {
        val builder = Builder()

        // Configure network settings (addresses, routing and DNS)
        configureNetworkSettings(builder)

        // Configure app-specific settings (session name and per-app proxy)
        configurePerAppProxy(builder)

        // Close the old interface since the parameters have been changed
        try {
            if (::mInterface.isInitialized) {
                mInterface.close()
            }
        } catch (e: Exception) {
            Log.w(AppConfig.TAG, "Failed to close old interface", e)
        }

        // Configure platform-specific features
        configurePlatformFeatures(builder)

        // Create a new interface using the builder and save the parameters
        try {
            mInterface = builder.establish()!!
            vpnInterfaceClosed = false
            isRunning = true
            return true
        } catch (e: Exception) {
            Log.e(AppConfig.TAG, "Failed to establish VPN interface", e)
            stopAllService()
        }
        return false
    }

    /**
     * Configures the basic network settings for the VPN.
     * This includes IP addresses, routing rules, and DNS servers.
     *
     * @param builder The VPN Builder to configure
     */
    private fun configureNetworkSettings(builder: Builder) {
        val vpnConfig = SettingsManager.getCurrentVpnInterfaceAddressConfig()
        val bypassLan = SettingsManager.routingRulesetsBypassLan()

        // Configure IPv4 settings
        builder.setMtu(SettingsManager.getVpnMtu())
        builder.addAddress(vpnConfig.ipv4Client, 30)

        // Configure routing rules
        if (bypassLan) {
            AppConfig.ROUTED_IP_LIST.forEach {
                val addr = it.split('/')
                builder.addRoute(addr[0], addr[1].toInt())
            }
        } else {
            builder.addRoute("0.0.0.0", 0)
        }

        // Russia policy must also capture IPv6; otherwise an app could bypass
        // the IPv4 restrictions whenever the device has native IPv6 access.
        val captureIpv6 =
            RegionalPolicyManager.isRussiaModeEnabled() ||
                MmkvManager.decodeSettingsBool(AppConfig.PREF_PREFER_IPV6)
        if (captureIpv6) {
            builder.addAddress(vpnConfig.ipv6Client, 126)
            if (bypassLan) {
                builder.addRoute("2000::", 3) // Currently only 1/8 of total IPv6 is in use
                builder.addRoute("fc00::", 18) // Xray-core default FakeIPv6 Pool
            } else {
                builder.addRoute("::", 0)
            }
        }

        // Configure DNS servers
        //if (MmkvManager.decodeSettingsBool(AppConfig.PREF_LOCAL_DNS_ENABLED) == true) {
        //  builder.addDnsServer(PRIVATE_VLAN4_ROUTER)
        //} else {
        val lowRam = (getSystemService(ACTIVITY_SERVICE) as android.app.ActivityManager).isLowRamDevice
        val configuredDns = SettingsManager.getVpnDnsServers()
        val dnsServers = lowRamVpnDnsServers(
            configured = configuredDns,
            lowRam = lowRam,
            premium = EmeryAccessManager.loadProfile() != null,
        )
        dnsServers.forEach {
            if (Utils.isPureIpAddress(it)) {
                builder.addDnsServer(it)
            }
        }

        builder.setSession(V2RayServiceManager.getRunningServerName())
    }

    /**
     * Configures platform-specific VPN features for different Android versions.
     *
     * @param builder The VPN Builder to configure
     */
    private fun configurePlatformFeatures(builder: Builder) {
        // Android P (API 28) and above: Configure network callbacks
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                connectivity.requestNetwork(defaultNetworkRequest, defaultNetworkCallback)
            } catch (e: Exception) {
                Log.e(AppConfig.TAG, "StartCore-VPN: Failed to request network", e)
            }
        }

        // Android Q (API 29) and above: Configure metering and HTTP proxy
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            builder.setMetered(false)
            if (MmkvManager.decodeSettingsBool(AppConfig.PREF_APPEND_HTTP_PROXY)) {
                builder.setHttpProxy(ProxyInfo.buildDirectProxy(LOOPBACK, SettingsManager.getHttpPort()))
            }
        }
    }

    /**
     * Configures per-app proxy rules for the VPN builder.
     *
     * - If per-app proxy is not enabled, disallow the VPN service's own package.
     * - If no apps are selected, disallow the VPN service's own package.
     * - If bypass mode is enabled, disallow all selected apps (including self).
     * - If proxy mode is enabled, only allow the selected apps (excluding self).
     *
     * @param builder The VPN Builder to configure.
     */
    private fun configurePerAppProxy(builder: Builder) {
        val selfPackageName = BuildConfig.APPLICATION_ID

        // Russia policy is a device-wide traffic policy. User-configured app
        // exclusions must not allow an app to bypass its blocking rules.
        if (RegionalPolicyManager.isRussiaModeEnabled()) {
            builder.addDisallowedApplication(selfPackageName)
            return
        }

        // If per-app proxy is not enabled, disallow the VPN service's own package and return
        if (MmkvManager.decodeSettingsBool(AppConfig.PREF_PER_APP_PROXY) == false) {
            builder.addDisallowedApplication(selfPackageName)
            return
        }

        // If no apps are selected, disallow the VPN service's own package and return
        val apps = MmkvManager.decodeSettingsStringSet(AppConfig.PREF_PER_APP_PROXY_SET)
        if (apps.isNullOrEmpty()) {
            builder.addDisallowedApplication(selfPackageName)
            return
        }

        val bypassApps = MmkvManager.decodeSettingsBool(AppConfig.PREF_BYPASS_APPS)
        // Handle the VPN service's own package according to the mode
        if (bypassApps) apps.add(selfPackageName) else apps.remove(selfPackageName)

        apps.forEach {
            try {
                if (bypassApps) {
                    // In bypass mode, disallow the selected apps
                    builder.addDisallowedApplication(it)
                } else {
                    // In proxy mode, only allow the selected apps
                    builder.addAllowedApplication(it)
                }
            } catch (e: PackageManager.NameNotFoundException) {
                Log.e(AppConfig.TAG, "StartCore-VPN: Failed to configure app", e)
            }
        }
    }

    /**
     * Runs the tun2socks process.
     * Starts the tun2socks process with the appropriate parameters.
     */
    private fun runTun2socks(): Boolean {
        if (SettingsManager.isUsingHevTun()) {
            tun2SocksService = TProxyService(
                context = applicationContext,
                vpnInterface = mInterface,
                isRunningProvider = { isRunning },
                restartCallback = { runTun2socks() }
            )
        } else {
            tun2SocksService = null
        }

        val tunStarted = tun2SocksService?.startTun2Socks() ?: true
        if (!tunStarted) {
            // #region agent log
            ManualModeDebugLogger.log(
                hypothesisId = "H1",
                location = "V2RayVpnService.kt:runTun2socks",
                message = "tun2socks_start_rejected",
                data = org.json.JSONObject()
                    .put("usingHevTun", SettingsManager.isUsingHevTun()),
            )
            // #endregion
            ManualModeDiagnostics.reportError(
                code = ManualDiagnosticCodes.VPN_SERVICE_START_FAILED,
                message = "TUN startup rejected due to native init failure",
                source = "V2RayVpnService",
                details = "usingHevTun=${SettingsManager.isUsingHevTun()}",
            )
            MessageUtil.sendMsg2UI(this, AppConfig.MSG_STATE_START_FAILURE, "")
            stopAllService()
            return false
        }
        ManualModeDiagnostics.recordSuccessStep("VPN tunnel service started")
        return true
    }

    /**
     * The default app/WorkManager processes cannot observe Xray's in-memory
     * running flag in :RunSoLibV2RayDaemon. Update a short-lived MMKV pulse
     * while the VPN core is alive so recovery never releases a LIVE lease.
     * Unlike the signed backend heartbeat, this pulse runs even when offline.
     */
    private fun startServiceLivenessHeartbeat() {
        serviceLivenessJob?.cancel()
        serviceLivenessJob = sessionScope.launch {
            while (isActive && isRunning && !stopInProgress && V2RayServiceManager.isRunning()) {
                SkryonVpnConnectionIntent.markVpnServiceAlive()
                delay(5_000L)
            }
        }
    }

    /**
     * Keep the Android VPN/TUN interface alive through Wi-Fi/mobile dropouts.
     *
     * A transport failure is not a revoked subscription. The backend's session
     * lease lasts 90 seconds, so a longer offline period needs a new signed,
     * device-bound lease once connectivity comes back.
     */
    private fun startSessionHeartbeat() {
        sessionHeartbeatJob?.cancel()
        lastSignedRenewalAt = 0L
        consecutiveSignedRenewals = 0
        val accessKey = MmkvManager.decodeSettingsString(SKRYON_ACTIVATION_CODE_PREF, "")
            ?.trim().orEmpty()
        val initialSessionId = MmkvManager.decodeSettingsString(SKRYON_VPN_SESSION_ID_PREF, "")
            ?.trim().orEmpty()
        if (accessKey.isBlank() || initialSessionId.isBlank()) return
        serviceLeaseId = initialSessionId

        sessionHeartbeatJob = sessionScope.launch {
            var nextDelayMs = 0L
            var wasOffline = false
            var lastHeartbeatAtMs = 0L
            while (isActive && isRunning && !stopInProgress) {
                withTimeoutOrNull(nextDelayMs) { underlayChanges.receive() }
                if (!isActive || !isRunning || stopInProgress) break

                // A missing physical network never means the user turned off
                // VPN. Leave Xray, the TUN interface and the notification alive.
                if (!hasUnderlyingInternetNetwork()) {
                    if (!wasOffline) {
                        Log.i(AppConfig.TAG, "StartCore-VPN: Underlying network lost; preserving VPN")
                    }
                    wasOffline = true
                    consecutiveSignedRenewals = 0
                    nextDelayMs = SESSION_HEARTBEAT_RETRY_INTERVAL_MS
                    continue
                }
                val resumedAfterOffline = wasOffline
                if (resumedAfterOffline) {
                    Log.i(AppConfig.TAG, "StartCore-VPN: Underlying network returned; checking lease immediately")
                    wasOffline = false
                }

                val sessionId = MmkvManager.decodeSettingsString(SKRYON_VPN_SESSION_ID_PREF, "")
                    ?.trim().orEmpty()
                if (sessionId.isBlank()) {
                    // A user-initiated disconnect can clear the session while a
                    // heartbeat is suspended. Do not acquire another lease.
                    break
                }
                // Several callback events can fire together during Wi-Fi
                // association. Keep backend requests bounded.
                val gapDelayMs = vpnHeartbeatGapDelayMs(
                    lastHeartbeatAtMs = lastHeartbeatAtMs,
                    nowElapsedMs = SystemClock.elapsedRealtime(),
                    minimumGapMs = MIN_HEARTBEAT_GAP_MS,
                    resumedAfterOffline = resumedAfterOffline,
                )
                if (gapDelayMs > 0L) delay(gapDelayMs)
                if (!isActive || !isRunning || stopInProgress) break
                lastHeartbeatAtMs = SystemClock.elapsedRealtime()
                val heartbeat = EmeryBackendClient.heartbeatVpnSession(accessKey, sessionId)
                if (!isActive || !isRunning || stopInProgress) break
                if (heartbeat.isSuccess) {
                    lastSignedRenewalAt = SystemClock.elapsedRealtime()
                    consecutiveSignedRenewals = (consecutiveSignedRenewals + 1).coerceAtMost(2)
                    nextDelayMs = vpnNextHeartbeatDelayMs(
                        requestDurationMs = SystemClock.elapsedRealtime() - lastHeartbeatAtMs,
                        successful = true,
                    )
                    continue
                }

                consecutiveSignedRenewals = 0
                val reason = heartbeat.exceptionOrNull()?.message.orEmpty()
                val action = vpnHeartbeatAction(reason)
                val decision = when (action) {
                    VpnHeartbeatAction.RETRY -> VpnHeartbeatAction.RETRY
                    VpnHeartbeatAction.REACQUIRE -> {
                        val recovery = reacquireExpiredSession(accessKey, sessionId)
                        if (recovery.isSuccess) {
                            lastSignedRenewalAt = SystemClock.elapsedRealtime()
                            consecutiveSignedRenewals = 1
                            Log.i(AppConfig.TAG, "StartCore-VPN: Authenticated VPN session restored")
                            nextDelayMs = vpnNextHeartbeatDelayMs(
                                requestDurationMs = SystemClock.elapsedRealtime() - lastHeartbeatAtMs,
                                successful = true,
                            )
                            continue
                        }
                        val recoveryReason = recovery.exceptionOrNull()?.message.orEmpty()
                        // Log only machine-readable codes, never import text or credentials.
                        val safeReason = recoveryReason.takeIf { it.matches(Regex("[a-z0-9_]{1,100}")) }
                            ?: "unclassified"
                        Log.w(AppConfig.TAG, "StartCore-VPN: authenticated session recovery failed: $safeReason")
                        vpnHeartbeatAction(recoveryReason)
                    }
                    VpnHeartbeatAction.STOP -> VpnHeartbeatAction.STOP
                }
                if (decision == VpnHeartbeatAction.RETRY) {
                    Log.w(AppConfig.TAG, "StartCore-VPN: Temporary heartbeat failure; retrying")
                    nextDelayMs = vpnNextHeartbeatDelayMs(
                        requestDurationMs = SystemClock.elapsedRealtime() - lastHeartbeatAtMs,
                        successful = false,
                    )
                    continue
                }

                // Only a confirmed session or access denial can stop the VPN.
                // Treat a profile revision/invalid result as unsafe to continue.
                Log.w(AppConfig.TAG, "StartCore-VPN: VPN session no longer authorized ($reason)")
                withContext(Dispatchers.Main) {
                    if (isRunning && !stopInProgress) {
                        MessageUtil.sendMsg2UI(this@V2RayVpnService, AppConfig.MSG_STATE_START_FAILURE, "")
                        stopAllService()
                    }
                }
                break
            }
        }
    }

    /** Run only for authenticated Skryon sessions, even when the TV UI is closed.
     * A temporary WAN outage or one unavailable site is not a restart trigger.
     */
    private fun startTrafficWatchdog() {
        trafficWatchdogJob?.cancel()
        if (serviceLeaseId.isBlank() || pendingDeviceGate == null) return
        val verifier = VpnTunnelTrafficVerifier(applicationContext)
        trafficWatchdogJob = sessionScope.launch {
            var failedRounds = 0
            var failureSince = 0L
            delay(10_000L)
            while (isActive && isRunning && !stopInProgress) {
                if (!hasUnderlyingInternetNetwork()) {
                    failedRounds = 0
                    failureSince = 0L
                    withTimeoutOrNull(5_000L) { trafficNetworkChanges.receive() }
                    continue
                }
                val (primary, independent) = verifier.backgroundRound()
                val primaryOk = primary.ok
                val independentOk = independent.ok
                if (!isActive || !isRunning || stopInProgress) break
                val now = SystemClock.elapsedRealtime()
                if (primaryOk || independentOk) {
                    if (failedRounds > 0) {
                        Log.i(AppConfig.TAG, "StartCore-VPN: Background traffic restored without restart")
                    }
                    failedRounds = 0
                    failureSince = 0L
                    Log.i(AppConfig.TAG, "StartCore-VPN: Background traffic check primary=$primaryOk independent=$independentOk")
                    withTimeoutOrNull(30_000L) { trafficNetworkChanges.receive() }
                    continue
                }
                if (failedRounds == 0) failureSince = now
                failedRounds++
                Log.w(AppConfig.TAG, "StartCore-VPN: Background traffic unavailable rounds=$failedRounds " +
                    "primary=${primary.reason.substringBefore(':')} " +
                    "independent=${independent.reason.substringBefore(':')} signedRenewals=$consecutiveSignedRenewals")
                // Wake the existing signed renewal loop; never run two
                // acquire/heartbeat requests concurrently from the watchdog.
                underlayChanges.trySend(Unit)
                val wallNow = System.currentTimeMillis()
                val lastRecovery = MmkvManager.decodeSettingsLong(TRAFFIC_RECOVERY_AT, 0L)
                if (shouldRecoverBackgroundTraffic(
                        failedRounds, now - failureSince,
                        hasValidatedPhysicalNetwork(),
                        consecutiveSignedRenewals, now - lastSignedRenewalAt,
                        SkryonVpnConnectionIntent.shouldRetry(true, false),
                        lastRecovery == 0L || wallNow - lastRecovery >= 300_000L,
                    )
                ) {
                    withContext(Dispatchers.Main) {
                        // Recheck manual OFF / permission / service state
                        // before handing recovery to the existing signed worker.
                        if (isRunning && !stopInProgress &&
                            SkryonVpnConnectionIntent.shouldRetry(true, false) &&
                            VpnService.prepare(this@V2RayVpnService) == null &&
                            hasValidatedPhysicalNetwork() &&
                            consecutiveSignedRenewals >= 2 &&
                            SystemClock.elapsedRealtime() - lastSignedRenewalAt in 0..20_000L &&
                            MmkvManager.encodeSettings(TRAFFIC_RECOVERY_AT, wallNow)
                        ) {
                            Log.w(AppConfig.TAG, "StartCore-VPN: Sustained data-plane failure; authenticated recovery requested")
                            MessageUtil.sendMsg2UI(this@V2RayVpnService, AppConfig.MSG_STATE_START_FAILURE, "")
                            stopAllService()
                        }
                    }
                    if (!isActive || !isRunning) break
                }
                delay(10_000L)
            }
        }
    }

    private fun hasValidatedPhysicalNetwork(): Boolean = runCatching {
        connectivity.allNetworks.any { network ->
            connectivity.getNetworkCapabilities(network)?.let { caps ->
                caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED) &&
                    !caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
        }
    }.getOrDefault(false)

    private fun hasUnderlyingInternetNetwork(): Boolean = runCatching {
        connectivity.allNetworks.any { network ->
            connectivity.getNetworkCapabilities(network)?.let { capabilities ->
                capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                    !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
            } == true
        }
    }.getOrElse {
        // A missing Android network snapshot must not revoke a valid lease:
        // allow the signed heartbeat to decide whether transport works.
        true
    }

    private suspend fun reacquireExpiredSession(
        accessKey: String,
        expiredSessionId: String,
    ): Result<Unit> {
        val serverId = MmkvManager.decodeSettingsLong(SKRYON_SERVER_ID_PREF, -1L)
        val expectedFingerprint =
            MmkvManager.decodeSettingsString(SKRYON_VPN_IMPORT_FINGERPRINT_PREF, "")
                ?.trim().orEmpty()
        if (serverId <= 0L || expectedFingerprint.isBlank()) {
            return Result.failure(IllegalStateException("reacquire_profile_missing"))
        }
        val trafficPolicy = RegionalPolicyManager.connectionPolicy()
        if (MmkvManager.decodeSettingsString(EmeryVpnSync.SESSION_POLICY_PREF, "") != trafficPolicy) {
            return Result.failure(IllegalStateException("reacquire_profile_changed"))
        }
        val payload = EmeryBackendClient.connectServer(accessKey, serverId, trafficPolicy)
            .getOrElse { return Result.failure(it) }

        var accepted = false
        try {
            val actualFingerprint = runCatching {
                vpnImportFingerprint(payload.importText)
            }.getOrElse { return Result.failure(IllegalStateException("reacquire_profile_invalid")) }

            if (payload.serverId != serverId || actualFingerprint != expectedFingerprint) {
                // Assignment/config changed during the outage. Do NOT keep an
                // outdated tunnel with a new lease. A full config reimport and
                // restart is required before this state can be considered safe.
                return Result.failure(IllegalStateException("reacquire_profile_changed"))
            }
            if (!isRunning || stopInProgress || !SkryonVpnConnectionIntent.isArmed() ||
                RegionalPolicyManager.connectionPolicy() != trafficPolicy ||
                MmkvManager.decodeSettingsString(SKRYON_VPN_SESSION_ID_PREF, "") != expiredSessionId
            ) {
                return Result.failure(IllegalStateException("reacquire_cancelled"))
            }
            if (!MmkvManager.encodeSettings(SKRYON_VPN_SESSION_ID_PREF, payload.sessionId)) {
                return Result.failure(IllegalStateException("reacquire_store_failed"))
            }
            serviceLeaseId = payload.sessionId
            accepted = true
            return Result.success(Unit)
        } finally {
            if (!accepted) {
                // Never leak an acquired server session on a failed restore.
                withContext(NonCancellable) {
                    EmeryBackendClient.releaseVpnSession(accessKey, payload.sessionId)
                }
            }
        }
    }

    private companion object {
        const val SESSION_HEARTBEAT_RETRY_INTERVAL_MS = 5_000L
        const val MIN_HEARTBEAT_GAP_MS = 2_000L
        const val TRAFFIC_RECOVERY_AT = "SKRYON_LAST_BACKGROUND_TRAFFIC_RECOVERY"
    }

    @Synchronized
    private fun stopAllService(stopServiceInstance: Boolean = true) {
        if (stopInProgress || (!isRunning && vpnInterfaceClosed)) {
            return
        }
        stopInProgress = true
        try {
//        val configName = defaultDPreference.getPrefString(PREF_CURR_CONFIG_GUID, "")
//        val emptyInfo = VpnNetworkInfo()
//        val info = loadVpnNetworkInfo(configName, emptyInfo)!! + (lastNetworkInfo ?: emptyInfo)
//        saveVpnNetworkInfo(configName, info)
            isRunning = false
            sessionHeartbeatJob?.cancel()
            sessionHeartbeatJob = null
            serviceLivenessJob?.cancel()
            serviceLivenessJob = null
            trafficWatchdogJob?.cancel()
            trafficWatchdogJob = null
            SkryonVpnConnectionIntent.clearVpnServiceHeartbeat()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                try {
                    connectivity.unregisterNetworkCallback(defaultNetworkCallback)
                } catch (e: Exception) {
                    Log.w(AppConfig.TAG, "StartCore-VPN: Failed to unregister callback", e)
                }
            }

            runCatching { tun2SocksService?.stopTun2Socks() }
                .onFailure { Log.e(AppConfig.TAG, "StartCore-VPN: Failed to stop tun2socks", it) }
            tun2SocksService = null

            runCatching { deviceGateProxy?.stop() }
                .onFailure { Log.e(AppConfig.TAG, "StartCore-VPN: Failed to stop device gate", it) }
            deviceGateProxy = null
            pendingDeviceGate = null

            // Request service destruction before closing the descriptor, as in
            // the native core's existing shutdown order. Publish STOP only
            // after the VPN interface has been closed.
            if (stopServiceInstance) stopSelf()
            if (::mInterface.isInitialized && !vpnInterfaceClosed) {
                try {
                    mInterface.close()
                    vpnInterfaceClosed = true
                } catch (e: IllegalStateException) {
                    vpnInterfaceClosed = true
                    Log.w(AppConfig.TAG, "StartCore-VPN: Interface already closed", e)
                } catch (e: Exception) {
                    Log.e(AppConfig.TAG, "StartCore-VPN: Failed to close interface", e)
                }
            }
            V2RayServiceManager.stopCoreLoop(notifyStopped = !::mInterface.isInitialized || vpnInterfaceClosed)
        } finally {
            stopInProgress = false
        }
    }
}
