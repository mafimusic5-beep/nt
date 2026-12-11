package com.v2ray.ang.ui.premium.vpn

import android.content.Context
import android.content.Intent
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material3.Icon
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import com.v2ray.ang.ui.premium.vpn.TvCrispText as Text
import androidx.compose.material3.TextButton
import androidx.core.content.FileProvider
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.dto.CheckUpdateResult
import com.v2ray.ang.R
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.RegionalPolicyManager
import com.v2ray.ang.handler.RegionalPolicyMode
import com.v2ray.ang.handler.SkryonRegionPreference
import com.v2ray.ang.handler.SkryonVpnConnectionIntent
import com.v2ray.ang.handler.SkryonVpnAutoConnectScheduler
import com.v2ray.ang.handler.UpdateCheckerManager
import com.v2ray.ang.handler.shouldAutoReconnectVpn
import com.v2ray.ang.ui.premium.SKRYON_ACTIVATION_CODE_LENGTH
import com.v2ray.ang.ui.premium.sanitizeSkryonActivationCode
import com.v2ray.ang.util.Utils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
fun VpnMainRoute(
    viewModel: VpnMainViewModel,
    requestVpnPermission: ((onGranted: () -> Unit) -> Unit),
    startVpnService: (String) -> Boolean,
    stopVpnService: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    val lifecycleOwner = LocalView.current.findViewTreeLifecycleOwner()

    // The screen reflects server-side changes without having to reopen it.
    // Only poll while the UI is STARTED, never every 15s in the background.
    LaunchedEffect(viewModel, lifecycleOwner) {
        lifecycleOwner?.lifecycle?.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (isActive) {
                viewModel.refreshLocations()
                delay(15_000L)
            }
        }
    }
    val connectionQualityChecker = remember(context) {
        PreVpnConnectionQualityChecker(context)
    }
    VpnMainScreen(
        uiState = uiState,
        locations = uiState.locations,
        onLocationSelected = viewModel::onLocationSelected,
        onConnectClick = {
            requestVpnPermission {
                viewModel.onConnectClick(startVpnService)
            }
        },
        onDisconnectClick = { viewModel.onDisconnectClick(stopVpnService) },
        onAutoReconnectClick = viewModel::onAutoReconnectClick,
        onRegionRefresh = viewModel::refreshLocations,
        onNetworkLost = viewModel::markRegionsUnverifiedAfterNetworkLoss,
        onActivationCodeSubmit = viewModel::activateReplacementCode,
        checkPreVpnConnection = connectionQualityChecker::assess,
        modifier = modifier,
    )
}

@Composable
fun VpnMainScreen(
    uiState: VpnMainUiState,
    locations: List<VpnLocationOption>,
    onLocationSelected: (String) -> Unit,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    onActivationCodeSubmit: suspend (String) -> Result<Unit>,
    onAutoReconnectClick: () -> Unit = onConnectClick,
    onRegionRefresh: () -> Unit = {},
    onNetworkLost: () -> Unit = {},
    checkPreVpnConnection: suspend () -> PreVpnConnectionAssessment = {
        PreVpnConnectionAssessment(PreVpnConnectionQuality.Good)
    },
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isTelevision = remember(context) { isSkryonTelevision(context) }
    val homeConnectFocus = remember { FocusRequester() }
    val advancedFirstFocus = remember { FocusRequester() }
    val policyScope = rememberCoroutineScope()
    var selectedTab by remember { mutableStateOf(MainTab.Home) }
    var autoConnectEnabled by remember { mutableStateOf(MmkvManager.decodeStartOnBoot()) }
    var regionalPolicyMode by remember { mutableStateOf(RegionalPolicyManager.readMode()) }
    var regionalPolicyUpdating by remember { mutableStateOf(false) }
    var regionalPolicyError by remember { mutableStateOf("") }
    var reconnectAfterPolicyChange by remember { mutableStateOf(false) }
    var connectionQuality by remember { mutableStateOf<PreVpnConnectionQuality?>(null) }
    var automaticRetryAttemptedThisOnlinePeriod by remember { mutableStateOf(false) }
    val connectivity = remember(context) {
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }
    var physicalLinkAvailable by remember(connectivity) {
        mutableStateOf(connectivity?.let(::hasPhysicalInternetLink) ?: true)
    }

    // A TV remote has DPAD/Enter, not a touchscreen. Entering a tab places
    // keyboard focus on its first relevant action. Focus highlights and
    // automatic BringIntoView prevent invisible targets on a long settings page.
    LaunchedEffect(selectedTab, uiState.connectButtonEnabled, isTelevision) {
        if (isTelevision) {
            if (selectedTab == MainTab.Home && uiState.connectButtonEnabled) {
                homeConnectFocus.requestFocus()
            } else if (selectedTab == MainTab.Advanced && !regionalPolicyUpdating) {
                advancedFirstFocus.requestFocus()
            }
        }
    }

    // Observe the actual Wi-Fi/cellular underlay, NOT the VPN interface.
    // This only changes the displayed status; the VPN lifecycle stays with
    // VpnService and the backend's authenticated session lease.
    DisposableEffect(connectivity) {
        if (connectivity == null) {
            onDispose { }
        } else {
            val mainHandler = Handler(Looper.getMainLooper())
            val callback = object : ConnectivityManager.NetworkCallback() {
                private fun refresh() {
                    mainHandler.post { physicalLinkAvailable = hasPhysicalInternetLink(connectivity) }
                }
                override fun onAvailable(network: Network) = refresh()
                override fun onLost(network: Network) = refresh()
                override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = refresh()
            }
            val request = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .addCapability(NetworkCapabilities.NET_CAPABILITY_NOT_VPN)
                .build()
            val registered = runCatching { connectivity.registerNetworkCallback(request, callback) }.isSuccess
            onDispose {
                if (registered) runCatching { connectivity.unregisterNetworkCallback(callback) }
                mainHandler.removeCallbacksAndMessages(null)
            }
        }
    }

    // Physical connectivity transitions should update the directory promptly
    // instead of waiting for the next 15s poll.
    LaunchedEffect(physicalLinkAvailable) {
        if (physicalLinkAvailable) onRegionRefresh() else onNetworkLost()
    }

    // When the physical network comes back, retry the last selected pool once
    // during this online period. Never restart when the user manually pressed
    // OFF, and never compete with an already running connection.
    LaunchedEffect(
        physicalLinkAvailable,
        autoConnectEnabled,
        uiState.connectionState,
        uiState.connectButtonEnabled,
    ) {
        if (!physicalLinkAvailable) {
            automaticRetryAttemptedThisOnlinePeriod = false
        } else if (
            !automaticRetryAttemptedThisOnlinePeriod &&
            uiState.connectButtonEnabled &&
            shouldAutoReconnectVpn(
                enabled = autoConnectEnabled,
                userRequestedConnection = SkryonVpnConnectionIntent.isArmed(),
                networkAvailable = physicalLinkAvailable,
                vpnAlreadyRunning = uiState.connectionState != VpnConnectionState.Disconnected ||
                    SkryonVpnConnectionIntent.isVpnServiceAlive(),
            )
        ) {
            automaticRetryAttemptedThisOnlinePeriod = true
            onAutoReconnectClick()
        }
    }

    // Keep network quality visible for every outcome, not just failures.
    // This check runs only after a VERIFIED VPN connection and cannot delay
    // or deny the first connection attempt.
    LaunchedEffect(uiState.connectionState, physicalLinkAvailable) {
        connectionQuality = null
        if (uiState.connectionState == VpnConnectionState.Connected && physicalLinkAvailable) {
            connectionQuality = checkPreVpnConnection().quality
        }
    }

    LaunchedEffect(
        reconnectAfterPolicyChange,
        uiState.connectionState,
        uiState.connectButtonEnabled,
    ) {
        if (reconnectAfterPolicyChange && uiState.connectionState == VpnConnectionState.Disconnected) {
            reconnectAfterPolicyChange = false
            if (uiState.connectButtonEnabled) {
                onConnectClick()
            }
        }
    }

    BoxWithConstraints(
        modifier = modifier
            .fillMaxSize()
            .background(AppUiColors.Background)
            .navigationBarsPadding()
            .imePadding(),
    ) {
        val compact = maxHeight < 830.dp
        val tight = maxHeight < 730.dp
        val tvLandscape = maxWidth > maxHeight * 1.4f
        val horizontalPadding = if (tvLandscape) 26.dp else if (tight) 18.dp else 24.dp
        val showParisBackground = selectedTab == MainTab.Home && uiState.selectedLocation.cityLabel() == "Париж"

        if (showParisBackground) {
            Image(
                painter = painterResource(id = R.drawable.skryon_bg_paris),
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                contentScale = ContentScale.Crop,
                alignment = Alignment.TopCenter,
            )
        } else {
            BackgroundShape(
                modifier = Modifier
                    .align(Alignment.TopCenter)
                    .padding(top = if (tight) 170.dp else 205.dp)
                    .fillMaxWidth()
                    .height(if (tight) 360.dp else 430.dp),
            )
        }

        Column(
            modifier = Modifier
                .align(Alignment.TopCenter)
                // Do not stretch phone controls across an entire television.
                // Keep text/buttons within a readable centered content area.
                .widthIn(max = if (tvLandscape) 820.dp else maxWidth)
                .fillMaxWidth()
                .fillMaxHeight()
                .padding(start = horizontalPadding, top = 0.dp, end = horizontalPadding, bottom = if (tight) 8.dp else 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            HeaderBar(
                selectedLocation = uiState.selectedLocation,
                randomRegion = uiState.randomRegion,
                connectionState = uiState.connectionState,
                compact = compact,
            )

            if (selectedTab == MainTab.Home) {
                Spacer(Modifier.height(if (tight) 18.dp else if (compact) 30.dp else 42.dp))
                Spacer(Modifier.weight(0.25f))
                StatusBeacon(connectionState = uiState.connectionState, compact = compact, tight = tight)
                Spacer(Modifier.height(if (tight) 10.dp else 16.dp))
                Text(
                    text = if (uiState.connectionState == VpnConnectionState.Connected && !physicalLinkAvailable) {
                        "Ожидаем интернет"
                    } else {
                        screenTitle(uiState.connectionState)
                    },
                    style = if (tight) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = AppUiColors.TextPrimary,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                )
                if (uiState.connectionState != VpnConnectionState.Disconnected) {
                    Spacer(Modifier.height(if (tight) 5.dp else 8.dp))
                    Text(
                        text = if (uiState.connectionState == VpnConnectionState.Connected && !physicalLinkAvailable) {
                            "VPN остаётся включённым"
                        } else {
                            screenSubtitle(uiState.connectionState)
                        },
                        style = if (tight) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleMedium,
                        color = AppUiColors.TextSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 1,
                    )
                }
                if (uiState.connectionState == VpnConnectionState.Connected) {
                    Spacer(Modifier.height(if (tight) 5.dp else 8.dp))
                    Text(
                        text = if (!physicalLinkAvailable) {
                            "Нет сети. VPN восстановит связь автоматически"
                        } else {
                            connectionQualityLabel(connectionQuality)
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = when {
                            !physicalLinkAvailable -> Color(0xFFC25B18)
                            connectionQuality == PreVpnConnectionQuality.Good -> AppUiColors.PositiveStrong
                            connectionQuality == PreVpnConnectionQuality.Critical ||
                                connectionQuality == PreVpnConnectionQuality.Offline -> Color(0xFFC25B18)
                            else -> AppUiColors.TextSecondary
                        },
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                    )
                }
                if (uiState.locationsError.isNotBlank()) {
                    Spacer(Modifier.height(if (tight) 8.dp else 12.dp))
                    Text(
                        text = uiState.locationsError,
                        style = MaterialTheme.typography.bodySmall,
                        color = AppUiColors.TextSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                Spacer(Modifier.weight(0.75f))
                RegionSelectorCard(
                    selectedLocation = uiState.selectedLocation,
                    randomRegion = uiState.randomRegion,
                    locations = locations,
                    compact = compact,
                    tight = tight,
                    onLocationSelected = onLocationSelected,
                )
                Spacer(Modifier.height(if (tight) 12.dp else 16.dp))
                PrimaryConnectButton(
                    state = uiState.connectionState,
                    enabled = uiState.connectButtonEnabled,
                    checkingConnection = false,
                    compact = compact,
                    tight = tight,
                    modifier = Modifier.focusRequester(homeConnectFocus),
                    onClick = {
                        if (uiState.connectionState == VpnConnectionState.Connected) {
                            onDisconnectClick()
                        } else {
                            onConnectClick()
                        }
                    },
                )
                if (uiState.connectionState == VpnConnectionState.Disconnected && !uiState.connectButtonEnabled) {
                    Spacer(Modifier.height(if (tight) 6.dp else 10.dp))
                    Text(
                        text = when {
                            uiState.activationKey.isBlank() -> "Ключ доступа не найден"
                            uiState.locationsLoading -> "Регион загружается"
                            uiState.locationsError.isNotBlank() -> uiState.locationsError
                            uiState.regionsLastUpdatedAtMillis == 0L -> "Проверяем доступность серверов"
                            !uiState.randomRegion &&
                                uiState.selectedLocation.availability == VpnRegionAvailability.UNAVAILABLE ->
                                "В выбранном регионе нет доступных серверов"
                            else -> "Регион недоступен"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = AppUiColors.TextSecondary,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            } else {
                Spacer(Modifier.height(if (tight) 16.dp else 22.dp))
                AdvancedPage(
                    selectedPolicyMode = regionalPolicyMode,
                    firstFocusRequester = advancedFirstFocus,
                    policyUpdateInProgress = regionalPolicyUpdating,
                    policyUpdateError = regionalPolicyError,
                    onRegionalPolicyConfirmed = { mode ->
                        regionalPolicyError = ""
                        regionalPolicyUpdating = true
                        policyScope.launch {
                            val result = RegionalPolicyManager.apply(context, mode)
                            regionalPolicyUpdating = false
                            result.fold(
                                onSuccess = {
                                    regionalPolicyMode = mode
                                    reconnectAfterPolicyChange = true
                                    if (uiState.connectionState != VpnConnectionState.Disconnected) {
                                        onDisconnectClick()
                                    }
                                },
                                onFailure = {
                                    regionalPolicyError =
                                        "Не удалось сохранить выбранную политику. Повторите."
                                },
                            )
                        }
                    },
                    autoConnectEnabled = autoConnectEnabled,
                    onAutoConnectChange = { enabled ->
                        autoConnectEnabled = enabled
                        MmkvManager.encodeStartOnBoot(enabled)
                        if (enabled) {
                            // The user explicitly enabled auto-start: persist
                            // permission to restore VPN after the next boot.
                            SkryonVpnConnectionIntent.armForAutoStart()
                            SkryonVpnAutoConnectScheduler.ensureScheduled(context)
                            // If the user already requested an active VPN, restore
                            // it promptly when this toggle is re-enabled.
                            SkryonVpnAutoConnectScheduler.requestOnce(context)
                        } else {
                            SkryonVpnAutoConnectScheduler.cancel(context)
                        }
                    },
                    connectionState = uiState.connectionState,
                    onActivationCodeSubmit = onActivationCodeSubmit,
                    compact = compact,
                    tight = tight,
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f),
                )
            }

            Spacer(Modifier.height(if (tight) 14.dp else 20.dp))
            BottomNavigationBar(
                selectedTab = selectedTab,
                compact = compact,
                onHomeClick = { selectedTab = MainTab.Home },
                onAdvancedClick = { selectedTab = MainTab.Advanced },
            )
            if (selectedTab == MainTab.Home) {
                Spacer(Modifier.height(if (tight) 4.dp else 6.dp))
                PrivacyNoticeRow(
                    compact = compact,
                    onClick = { Utils.openUri(context, "https://skryon.ru/privacy.html") },
                )
            }
        }
    }

}

private fun hasPhysicalInternetLink(manager: ConnectivityManager): Boolean = runCatching {
    manager.allNetworks.any { network ->
        manager.getNetworkCapabilities(network)?.let { capabilities ->
            capabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) &&
                !capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)
        } == true
    }
}.getOrDefault(true)

private fun screenTitle(state: VpnConnectionState): String = when (state) {
    VpnConnectionState.Disconnected -> "Защита выключена"
    VpnConnectionState.Connecting -> "Включаем защиту"
    VpnConnectionState.Connected -> "Всё в порядке"
}

private fun screenSubtitle(state: VpnConnectionState): String = when (state) {
    VpnConnectionState.Disconnected -> "Ваше соединение не защищено"
    VpnConnectionState.Connecting -> "Создаём защищённое подключение"
    VpnConnectionState.Connected -> "Ваше соединение безопасно"
}

@Composable
private fun HeaderBar(
    selectedLocation: VpnLocationOption,
    randomRegion: Boolean,
    connectionState: VpnConnectionState,
    compact: Boolean,
) {
    val locationLabel = if (randomRegion && connectionState != VpnConnectionState.Connected) {
        "Случайный регион"
    } else {
        selectedLocation.cityLabel().let { city ->
            if (city == "Франкфурт") "Франкфурт-на-Майне" else city
        }
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = if (compact) 48.dp else 54.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "Skryon",
                style = if (compact) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
                fontWeight = FontWeight.SemiBold,
                color = AppUiColors.TextPrimary,
                maxLines = 1,
            )
            Spacer(Modifier.width(7.dp))
            Text(
                text = "VPN",
                style = MaterialTheme.typography.titleSmall,
                color = AppUiColors.TextSecondary,
                maxLines = 1,
            )
        }

        Spacer(Modifier.width(if (compact) 12.dp else 16.dp))

        Row(
            modifier = Modifier.weight(1f),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.End,
        ) {
            Icon(
                imageVector = Icons.Filled.LocationOn,
                contentDescription = null,
                tint = AppUiColors.TextPrimary,
                modifier = Modifier.size(if (compact) 18.dp else 20.dp),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = locationLabel,
                modifier = Modifier.weight(1f, fill = false),
                style = if (compact) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
                color = AppUiColors.TextPrimary,
                fontWeight = FontWeight.Medium,
                textAlign = TextAlign.End,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun StatusBeacon(connectionState: VpnConnectionState, compact: Boolean = false, tight: Boolean = false) {
    val coreColor by animateColorAsState(
        targetValue = if (connectionState == VpnConnectionState.Connected) AppUiColors.PositiveStrong else AppUiColors.Positive,
        label = "beacon-core",
    )
    val motion = rememberInfiniteTransition(label = "beacon-motion")
    val rippleDuration = when (connectionState) {
        VpnConnectionState.Disconnected -> 3200
        VpnConnectionState.Connecting -> 1150
        VpnConnectionState.Connected -> 2300
    }
    val ripplePhase by motion.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = rippleDuration, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "beacon-ripple",
    )
    val pulse by motion.animateFloat(
        initialValue = 0.96f,
        targetValue = 1.04f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (connectionState) {
                    VpnConnectionState.Disconnected -> 1800
                    VpnConnectionState.Connecting -> 700
                    VpnConnectionState.Connected -> 1250
                },
                easing = FastOutSlowInEasing,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "beacon-pulse",
    )
    val glow by motion.animateFloat(
        initialValue = 0.7f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = when (connectionState) {
                    VpnConnectionState.Disconnected -> 2100
                    VpnConnectionState.Connecting -> 780
                    VpnConnectionState.Connected -> 1450
                },
                easing = FastOutSlowInEasing,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "beacon-glow",
    )

    val beaconSize = when { tight -> 72.dp; compact -> 88.dp; else -> 104.dp }
    val coreSize = when { tight -> 25.dp; compact -> 30.dp; else -> 34.dp }

    Canvas(Modifier.size(beaconSize)) {
        val center = Offset(size.width / 2f, size.height / 2f)
        val outerRadius = size.minDimension / 2f
        val coreRadius = coreSize.toPx() / 2f
        val intensity = when (connectionState) {
            VpnConnectionState.Disconnected -> 0.62f
            VpnConnectionState.Connecting -> 1f
            VpnConnectionState.Connected -> 0.86f
        }

        drawCircle(
            color = coreColor.copy(alpha = 0.035f * glow * intensity),
            radius = outerRadius * 0.96f,
            center = center,
        )
        drawCircle(
            color = coreColor.copy(alpha = 0.07f * glow * intensity),
            radius = outerRadius * 0.70f * pulse,
            center = center,
        )
        drawCircle(
            color = coreColor.copy(alpha = 0.11f * glow * intensity),
            radius = outerRadius * 0.48f * pulse,
            center = center,
        )

        val rippleCount = if (connectionState == VpnConnectionState.Connecting) 4 else 3
        repeat(rippleCount) { index ->
            val phase = (ripplePhase + index.toFloat() / rippleCount) % 1f
            val radius = coreRadius * 1.25f + (outerRadius * 0.92f - coreRadius * 1.25f) * phase
            val alpha = (1f - phase) * (1f - phase) * 0.17f * intensity
            drawCircle(
                color = coreColor.copy(alpha = alpha),
                radius = radius,
                center = center,
                style = Stroke(width = (1.15f + (1f - phase) * 0.85f).dp.toPx()),
            )
        }

        val animatedCoreRadius = coreRadius * pulse
        drawCircle(
            color = coreColor.copy(alpha = (0.14f + 0.05f * glow) * intensity),
            radius = animatedCoreRadius * 1.30f,
            center = center,
        )
        drawCircle(
            color = coreColor,
            radius = animatedCoreRadius,
            center = center,
        )
        drawCircle(
            color = Color.White.copy(alpha = 0.88f),
            radius = animatedCoreRadius * 0.12f,
            center = center,
        )
    }
}

@Composable
private fun RegionSelectorCard(
    selectedLocation: VpnLocationOption,
    randomRegion: Boolean,
    locations: List<VpnLocationOption>,
    compact: Boolean,
    tight: Boolean,
    onLocationSelected: (String) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    val selectedCode = if (randomRegion) "VPN" else selectedLocation.countryCodeLabel()
    val selectedTitle = if (randomRegion) "Случайный регион" else selectedLocation.cityLabel()
    val cardShape = RoundedCornerShape(if (compact) 18.dp else 20.dp)

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val menuWidth = maxWidth

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(if (tight) 72.dp else 78.dp)
                .clip(cardShape)
                .background(Color.White.copy(alpha = 0.96f))
                .border(1.dp, AppUiColors.Border.copy(alpha = 0.45f), cardShape)
                .tvRemoteHighlight(cardShape)
                .clickable(enabled = locations.isNotEmpty()) {
                    expanded = true
                }
                .padding(horizontal = if (compact) 16.dp else 18.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "Сервер",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppUiColors.TextSecondary,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                )
                Spacer(Modifier.height(7.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    FlagMark(code = selectedCode, modifier = Modifier.width(28.dp).height(20.dp))
                    Spacer(Modifier.width(10.dp))
                    Text(
                        text = selectedTitle,
                        style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                        color = AppUiColors.TextPrimary,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }

        DropdownMenu(
            expanded = expanded && locations.isNotEmpty(),
            onDismissRequest = { expanded = false },
            modifier = Modifier
                .width(menuWidth)
                .background(Color.White),
        ) {
            DropdownMenuItem(
                text = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        FlagMark(code = "VPN", modifier = Modifier.width(28.dp).height(20.dp))
                        Spacer(Modifier.width(12.dp))
                        Text(
                            text = "Случайный регион",
                            style = MaterialTheme.typography.titleMedium,
                            color = AppUiColors.TextPrimary,
                            fontWeight = if (randomRegion) FontWeight.SemiBold else FontWeight.Normal,
                        )
                    }
                },
                onClick = {
                    expanded = false
                    onLocationSelected(SkryonRegionPreference.RANDOM_REGION_ID)
                },
                modifier = Modifier.background(if (randomRegion) AppUiColors.RegionSelected else Color.White),
            )
            locations.filter { it.id.toLongOrNull() != null }.forEach { location ->
                val code = location.countryCodeLabel()
                val selected = !randomRegion &&
                    (location.id == selectedLocation.id || location.title == selectedLocation.title)
                DropdownMenuItem(
                    text = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            FlagMark(code = code, modifier = Modifier.width(28.dp).height(20.dp))
                            Spacer(Modifier.width(12.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = location.cityLabel(),
                                    style = MaterialTheme.typography.titleMedium,
                                    color = AppUiColors.TextPrimary,
                                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                Text(
                                    text = when (location.availability) {
                                        VpnRegionAvailability.AVAILABLE -> "Доступен по данным сервера"
                                        VpnRegionAvailability.UNAVAILABLE -> "Недоступен"
                                        VpnRegionAvailability.CHECKING -> "Проверяем доступность"
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = if (location.availability == VpnRegionAvailability.AVAILABLE)
                                        AppUiColors.PositiveStrong else AppUiColors.TextSecondary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    },
                    onClick = {
                        expanded = false
                        onLocationSelected(location.id)
                    },
                    modifier = Modifier.background(
                        if (selected) AppUiColors.RegionSelected else Color.White,
                    ),
                )
            }
        }
    }
}

@Composable
private fun RegionChip(
    location: VpnLocationOption,
    selected: Boolean,
    compact: Boolean,
    onClick: () -> Unit,
) {
    val code = location.countryCodeLabel()
    val shape = RoundedCornerShape(if (compact) 16.dp else 18.dp)
    val background = if (selected) AppUiColors.RegionSelected else Color.White
    val borderColor = if (selected) AppUiColors.Positive.copy(alpha = 0.22f) else AppUiColors.Border

    Row(
        modifier = Modifier
            .width(if (compact) 122.dp else 142.dp)
            .height(if (compact) 56.dp else 64.dp)
            .clip(shape)
            .background(background)
            .border(1.dp, borderColor, shape)
            .tvRemoteHighlight(shape)
            .clickable { onClick() }
            .padding(horizontal = if (compact) 10.dp else 12.dp, vertical = if (compact) 8.dp else 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FlagMark(code = code, modifier = Modifier.width(22.dp).height(16.dp))
        Spacer(Modifier.width(9.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = location.cityLabel(),
                style = MaterialTheme.typography.bodyMedium,
                color = AppUiColors.TextPrimary,
                fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun FlagMark(code: String, modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Text(
            text = if (code == "VPN") "🌐" else countryFlagEmoji(code),
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 1,
        )
    }
}

private fun countryFlagEmoji(code: String): String {
    val normalized = code.trim().uppercase().let { if (it == "UK") "GB" else it }
    if (normalized.length != 2 || normalized.any { it !in 'A'..'Z' }) return "🌐"
    val base = 0x1F1E6
    return normalized.map { letter ->
        String(Character.toChars(base + (letter.code - 'A'.code)))
    }.joinToString("")
}


@Composable
private fun AutoConnectCard(
    enabled: Boolean,
    compact: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (compact) 18.dp else 22.dp))
            .background(Color.White.copy(alpha = 0.94f))
            .border(1.dp, AppUiColors.Border, RoundedCornerShape(if (compact) 18.dp else 22.dp))
            .tvRemoteHighlight(RoundedCornerShape(if (compact) 18.dp else 22.dp))
            .clickable { onCheckedChange(!enabled) }
            .padding(horizontal = if (compact) 14.dp else 18.dp, vertical = if (compact) 10.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "Автоподключение",
                style = if (compact) MaterialTheme.typography.bodyLarge else MaterialTheme.typography.titleMedium,
                color = AppUiColors.TextPrimary,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = when {
                    !enabled -> "Автовосстановление отключено"
                    !SkryonVpnConnectionIntent.isArmed() -> "VPN выключен вручную. Включите кнопкой"
                    else -> "После сети, перезагрузки и сна ТВ"
                },
                style = MaterialTheme.typography.bodySmall,
                color = AppUiColors.TextSecondary,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
        }
        Spacer(Modifier.width(12.dp))
        // Parent row is the sole remote-focus target: centre/Enter toggles it.
        Switch(
            checked = enabled,
            onCheckedChange = null,
        )
    }
}

@Composable
private fun BottomNavigationBar(selectedTab: MainTab, compact: Boolean, onHomeClick: () -> Unit, onAdvancedClick: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (compact) 62.dp else 70.dp)
            .clip(RoundedCornerShape(if (compact) 22.dp else 26.dp))
            .background(Color.White.copy(alpha = 0.94f))
            .border(1.dp, AppUiColors.Border, RoundedCornerShape(if (compact) 22.dp else 26.dp))
            .padding(horizontal = if (compact) 8.dp else 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        BottomNavItem(
            label = "Главная",
            iconType = MiniIconType.Home,
            selected = selectedTab == MainTab.Home,
            compact = compact,
            modifier = Modifier.weight(1f),
            onClick = onHomeClick,
        )
        Spacer(Modifier.width(if (compact) 8.dp else 12.dp))
        BottomNavItem(
            label = "Расширенные",
            iconType = MiniIconType.Settings,
            selected = selectedTab == MainTab.Advanced,
            compact = compact,
            modifier = Modifier.weight(1f),
            onClick = onAdvancedClick,
        )
    }
}

@Composable
private fun PrivacyNoticeRow(
    compact: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(if (compact) 30.dp else 34.dp)
            .clip(RoundedCornerShape(12.dp))
            .tvRemoteHighlight(RoundedCornerShape(12.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = "ⓘ",
            style = MaterialTheme.typography.labelMedium,
            color = AppUiColors.TextSecondary,
            maxLines = 1,
        )
        Spacer(Modifier.width(6.dp))
        Text(
            text = "Подключаясь, вы соглашаетесь с политикой конфиденциальности.",
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.labelSmall,
            color = AppUiColors.TextSecondary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Spacer(Modifier.width(4.dp))
        Text(
            text = "›",
            style = MaterialTheme.typography.titleMedium,
            color = AppUiColors.TextSecondary,
            maxLines = 1,
        )
    }
}

@Composable
private fun BottomNavItem(
    label: String,
    iconType: MiniIconType,
    selected: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val tint = if (selected) AppUiColors.TextPrimary else AppUiColors.TextSecondary
    val background = if (selected) AppUiColors.SelectedSurface else Color.Transparent
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(background)
            .tvRemoteHighlight(RoundedCornerShape(18.dp))
            .clickable { onClick() }
            .padding(horizontal = if (compact) 8.dp else 12.dp, vertical = if (compact) 10.dp else 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.Center,
    ) {
        MiniIcon(type = iconType, tint = tint, size = if (compact) 18.dp else 21.dp)
        Spacer(Modifier.width(if (compact) 7.dp else 9.dp))
        Text(
            text = label,
            style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
            color = tint,
            fontWeight = if (selected) FontWeight.Medium else FontWeight.Normal,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun AdvancedPage(
    selectedPolicyMode: RegionalPolicyMode?,
    firstFocusRequester: FocusRequester,
    policyUpdateInProgress: Boolean,
    policyUpdateError: String,
    onRegionalPolicyConfirmed: (RegionalPolicyMode) -> Unit,
    autoConnectEnabled: Boolean,
    onAutoConnectChange: (Boolean) -> Unit,
    connectionState: VpnConnectionState,
    onActivationCodeSubmit: suspend (String) -> Result<Unit>,
    compact: Boolean,
    tight: Boolean,
    modifier: Modifier = Modifier,
) {
    var dnsValue by remember { mutableStateOf(readDnsSetting()) }
    var statusText by remember { mutableStateOf("") }
    val settingsScroll = rememberScrollState()
    val scrollScope = rememberCoroutineScope()
    val context = LocalContext.current
    val isTv = remember(context) { isSkryonTelevision(context) }

    Box(modifier = modifier) {
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(end = if (isTv) 54.dp else 0.dp)
            .verticalScroll(settingsScroll),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = "Расширенные",
            style = if (tight) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
            color = AppUiColors.TextPrimary,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Региональная политика и параметры VPN",
            style = MaterialTheme.typography.titleMedium,
            color = AppUiColors.TextSecondary,
            maxLines = 2,
        )
        Spacer(Modifier.height(if (tight) 14.dp else 18.dp))

        RegionalPolicyCard(
            selectedMode = selectedPolicyMode,
            firstFocusRequester = firstFocusRequester,
            updateInProgress = policyUpdateInProgress,
            updateError = policyUpdateError,
            compact = compact,
            tight = tight,
            onPolicyConfirmed = onRegionalPolicyConfirmed,
        )

        Spacer(Modifier.height(if (tight) 12.dp else 16.dp))

        DeviceTableCard(
            compact = compact,
            tight = tight,
        )

        Spacer(Modifier.height(if (tight) 12.dp else 16.dp))

        SubscriptionCodeCard(
            connectionState = connectionState,
            onActivationCodeSubmit = onActivationCodeSubmit,
            compact = compact,
            tight = tight,
        )

        Spacer(Modifier.height(if (tight) 12.dp else 16.dp))

        AutoConnectCard(
            enabled = autoConnectEnabled,
            compact = compact,
            onCheckedChange = onAutoConnectChange,
        )

        Spacer(Modifier.height(if (tight) 12.dp else 16.dp))

        AppUpdateCard(compact = compact, tight = tight)

        Spacer(Modifier.height(if (tight) 12.dp else 16.dp))

        DnsSettingsCard(
            dnsValue = dnsValue,
            statusText = statusText,
            compact = compact,
            tight = tight,
            onDnsChange = {
                dnsValue = it
                statusText = ""
            },
            onSaveClick = {
                val normalized = normalizeDnsInput(dnsValue)
                dnsValue = normalized
                saveDnsSettings(normalized)
                statusText = "DNS сохранён. Переподключите VPN."
            },
        )

        Spacer(Modifier.height(if (tight) 8.dp else 12.dp))
    }
    // Explicit, always-visible TV scroll controls supplement automatic
    // focus-based scrolling. Physical remote DPAD selects arrows, Enter scrolls.
    if (isTv) {
        Column(
            modifier = Modifier.align(Alignment.CenterEnd).width(46.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            TextButton(
                onClick = {
                    scrollScope.launch { settingsScroll.animateScrollBy(-280.dp.value * context.resources.displayMetrics.density) }
                },
                enabled = settingsScroll.canScrollBackward,
                modifier = Modifier.tvRemoteHighlight(RoundedCornerShape(12.dp)),
            ) { Text("↑", style = MaterialTheme.typography.headlineSmall) }
            TextButton(
                onClick = {
                    scrollScope.launch { settingsScroll.animateScrollBy(280.dp.value * context.resources.displayMetrics.density) }
                },
                enabled = settingsScroll.canScrollForward,
                modifier = Modifier.tvRemoteHighlight(RoundedCornerShape(12.dp)),
            ) { Text("↓", style = MaterialTheme.typography.headlineSmall) }
        }
    }
    }
}

@Composable
private fun SubscriptionCodeCard(
    connectionState: VpnConnectionState,
    onActivationCodeSubmit: suspend (String) -> Result<Unit>,
    compact: Boolean,
    tight: Boolean,
) {
    val scope = rememberCoroutineScope()
    var code by remember { mutableStateOf("") }
    var statusText by remember { mutableStateOf("") }
    var isLoading by remember { mutableStateOf(false) }
    val disconnected = connectionState == VpnConnectionState.Disconnected
    val shape = RoundedCornerShape(if (compact) 18.dp else 22.dp)

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.96f))
            .border(1.dp, AppUiColors.Border, shape)
            .padding(horizontal = if (compact) 14.dp else 18.dp, vertical = if (tight) 14.dp else 18.dp),
    ) {
        Text(
            text = "Активировать другой тариф",
            style = MaterialTheme.typography.titleMedium,
            color = AppUiColors.TextPrimary,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Введите код после покупки. Текущий доступ заменится только после успешной проверки нового кода.",
            style = MaterialTheme.typography.bodySmall,
            color = AppUiColors.TextSecondary,
        )
        Spacer(Modifier.height(if (tight) 10.dp else 14.dp))
        OutlinedTextField(
            value = code,
            onValueChange = {
                code = sanitizeSkryonActivationCode(it)
                statusText = ""
            },
            modifier = Modifier.fillMaxWidth().tvRemoteHighlight(RoundedCornerShape(12.dp)),
            enabled = !isLoading,
            singleLine = true,
            label = { Text("Новый код") },
            keyboardOptions = KeyboardOptions(
                capitalization = KeyboardCapitalization.Characters,
                keyboardType = KeyboardType.Ascii,
            ),
        )
        Spacer(Modifier.height(10.dp))
        Button(
            onClick = {
                if (isLoading) return@Button
                if (!disconnected) {
                    statusText = "Сначала отключите VPN"
                    return@Button
                }
                if (code.length != SKRYON_ACTIVATION_CODE_LENGTH) {
                    statusText = "Введите код полностью"
                    return@Button
                }
                scope.launch {
                    isLoading = true
                    statusText = ""
                    onActivationCodeSubmit(code).fold(
                        onSuccess = {
                            code = ""
                            statusText = "Новый тариф активирован"
                        },
                        onFailure = { error ->
                            statusText = error.message.orEmpty().ifBlank { "Ошибка активации" }
                        },
                    )
                    isLoading = false
                }
            },
            enabled = !isLoading,
            modifier = Modifier.fillMaxWidth().tvRemoteHighlight(),
            colors = ButtonDefaults.buttonColors(
                containerColor = AppUiColors.TextPrimary,
                contentColor = Color.White,
            ),
        ) {
            Text(if (isLoading) "Проверка..." else "Активировать код")
        }
        if (statusText.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodySmall,
                color = AppUiColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun RegionalPolicyCard(
    selectedMode: RegionalPolicyMode?,
    firstFocusRequester: FocusRequester,
    updateInProgress: Boolean,
    updateError: String,
    compact: Boolean,
    tight: Boolean,
    onPolicyConfirmed: (RegionalPolicyMode) -> Unit,
) {
    var showOutsideRussiaConfirmation by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(if (compact) 18.dp else 22.dp)

    fun requestMode(mode: RegionalPolicyMode) {
        if (updateInProgress || mode == selectedMode) {
            return
        }
        if (mode == RegionalPolicyMode.International) {
            showOutsideRussiaConfirmation = true
        } else {
            onPolicyConfirmed(mode)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Color.White.copy(alpha = 0.96f))
            .border(1.dp, AppUiColors.Border, shape)
            .padding(horizontal = if (compact) 14.dp else 18.dp, vertical = if (tight) 14.dp else 18.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = "Региональная политика",
            style = MaterialTheme.typography.titleMedium,
            color = AppUiColors.TextPrimary,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Выберите территорию текущего использования VPN.",
            style = MaterialTheme.typography.bodySmall,
            color = AppUiColors.TextSecondary,
        )
        Spacer(Modifier.height(if (tight) 10.dp else 14.dp))
        PolicyChoiceRow(
            selected = selectedMode == RegionalPolicyMode.International,
            modifier = Modifier.focusRequester(firstFocusRequester),
            enabled = !updateInProgress,
            title = "Международный",
            description = "Для использования за пределами Российской Федерации",
            onClick = { requestMode(RegionalPolicyMode.International) },
        )
        Spacer(Modifier.height(8.dp))
        PolicyChoiceRow(
            selected = selectedMode == RegionalPolicyMode.Russia,
            enabled = !updateInProgress,
            title = "Российская Федерация",
            description = "Для использования в Российской Федерации",
            onClick = { requestMode(RegionalPolicyMode.Russia) },
        )
        Spacer(Modifier.height(if (tight) 10.dp else 14.dp))
        Text(
            text = "Местоположение не определяется автоматически.",
            style = MaterialTheme.typography.bodySmall,
            color = AppUiColors.TextSecondary,
        )
        if (updateInProgress) {
            Spacer(Modifier.height(12.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp),
                    strokeWidth = 2.dp,
                    color = AppUiColors.TextPrimary,
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    text = "Применяем политику…",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppUiColors.TextPrimary,
                )
            }
        } else if (updateError.isNotBlank()) {
            Spacer(Modifier.height(12.dp))
            Text(
                text = updateError,
                style = MaterialTheme.typography.bodySmall,
                color = Color(0xFFB42318),
            )
        }
    }

    if (showOutsideRussiaConfirmation) {
        AlertDialog(
            onDismissRequest = { showOutsideRussiaConfirmation = false },
            title = {
                Text(
                    text = "Использование за пределами РФ",
                    fontWeight = FontWeight.SemiBold,
                )
            },
            text = {
                Text(
                    text = "Я подтверждаю, что текущее VPN-подключение используется за пределами Российской Федерации.",
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        showOutsideRussiaConfirmation = false
                        onPolicyConfirmed(RegionalPolicyMode.International)
                    },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = AppUiColors.TextPrimary,
                        contentColor = Color.White,
                    ),
                ) {
                    Text(
                        text = "Подтвердить и переподключиться",
                        textAlign = TextAlign.Center,
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { showOutsideRussiaConfirmation = false }) {
                    Text("Отмена")
                }
            },
        )
    }
}

@Composable
private fun PolicyChoiceRow(
    selected: Boolean,
    enabled: Boolean,
    title: String,
    description: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val shape = RoundedCornerShape(14.dp)
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) AppUiColors.SelectedSurface else Color.Transparent)
            .border(
                width = 1.dp,
                color = if (selected) AppUiColors.TextPrimary.copy(alpha = 0.22f) else AppUiColors.Border,
                shape = shape,
            )
            .tvRemoteHighlight(shape)
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 10.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            enabled = enabled,
            onClick = null,
        )
        Spacer(Modifier.width(8.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = AppUiColors.TextPrimary,
                fontWeight = FontWeight.SemiBold,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                text = description,
                style = MaterialTheme.typography.bodySmall,
                color = AppUiColors.TextSecondary,
            )
        }
    }
}

@Composable
private fun DnsSettingsCard(
    dnsValue: String,
    statusText: String,
    compact: Boolean,
    tight: Boolean,
    onDnsChange: (String) -> Unit,
    onSaveClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (compact) 18.dp else 22.dp))
            .background(Color.White.copy(alpha = 0.96f))
            .border(1.dp, AppUiColors.Border, RoundedCornerShape(if (compact) 18.dp else 22.dp))
            .padding(horizontal = if (compact) 14.dp else 18.dp, vertical = if (tight) 14.dp else 18.dp),
        horizontalAlignment = Alignment.Start,
    ) {
        Text(
            text = "DNS",
            style = MaterialTheme.typography.titleMedium,
            color = AppUiColors.TextPrimary,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
        )
        Spacer(Modifier.height(if (tight) 10.dp else 14.dp))
        OutlinedTextField(
            value = dnsValue,
            onValueChange = onDnsChange,
            modifier = Modifier.fillMaxWidth().tvRemoteHighlight(RoundedCornerShape(12.dp)),
            singleLine = true,
            label = { Text("DNS сервер") },
            placeholder = { Text("1.1.1.1,8.8.8.8") },
            shape = RoundedCornerShape(16.dp),
        )
        Spacer(Modifier.height(8.dp))
        Text(
            text = "Можно указать один или несколько DNS через запятую.",
            style = MaterialTheme.typography.bodySmall,
            color = AppUiColors.TextSecondary,
        )
        Spacer(Modifier.height(if (tight) 12.dp else 16.dp))
        Button(
            onClick = onSaveClick,
            modifier = Modifier
                .fillMaxWidth()
                .height(if (tight) 50.dp else 54.dp)
                .tvRemoteHighlight(RoundedCornerShape(if (compact) 18.dp else 22.dp)),
            shape = RoundedCornerShape(if (compact) 18.dp else 22.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = AppUiColors.TextPrimary,
                contentColor = Color.White,
            ),
        ) {
            Text(
                text = "Сохранить DNS",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
            )
        }
        if (statusText.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(
                text = statusText,
                style = MaterialTheme.typography.bodyMedium,
                color = AppUiColors.PositiveStrong,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth(),
            )
        }
    }
}

/**
 * Manual APK update entry point for the SKRYON TV/phone Compose application.
 * The OS installer asks the user to approve the actual package replacement.
 */
@Composable
private fun AppUpdateCard(compact: Boolean, tight: Boolean) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var checkingOrDownloading by remember { mutableStateOf(false) }
    var statusText by remember { mutableStateOf("") }
    var offeredUpdate by remember { mutableStateOf<CheckUpdateResult?>(null) }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(if (compact) 18.dp else 22.dp))
            .background(Color.White)
            .border(1.dp, Color(0xFFE5E7EB), RoundedCornerShape(if (compact) 18.dp else 22.dp))
            .padding(if (tight) 14.dp else 18.dp),
    ) {
        Text(
            text = "Обновление приложения",
            style = MaterialTheme.typography.titleMedium,
            color = AppUiColors.TextPrimary,
            fontWeight = FontWeight.SemiBold,
        )
        Spacer(Modifier.height(6.dp))
        Text(
            text = "Текущая версия: ${BuildConfig.VERSION_NAME}",
            style = MaterialTheme.typography.bodyMedium,
            color = AppUiColors.TextSecondary,
        )
        Spacer(Modifier.height(10.dp))
        Button(
            enabled = !checkingOrDownloading,
            onClick = {
                scope.launch {
                    checkingOrDownloading = true
                    statusText = ""
                    try {
                        val result = UpdateCheckerManager.checkForUpdate()
                        if (result.hasUpdate) {
                            offeredUpdate = result
                        } else {
                            statusText = "Установлена последняя версия"
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        statusText = "Не удалось проверить обновление. Проверьте интернет и повторите."
                    } finally {
                        checkingOrDownloading = false
                    }
                }
            },
            modifier = Modifier.tvRemoteHighlight(RoundedCornerShape(12.dp)),
        ) {
            Text(if (checkingOrDownloading) "Подождите…" else "Проверить обновление")
        }
        if (statusText.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(statusText, color = AppUiColors.TextSecondary, style = MaterialTheme.typography.bodyMedium)
        }
    }

    offeredUpdate?.let { update ->
        AlertDialog(
            onDismissRequest = { if (!checkingOrDownloading) offeredUpdate = null },
            title = { Text("Доступна версия ${update.latestVersion.orEmpty()}") },
            text = { Text(update.releaseNotes?.take(400).orEmpty().ifBlank { "Исправления и улучшения SKRYON." }) },
            confirmButton = {
                TextButton(
                    enabled = !checkingOrDownloading,
                    onClick = {
                        offeredUpdate = null
                        val apkUrl = update.downloadUrl
                        if (apkUrl.isNullOrBlank()) {
                            statusText = "Для этой версии не опубликован подходящий APK."
                        } else {
                            scope.launch {
                                checkingOrDownloading = true
                                statusText = "Скачиваем обновление…"
                                try {
                                    val apk = UpdateCheckerManager.downloadApk(context, apkUrl)
                                        ?: error("APK download failed")
                                    val uri = FileProvider.getUriForFile(
                                        context,
                                        "${context.packageName}.cache",
                                        apk,
                                    )
                                    val installerIntent = Intent(Intent.ACTION_VIEW).apply {
                                        setDataAndType(uri, "application/vnd.android.package-archive")
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(installerIntent)
                                    statusText = "Подтвердите установку в системном окне Android."
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    statusText = "Не удалось скачать или открыть обновление. Проверьте интернет и разрешение на установку APK."
                                } finally {
                                    checkingOrDownloading = false
                                }
                            }
                        }
                    },
                ) { Text("Обновить") }
            },
            dismissButton = {
                TextButton(onClick = { offeredUpdate = null }) { Text("Позже") }
            },
        )
    }
}

private fun readDnsSetting(): String {
    return normalizeDnsInput(MmkvManager.decodeSettingsString(AppConfig.PREF_VPN_DNS, AppConfig.DNS_VPN))
}

private fun saveDnsSettings(dns: String) {
    MmkvManager.encodeSettings(AppConfig.PREF_VPN_DNS, dns)
    MmkvManager.encodeSettings(AppConfig.PREF_REMOTE_DNS, dns)
    MmkvManager.encodeSettings(AppConfig.PREF_DOMESTIC_DNS, dns)
}

private fun normalizeDnsInput(value: String?): String {
    return value
        ?.split(',', '\n', ';', ' ')
        ?.map { it.trim() }
        ?.filter { it.isNotEmpty() }
        ?.joinToString(",")
        ?.takeIf { it.isNotEmpty() }
        ?: AppConfig.DNS_VPN
}

@Composable
private fun BackgroundShape(modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        drawCircle(Color(0xFFF1F5F7).copy(alpha = 0.78f), radius = w * 0.30f, center = Offset(w * 0.13f, h * 0.36f))
        drawCircle(Color(0xFFF1F5F7).copy(alpha = 0.72f), radius = w * 0.31f, center = Offset(w * 0.85f, h * 0.34f))
        val center = Path().apply {
            moveTo(w * 0.50f, h * 0.04f)
            lineTo(w * 0.92f, h * 0.74f)
            lineTo(w * 0.08f, h * 0.74f)
            close()
        }
        drawPath(center, Color.White.copy(alpha = 0.52f))
        drawRect(brush = Brush.verticalGradient(0f to Color.White.copy(alpha = 0f), 1f to Color.White))
    }
}

@Composable
fun HumanSilhouetteBlock(uiState: VpnMainUiState, modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) { StatusBeacon(uiState.connectionState) }
}

@Composable
fun HologramManBlock(uiState: VpnMainUiState, modifier: Modifier = Modifier) {
    HumanSilhouetteBlock(uiState = uiState, modifier = modifier)
}

@Composable
fun LocationSelector(selectedLocation: VpnLocationOption, locations: List<VpnLocationOption>, onLocationSelected: (String) -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier = modifier
            .clip(RoundedCornerShape(18.dp))
            .background(AppUiColors.Surface)
            .border(1.dp, AppUiColors.Border, RoundedCornerShape(18.dp))
            .clickable(enabled = locations.isNotEmpty()) { onLocationSelected(selectedLocation.title) }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = selectedLocation.regionLabel(),
            style = MaterialTheme.typography.bodyLarge,
            color = AppUiColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
fun ConnectionTimer(time: String) {
    Text(time, style = MaterialTheme.typography.headlineMedium, color = AppUiColors.TextPrimary, fontWeight = FontWeight.Medium)
}

@Composable
fun ConnectionStatusOverlay(uiState: VpnMainUiState, modifier: Modifier = Modifier) { Box(modifier = modifier) }

@Composable
fun ActivationKeyField(value: String, onValueChange: (String) -> Unit, enabled: Boolean, modifier: Modifier = Modifier) { Box(modifier = modifier) }

@Composable
fun PrimaryConnectButton(
    state: VpnConnectionState,
    enabled: Boolean,
    onClick: () -> Unit,
    compact: Boolean = false,
    tight: Boolean = false,
    checkingConnection: Boolean = false,
    modifier: Modifier = Modifier,
) {
    CalmConnectAction(
        state = state,
        enabled = enabled,
        checkingConnection = checkingConnection,
        compact = compact,
        tight = tight,
        onClick = onClick,
        modifier = modifier,
    )
}

@Composable
private fun PauseGlyph(tint: Color, compact: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(if (compact) 3.dp else 4.dp).height(if (compact) 16.dp else 18.dp).clip(RoundedCornerShape(999.dp)).background(tint))
        Spacer(Modifier.width(6.dp))
        Box(Modifier.width(if (compact) 3.dp else 4.dp).height(if (compact) 16.dp else 18.dp).clip(RoundedCornerShape(999.dp)).background(tint))
    }
}

private enum class MainTab { Home, Advanced }

private enum class MiniIconType { Home, Settings }

@Composable
private fun MiniIcon(type: MiniIconType, tint: Color, size: Dp) {
    Canvas(Modifier.size(size)) {
        val sw = this.size.width
        val sh = this.size.height
        val minSide = this.size.minDimension
        val stroke = (minSide * 0.08f).coerceAtLeast(1.5f)
        when (type) {
            MiniIconType.Home -> {
                val p = Path().apply {
                    moveTo(sw * 0.18f, sh * 0.48f)
                    lineTo(sw * 0.50f, sh * 0.20f)
                    lineTo(sw * 0.82f, sh * 0.48f)
                    lineTo(sw * 0.76f, sh * 0.82f)
                    lineTo(sw * 0.28f, sh * 0.82f)
                    close()
                }
                drawPath(p, tint)
            }
            MiniIconType.Settings -> {
                drawCircle(tint, radius = minSide * 0.23f, center = Offset(sw / 2f, sh / 2f), style = Stroke(width = stroke))
                repeat(6) { index ->
                    val angle = Math.toRadians((index * 60.0) - 90.0)
                    val start = Offset(sw / 2f + kotlin.math.cos(angle).toFloat() * minSide * 0.30f, sh / 2f + kotlin.math.sin(angle).toFloat() * minSide * 0.30f)
                    val end = Offset(sw / 2f + kotlin.math.cos(angle).toFloat() * minSide * 0.42f, sh / 2f + kotlin.math.sin(angle).toFloat() * minSide * 0.42f)
                    drawLine(tint, start, end, strokeWidth = stroke, cap = StrokeCap.Round)
                }
                drawCircle(tint, radius = minSide * 0.06f, center = Offset(sw / 2f, sh / 2f))
            }
        }
    }
}

private fun VpnLocationOption.cityLabel(): String {
    val value = title.trim()
    val lower = value.lowercase().replace('_', '-').replace('.', '-').replace(' ', '-')
    return when {
        value.isBlank() -> "Париж"
        lower.contains("paris") || lower.contains("париж") || lower.contains("france") || hasRegionToken(lower, "fr") -> "Париж"
        lower.contains("frankfurt") || lower.contains("germany") || hasRegionToken(lower, "de") -> "Франкфурт"
        lower.contains("amsterdam") || lower.contains("netherlands") || hasRegionToken(lower, "nl") -> "Амстердам"
        lower.contains("moscow") || lower.contains("москва") || hasRegionToken(lower, "ru") -> "Москва"
        lower.contains("warsaw") || hasRegionToken(lower, "pl") -> "Варшава"
        lower.contains("london") || hasRegionToken(lower, "uk") || hasRegionToken(lower, "gb") -> "Лондон"
        lower.contains("new-york") || lower.contains("newyork") || hasRegionToken(lower, "us") || hasRegionToken(lower, "usa") -> "Нью-Йорк"
        lower.contains("stockholm") || hasRegionToken(lower, "se") -> "Стокгольм"
        lower.contains("helsinki") || hasRegionToken(lower, "fi") -> "Хельсинки"
        lower.contains("madrid") || hasRegionToken(lower, "es") -> "Мадрид"
        lower.contains("milan") || hasRegionToken(lower, "it") -> "Милан"
        lower.contains("istanbul") || hasRegionToken(lower, "tr") -> "Стамбул"
        lower.contains("singapore") || hasRegionToken(lower, "sg") -> "Сингапур"
        lower.contains("skryon") -> "Париж"
        lower.contains("europe") || hasRegionToken(lower, "eu") -> "Европа"
        else -> value
    }
}

private fun VpnLocationOption.countryCodeLabel(): String {
    val value = title.trim().lowercase().replace('_', '-').replace('.', '-').replace(' ', '-')
    return when {
        cityLabel() == "Париж" -> "FR"
        cityLabel() == "Франкфурт" -> "DE"
        cityLabel() == "Амстердам" -> "NL"
        cityLabel() == "Москва" -> "RU"
        cityLabel() == "Варшава" -> "PL"
        cityLabel() == "Лондон" -> "UK"
        cityLabel() == "Нью-Йорк" -> "US"
        cityLabel() == "Стокгольм" -> "SE"
        cityLabel() == "Хельсинки" -> "FI"
        cityLabel() == "Мадрид" -> "ES"
        cityLabel() == "Милан" -> "IT"
        cityLabel() == "Стамбул" -> "TR"
        cityLabel() == "Сингапур" -> "SG"
        cityLabel() == "Европа" -> "EU"
        hasRegionToken(value, "fr") -> "FR"
        hasRegionToken(value, "de") -> "DE"
        hasRegionToken(value, "nl") -> "NL"
        hasRegionToken(value, "ru") -> "RU"
        hasRegionToken(value, "pl") -> "PL"
        hasRegionToken(value, "uk") || hasRegionToken(value, "gb") -> "UK"
        hasRegionToken(value, "us") || hasRegionToken(value, "usa") -> "US"
        hasRegionToken(value, "eu") -> "EU"
        else -> "VPN"
    }
}

private fun VpnLocationOption.regionLabel(): String {
    val city = cityLabel()
    return when (city) {
        "Париж" -> "Регион FR"
        "Франкфурт" -> "Регион DE"
        "Амстердам" -> "Регион NL"
        "Москва" -> "Регион RU"
        "Варшава" -> "Регион PL"
        "Лондон" -> "Регион UK"
        "Нью-Йорк" -> "Регион US"
        "Европа" -> "Регион EU"
        else -> city
    }
}

private fun hasRegionToken(value: String, token: String): Boolean {
    return Regex("(^|[^a-z0-9])${Regex.escape(token.lowercase())}([^a-z0-9]|$)").containsMatchIn(value)
}

private object AppUiColors {
    val Background = Color.White
    val Surface = Color(0xFFF9FAFB)
    val SelectedSurface = Color(0xFFF4F6F8)
    val RegionSelected = Color(0xFFF3FAEF)
    val Border = Color(0xFFE6E9EE)
    val TextPrimary = Color(0xFF111319)
    // Contrast-friendly for Android TV and smaller full-HD text.
    val TextSecondary = Color(0xFF535D6B)
    val Positive = Color(0xFF74C84F)
    val PositiveStrong = Color(0xFF36A852)
}
