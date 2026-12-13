package com.v2ray.ang.ui.premium.vpn

import android.content.Context
import androidx.activity.compose.BackHandler
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.Looper
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.HorizontalDivider
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Switch
import com.v2ray.ang.ui.premium.vpn.TvCrispText as Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.layout.requiredWidth
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.v2ray.ang.AppConfig
import com.v2ray.ang.R
import com.v2ray.ang.handler.MmkvManager
import com.v2ray.ang.handler.RegionalPolicyManager
import com.v2ray.ang.handler.RegionalPolicyMode
import com.v2ray.ang.handler.SkryonRegionPreference
import com.v2ray.ang.handler.SkryonVpnConnectionIntent
import com.v2ray.ang.handler.SkryonVpnAutoConnectScheduler
import com.v2ray.ang.handler.shouldAutoReconnectVpn
import com.v2ray.ang.ui.premium.SKRYON_ACTIVATION_CODE_LENGTH
import com.v2ray.ang.ui.premium.sanitizeSkryonActivationCode
import com.v2ray.ang.util.Utils
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.findViewTreeLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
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
    // Invalidate pending permission callbacks when the user explicitly cancels.
    var permissionRequestGeneration by remember { mutableStateOf(0L) }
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
        PreVpnConnectionQualityChecker(context, measureTunnel = isSkryonTelevision(context))
    }
    VpnMainScreen(
        uiState = uiState,
        locations = uiState.locations,
        onLocationSelected = viewModel::onLocationSelected,
        onConnectClick = {
            if (viewModel.uiState.value.connectionState == VpnConnectionState.Disconnected) {
                val generation = ++permissionRequestGeneration
                requestVpnPermission {
                    if (generation == permissionRequestGeneration &&
                        viewModel.uiState.value.connectionState == VpnConnectionState.Disconnected
                    ) {
                        viewModel.onConnectClick(startVpnService)
                    }
                }
            }
        },
        onDisconnectClick = {
            permissionRequestGeneration += 1L
            viewModel.onDisconnectClick(stopVpnService)
        },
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
    var regionPageOpen by remember { mutableStateOf(false) }
    var lowerHomeHeightPx by remember { mutableStateOf(0) }
    val density = LocalDensity.current
    BackHandler(enabled = regionPageOpen) { regionPageOpen = false }
    var autoConnectEnabled by remember { mutableStateOf(MmkvManager.decodeStartOnBoot()) }
    var regionalPolicyMode by remember { mutableStateOf(RegionalPolicyManager.readMode()) }
    var regionalPolicyUpdating by remember { mutableStateOf(false) }
    var regionalPolicyError by remember { mutableStateOf("") }
    var reconnectAfterPolicyChange by remember { mutableStateOf(false) }
    var lastManualCancelAt by remember { mutableStateOf(-1L) }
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
    LaunchedEffect(selectedTab, uiState.connectButtonEnabled, isTelevision, regionPageOpen) {
        if (isTelevision && !regionPageOpen && selectedTab == MainTab.Home && uiState.connectButtonEnabled) {
            runCatching { homeConnectFocus.requestFocus() }
        }
    }
    // Directory refreshes must not steal focus while navigating settings.
    LaunchedEffect(selectedTab, isTelevision) {
        if (isTelevision && selectedTab == MainTab.Advanced && !regionalPolicyUpdating) {
            advancedFirstFocus.requestFocus()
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

    // A verified tunnel is shown immediately. TV quality checks are advisory
    // and only run while the foreground home screen is visible.
    val qualityLifecycleOwner = LocalView.current.findViewTreeLifecycleOwner()
    LaunchedEffect(uiState.connectionState, physicalLinkAvailable, isTelevision) {
        if (!isTelevision) {
            connectionQuality = null
            if (uiState.connectionState == VpnConnectionState.Connected && physicalLinkAvailable) {
                connectionQuality = checkPreVpnConnection().quality
            }
        }
    }
    LaunchedEffect(uiState.connectionState, physicalLinkAvailable, isTelevision, selectedTab, qualityLifecycleOwner) {
        if (!isTelevision) return@LaunchedEffect
        if (uiState.connectionState != VpnConnectionState.Connected || !physicalLinkAvailable) {
            connectionQuality = null
            return@LaunchedEffect
        }
        if (selectedTab != MainTab.Home) return@LaunchedEffect
        qualityLifecycleOwner?.lifecycle?.repeatOnLifecycle(Lifecycle.State.STARTED) {
            val stabilizer = TvConnectionQualityStabilizer(connectionQuality)
            while (isActive) {
                val sample = checkPreVpnConnection().quality
                connectionQuality = stabilizer.record(sample)
                // Confirm a potential transition promptly, not 30 seconds later.
                delay(if (stabilizer.needsConfirmation) 3_000L else 30_000L)
            }
        }
    }

    LaunchedEffect(
        reconnectAfterPolicyChange,
        uiState.connectionState,
        uiState.connectButtonEnabled,
    ) {
        if (reconnectAfterPolicyChange && uiState.connectionState == VpnConnectionState.Disconnected &&
            uiState.connectButtonEnabled
        ) {
            reconnectAfterPolicyChange = false
            onConnectClick()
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
        val regionPanelWidth = maxWidth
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
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .weight(1f)
                        .padding(top = if (tight) 8.dp else 14.dp, bottom = if (tight) 8.dp else 14.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Top,
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .then(
                                if (isTelevision || tvLandscape) Modifier else Modifier.layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    val artWidth = minOf(constraints.maxWidth, 400.dp.roundToPx())
                                    val artHeight = (artWidth * (460f / 768f)).toInt()
                                    val gap = (constraints.maxHeight - artHeight - 4.dp.roundToPx()).coerceAtLeast(0)
                                    val reserve = (if (tight) 72.dp else 88.dp).roundToPx()
                                    val titleHeight = (if (tight) 32.dp else 36.dp).roundToPx()
                                    val clearance = (if (tight) 2.dp else 8.dp).roundToPx()
                                    val maxShift = (gap - maxOf(reserve, placeable.height) - clearance).coerceAtLeast(0)
                                    val shift = ((gap - titleHeight) / 2 + 10.dp.roundToPx()).coerceIn(0, maxShift)
                                    // Move only the status; keep its measured slot and hero unchanged.
                                    val ringSpace = (if (tight) 28.dp else 36.dp).roundToPx()
                                    val extra = (ringSpace - shift).coerceIn(0, (constraints.maxHeight - placeable.height).coerceAtLeast(0))
                                    layout(placeable.width, placeable.height + extra) {
                                        placeable.placeRelative(0, shift + extra)
                                    }
                                },
                            )
                            .heightIn(min = if (tvLandscape) 52.dp else if (tight) 72.dp else 88.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Top,
                    ) {
                        val statusTitle: @Composable () -> Unit = {
                            Text(
                                text = when {
                                    !physicalLinkAvailable -> "Нет интернета"
                                    isTelevision && uiState.connectionState == VpnConnectionState.Connected ->
                                        tvConnectedTitle(connectionQuality)
                                    else -> screenTitle(uiState.connectionState)
                                },
                                style = if (tight) MaterialTheme.typography.headlineSmall else MaterialTheme.typography.headlineMedium,
                                fontWeight = FontWeight.SemiBold,
                                color = AppUiColors.TextPrimary,
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                            )
                        }
                        if (!isTelevision && !tvLandscape) {
                            Box(contentAlignment = Alignment.TopCenter) {
                                statusTitle()
                                if (physicalLinkAvailable && uiState.connectionState == VpnConnectionState.Connecting) {
                                    PhoneConnectingDots(
                                        modifier = Modifier
                                            .align(Alignment.TopCenter)
                                            .offset(y = if (tight) (-28).dp else (-36).dp)
                                            .size(if (tight) 20.dp else 26.dp),
                                    )
                                }
                            }
                        } else {
                            statusTitle()
                        }
                        if (isTelevision && uiState.connectionState == VpnConnectionState.Connected) {
                            Spacer(Modifier.height(4.dp))
                            Text(
                                text = if (physicalLinkAvailable) tvConnectedSubtitle(connectionQuality) else "VPN остаётся включённым",
                                style = MaterialTheme.typography.bodyMedium,
                                color = when {
                                    !physicalLinkAvailable -> AppUiColors.TextSecondary
                                    isPoorTvConnection(connectionQuality) -> Color(0xFFB94A48)
                                    else -> Color(0xFF2F8053)
                                },
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                            )
                        } else if (tvLandscape && uiState.connectionState == VpnConnectionState.Connected && physicalLinkAvailable) {
                            Spacer(Modifier.height(4.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Text(
                                    text = screenSubtitle(uiState.connectionState),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = AppUiColors.TextSecondary,
                                    maxLines = 1,
                                )
                                Text("·", color = AppUiColors.TextSecondary)
                                Text(
                                    text = if (isTelevision) connectionQualityLabel(connectionQuality) else phoneConnectionQualityLabel(connectionQuality),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = when (connectionQuality) {
                                        PreVpnConnectionQuality.Good -> AppUiColors.PositiveStrong
                                        PreVpnConnectionQuality.Unstable -> if (isTelevision) AppUiColors.TextSecondary else Color(0xFFB94A48)
                                        PreVpnConnectionQuality.Critical -> if (isTelevision) Color(0xFFC25B18) else Color(0xFFB94A48)
                                        PreVpnConnectionQuality.Offline -> if (isTelevision) Color(0xFFC25B18) else AppUiColors.TextSecondary
                                        else -> AppUiColors.TextSecondary
                                    },
                                    maxLines = 1,
                                )
                            }
                        } else {
                            if (uiState.connectionState != VpnConnectionState.Disconnected || !physicalLinkAvailable) {
                                Spacer(Modifier.height(if (tight) 4.dp else 6.dp))
                                Text(
                                    text = when {
                                        !physicalLinkAvailable && uiState.connectionState == VpnConnectionState.Connected ->
                                            "VPN остаётся включённым"
                                        !physicalLinkAvailable -> "Ожидаем восстановление сети"
                                        else -> screenSubtitle(uiState.connectionState)
                                    },
                                    style = if (tight) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.titleMedium,
                                    color = AppUiColors.TextSecondary,
                                    textAlign = TextAlign.Center,
                                    maxLines = 1,
                                )
                            }
                            if (uiState.connectionState == VpnConnectionState.Connected) {
                                Spacer(Modifier.height(if (tight) 4.dp else 6.dp))
                                Text(
                                    text = if (!physicalLinkAvailable) {
                                        "Нет сети. VPN восстановит связь автоматически"
                                    } else {
                                        if (isTelevision) connectionQualityLabel(connectionQuality) else phoneConnectionQualityLabel(connectionQuality)
                                    },
                                    style = MaterialTheme.typography.bodySmall,
                                    color = when {
                                        !physicalLinkAvailable -> Color(0xFFC25B18)
                                        connectionQuality == PreVpnConnectionQuality.Good -> AppUiColors.PositiveStrong
                                        !isTelevision && (connectionQuality == PreVpnConnectionQuality.Critical || connectionQuality == PreVpnConnectionQuality.Unstable) -> Color(0xFFB94A48)
                                        isTelevision && (connectionQuality == PreVpnConnectionQuality.Critical || connectionQuality == PreVpnConnectionQuality.Offline) -> Color(0xFFC25B18)
                                        else -> AppUiColors.TextSecondary
                                    },
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(if (tight) 2.dp else 8.dp))
                    BoxWithConstraints(
                        modifier = Modifier
                            .weight(1f)
                            .widthIn(max = if (tvLandscape) 700.dp else 400.dp)
                            .fillMaxWidth()
                            .offset(y = if (isTelevision) 10.dp else 0.dp),
                        contentAlignment = Alignment.BottomCenter,
                    ) {
                        // Shared rocky ground is a native UI layer, not a
                        // modification of the four supplied source images.
                        PanoramaGround(Modifier.fillMaxSize(), strongerContrast = isTelevision)
                        val artHeight = minOf(
                            (maxHeight - 4.dp).coerceAtLeast(0.dp),
                            maxWidth * (460f / 768f)
                        )
                        Box(
                            modifier = Modifier
                                .padding(bottom = 4.dp)
                                .width(artHeight * (768f / 460f))
                                .height(artHeight)
                                .clipToBounds(),
                            contentAlignment = Alignment.BottomCenter,
                        ) {
                            StatusBeacon(
                                connectionState = uiState.connectionState,
                                physicalLinkAvailable = physicalLinkAvailable,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .offset(y = artHeight * (19f / 460f)),
                                blendWithGround = true,
                                artworkScale = if (isTelevision) 1.08f else 1f,
                            )
                        }
                    }
                }
                // Region-directory notices are not connection failures. Do
                // not overlay a stale lookup warning while VPN is starting.
                if (uiState.locationsError.isNotBlank() &&
                    uiState.connectionState == VpnConnectionState.Disconnected
                ) {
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
                Box(
                    Modifier.fillMaxWidth().then(
                        if (regionPageOpen && lowerHomeHeightPx > 0)
                            Modifier.height(with(density) { lowerHomeHeightPx.toDp() })
                        else Modifier
                    ),
                    contentAlignment = Alignment.TopCenter,
                ) {
                    androidx.compose.animation.AnimatedVisibility(
                        visible = !regionPageOpen,
                        modifier = Modifier.fillMaxWidth(),
                        enter = fadeIn(tween(160, delayMillis = 110)),
                        exit = fadeOut(tween(130)),
                    ) {
                        Column(Modifier.fillMaxWidth().onSizeChanged { if (it.height > 0) lowerHomeHeightPx = it.height }) {
                        RegionSelectorCard(
                            selectedLocation = uiState.selectedLocation,
                            randomRegion = uiState.randomRegion,
                            locations = locations,
                            compact = compact,
                            tight = tight,
                            onOpen = { regionPageOpen = true },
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
                                when (uiState.connectionState) {
                                    VpnConnectionState.Connecting -> {
                                        lastManualCancelAt = android.os.SystemClock.elapsedRealtime()
                                        reconnectAfterPolicyChange = false
                                        onDisconnectClick()
                                    }
                                    VpnConnectionState.Connected -> onDisconnectClick()
                                    VpnConnectionState.Disconnected -> {
                                        val now = android.os.SystemClock.elapsedRealtime()
                                        // Ignore an accidental repeat click immediately after cancel.
                                        if (lastManualCancelAt < 0L || now - lastManualCancelAt >= 1000L) {
                                            onConnectClick()
                                        }
                                    }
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
                    androidx.compose.animation.AnimatedVisibility(
                        visible = regionPageOpen && lowerHomeHeightPx > 0,
                        modifier = Modifier.align(Alignment.TopCenter).requiredWidth(regionPanelWidth),
                        enter = expandVertically(
                            expandFrom = Alignment.Top,
                            animationSpec = tween(260),
                        ),
                        exit = shrinkVertically(
                            shrinkTowards = Alignment.Top,
                            animationSpec = tween(250),
                        ),
                    ) {
                        AnchoredRegionPicker(
                            selectedLocation = uiState.selectedLocation,
                            randomRegion = uiState.randomRegion,
                            locations = locations,
                            isTv = isTelevision,
                            compact = compact,
                            modifier = Modifier.fillMaxWidth().height(with(density) { lowerHomeHeightPx.toDp() }),
                            onBack = { regionPageOpen = false },
                            onLocationSelected = { id ->
                                if (regionPageOpen) {
                                    onLocationSelected(id)
                                    regionPageOpen = false
                                }
                            },
                        )
                    }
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
                                    if (uiState.connectionState != VpnConnectionState.Disconnected) {
                                        reconnectAfterPolicyChange = true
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
                        Spacer(Modifier.height(if (tight) 14.dp else 20.dp))
            BottomNavigationBar(
                selectedTab = selectedTab,
                compact = compact,
                onHomeClick = { selectedTab = MainTab.Home },
                onAdvancedClick = { selectedTab = MainTab.Advanced },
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
private fun PhoneConnectingDots(modifier: Modifier = Modifier) {
    val transition = rememberInfiniteTransition(label = "phoneConnectingDots")
    val phase = transition.animateFloat(
        initialValue = 0f,
        targetValue = 8f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 1050, easing = LinearEasing),
        ),
        label = "dotsPhase",
    )
    Canvas(modifier = modifier) {
        val dotRadius = size.minDimension * 0.075f
        val orbit = size.minDimension / 2f - dotRadius
        for (index in 0 until 8) {
            val angle = index * (kotlin.math.PI / 4.0) - kotlin.math.PI / 2.0
            val age = (phase.value - index + 8f) % 8f
            val alpha = 0.14f + 0.86f * (1f - age / 8f) * (1f - age / 8f)
            drawCircle(
                color = Color(0xFF111319).copy(alpha = alpha),
                radius = dotRadius,
                center = Offset(
                    center.x + orbit * kotlin.math.cos(angle).toFloat(),
                    center.y + orbit * kotlin.math.sin(angle).toFloat(),
                ),
            )
        }
    }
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
private fun PanoramaGround(modifier: Modifier = Modifier, strongerContrast: Boolean = false) {
    Canvas(modifier) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        val base = h - 4.dp.toPx()
        val rise = minOf(25.dp.toPx(), h * 0.19f)
        // Low, irregular rock shelf. The edges dissolve into the white
        // canvas rather than forming an enclosing box or horizontal rule.
        val ridge = Path().apply {
            moveTo(0f, base)
            lineTo(w * .08f, base - rise * .20f)
            lineTo(w * .15f, base - rise * .48f)
            lineTo(w * .23f, base - rise * .32f)
            lineTo(w * .31f, base - rise * .80f)
            lineTo(w * .40f, base - rise * .45f)
            lineTo(w * .48f, base - rise * .75f)
            lineTo(w * .60f, base - rise * .55f)
            lineTo(w * .68f, base - rise * .90f)
            lineTo(w * .77f, base - rise * .35f)
            lineTo(w * .85f, base - rise * .53f)
            lineTo(w * .94f, base - rise * .15f)
            lineTo(w, base)
            lineTo(w, h)
            lineTo(0f, h)
            close()
        }
        drawPath(ridge, Brush.verticalGradient(
            colors = if (strongerContrast) {
                listOf(Color(0xFFA8ADB0), Color(0xFFDCE0E1), Color.White)
            } else listOf(Color(0xFFBEC1C5), Color(0xFFE7E8EA), Color.White),
            startY = base - rise,
            endY = h,
        ))
        // Soft white edge masks give a continuous panoramic silhouette.
        drawRect(Brush.horizontalGradient(
            0f to Color.White,
            .18f to Color.Transparent,
            .82f to Color.Transparent,
            1f to Color.White,
        ))
    }
}

@Composable
private fun StatusBeacon(
    connectionState: VpnConnectionState,
    physicalLinkAvailable: Boolean = true,
    modifier: Modifier = Modifier.width(320.dp).height(192.dp),
    blendWithGround: Boolean = false,
    artworkScale: Float = 1f,
) {
    val visual = pantherVisualState(connectionState, physicalLinkAvailable)
    Crossfade(
        targetState = visual,
        animationSpec = tween(durationMillis = 400),
        // Scale the completed crossfade, not its individual alpha layers.
        // During a fade those layers may be clipped to their unscaled bounds.
        // Every source image must fit inside the layer before compositing.
        modifier = if (artworkScale == 1f) modifier else modifier.graphicsLayer {
            scaleX = artworkScale
            scaleY = artworkScale
            transformOrigin = TransformOrigin(0.5f, 0.80f)
        },
        label = "panther-state",
    ) { state ->
        Image(
            painter = painterResource(state.drawableId),
            contentDescription = state.description,
            modifier = Modifier.fillMaxSize(),
            contentScale = ContentScale.Fit,
            // On white, the supplied monochrome illustrations keep their
            // tonal values. White margins let the UI ground show through.
            colorFilter = if (blendWithGround) remember(artworkScale) {
                val contrast = if (artworkScale > 1f) 1.06f else 1f
                ColorFilter.colorMatrix(ColorMatrix(floatArrayOf(
                    0f, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 0f, 0f,
                    0f, 0f, 0f, 0f, 0f,
                    -0.2126f * contrast, -0.7152f * contrast, -0.0722f * contrast, 0f, 255f * contrast,
                )))
            } else null,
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
    onOpen: () -> Unit,
) {
    val selectedCode = if (randomRegion) "VPN" else selectedLocation.countryCodeLabel()
    val selectedTitle = if (randomRegion) "Случайный регион" else regionPickerCity(selectedLocation)
    val cardShape = RoundedCornerShape(if (compact) 18.dp else 20.dp)
    val entries = locations.filter { it.id.toLongOrNull() != null }
    Row(
        modifier = Modifier.fillMaxWidth()
            .height(if (tight) 72.dp else 78.dp)
            .clip(cardShape)
            .background(Color.White)
            .border(1.dp, AppUiColors.Border.copy(alpha = 0.65f), cardShape)
            .tvRemoteHighlight(cardShape)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, enabled = entries.isNotEmpty()) { onOpen() }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(text = "Регион", style = MaterialTheme.typography.bodySmall, color = AppUiColors.TextSecondary)
            Spacer(Modifier.height(6.dp))
            Row(verticalAlignment = Alignment.CenterVertically) {
                FlagMark(selectedCode, Modifier.width(28.dp).height(22.dp))
                Spacer(Modifier.width(10.dp))
                Text(text = selectedTitle, style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
                    color = AppUiColors.TextPrimary, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
        Canvas(Modifier.size(18.dp)) {
            val ink = Color(0xFF96999D)
            drawLine(ink, Offset(size.width * .35f, size.height * .2f), Offset(size.width * .65f, size.height * .5f), 1.8.dp.toPx(), StrokeCap.Round)
            drawLine(ink, Offset(size.width * .65f, size.height * .5f), Offset(size.width * .35f, size.height * .8f), 1.8.dp.toPx(), StrokeCap.Round)
        }
    }
}

@Composable
private fun AnchoredRegionPicker(
    selectedLocation: VpnLocationOption,
    randomRegion: Boolean,
    locations: List<VpnLocationOption>,
    isTv: Boolean,
    compact: Boolean,
    modifier: Modifier,
    onBack: () -> Unit,
    onLocationSelected: (String) -> Unit,
) {
    val entries = locations.filter { it.id.toLongOrNull() != null }
    val initialFocus = remember { FocusRequester() }
    val shape = RoundedCornerShape(topStart = 26.dp, topEnd = 26.dp)
    Column(
        modifier.clip(shape).background(Color.White)
            .padding(horizontal = if (isTv) 32.dp else 24.dp),
    ) {
        Column(
            Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                .tvRemoteHighlight(RoundedCornerShape(8.dp)).clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onBack),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(Modifier.height(9.dp))
            Box(Modifier.width(36.dp).height(4.dp).clip(RoundedCornerShape(2.dp)).background(Color(0xFFD3D5D7)))
            Row(
                Modifier.fillMaxWidth().height(43.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(text = "Регион", style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.SemiBold, color = AppUiColors.TextPrimary,
                    modifier = Modifier.weight(1f))
                Canvas(Modifier.size(18.dp)) {
                    val ink = Color(0xFF96999D)
                    val w = 1.8.dp.toPx()
                    drawLine(ink, Offset(size.width * .2f, size.height * .65f), Offset(size.width * .5f, size.height * .35f), w, StrokeCap.Round)
                    drawLine(ink, Offset(size.width * .5f, size.height * .35f), Offset(size.width * .8f, size.height * .65f), w, StrokeCap.Round)
                }
            }
        }
        Column(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState())) {
                RegionPickerRow("VPN", "Случайный регион", "Автоматический выбор", randomRegion,
                    modifier = if (randomRegion || entries.none { it.id == selectedLocation.id }) Modifier.focusRequester(initialFocus) else Modifier) {
                    onLocationSelected(SkryonRegionPreference.RANDOM_REGION_ID)
                }
                if (entries.isNotEmpty()) HorizontalDivider(color = Color(0xFFEDEDED))
                entries.forEachIndexed { index, location ->
                    val chosen = !randomRegion && location.id == selectedLocation.id
                    val country = regionPickerCountry(location)
                    val subtitle = when (location.availability) {
                        VpnRegionAvailability.AVAILABLE -> country
                        VpnRegionAvailability.UNAVAILABLE -> listOf(country, "Недоступен").filter { it.isNotBlank() }.joinToString(" · ")
                        VpnRegionAvailability.CHECKING -> listOf(country, "Проверяем доступность").filter { it.isNotBlank() }.joinToString(" · ")
                    }
                    RegionPickerRow(location.countryCodeLabel(), regionPickerCity(location), subtitle, chosen,
                        modifier = if (chosen) Modifier.focusRequester(initialFocus) else Modifier) {
                        onLocationSelected(location.id)
                    }
                    if (index != entries.lastIndex) HorizontalDivider(color = Color(0xFFEDEDED))
                }
        }
    }
    LaunchedEffect(isTv) {
        if (isTv) {
            delay(270)
            runCatching { initialFocus.requestFocus() }
        }
    }
}

private fun regionPickerCity(location: VpnLocationOption): String =
    if (location.title.contains(',')) location.title.substringBefore(',').trim() else location.cityLabel()

private fun regionPickerCountry(location: VpnLocationOption): String {
    val explicit = location.title.substringAfter(',', "").trim()
    if (explicit.isNotBlank()) return explicit
    val code = location.countryCodeLabel().let { if (it == "UK") "GB" else it }
    if (code.length != 2 || code == "EU") return ""
    return java.util.Locale("", code).getDisplayCountry(java.util.Locale.forLanguageTag("ru"))
        .takeUnless { it.equals(code, ignoreCase = true) }.orEmpty()
}

@Composable
private fun RegionPickerRow(
    code: String, city: String, country: String, chosen: Boolean,
    modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(12.dp)
    Row(modifier.fillMaxWidth().heightIn(min = 60.dp).clip(shape).tvRemoteHighlight(shape)
        .semantics { selected = chosen }.clickable(interactionSource = remember { MutableInteractionSource() }, indication = null) { onClick() }
        .padding(horizontal = 4.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        FlagMark(code, Modifier.width(30.dp).height(24.dp))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(text = city, style = MaterialTheme.typography.titleMedium, color = AppUiColors.TextPrimary,
                fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (country.isNotBlank()) {
                Spacer(Modifier.height(2.dp))
                Text(text = country, style = MaterialTheme.typography.bodySmall, color = AppUiColors.TextSecondary,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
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
    val context = LocalContext.current
    val isTv = remember(context) { isSkryonTelevision(context) }
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        if (countryFlagEmoji(code) == "🌐") {
            Canvas(Modifier.size(18.dp)) {
                val r = size.minDimension * 0.43f
                val stroke = Stroke(width = size.minDimension * 0.075f, cap = StrokeCap.Round)
                val ink = AppUiColors.TextPrimary
                drawCircle(ink, radius = r, style = stroke)
                drawOval(
                    color = ink,
                    topLeft = Offset(center.x - r * 0.45f, center.y - r),
                    size = Size(r * 0.9f, r * 2f),
                    style = stroke,
                )
                drawLine(ink, Offset(center.x - r, center.y), Offset(center.x + r, center.y),
                    strokeWidth = stroke.width, cap = StrokeCap.Round)
            }
        } else {
            Text(
                text = if (code == "VPN") "🌐" else countryFlagEmoji(code),
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
            )
        }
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
                    else -> "После потери сети и при разрешённом автозапуске"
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
    val context = LocalContext.current
    val isTv = remember(context) { isSkryonTelevision(context) }
    val tint = if (selected) AppUiColors.TextPrimary else AppUiColors.TextSecondary
    val background = if (selected) {
        if (isTv) Color(0xFFE5EFE8) else AppUiColors.SelectedSurface
    } else Color.Transparent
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
            fontWeight = when {
                selected && isTv -> FontWeight.SemiBold
                selected -> FontWeight.Medium
                else -> FontWeight.Normal
            },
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
        if (autoConnectEnabled) {
            val vpnSettings = remember(context) {
                android.content.Intent(android.provider.Settings.ACTION_VPN_SETTINGS)
                    .resolveActivity(context.packageManager) != null
            }
            if (!vpnSettings) {
                var settingsMessage by remember { mutableStateOf("") }
                Text(
                    "Если прошивка ограничивает автозапуск, разрешите фоновую работу Skryon в настройках ТВ.",
                    style = MaterialTheme.typography.bodySmall,
                    color = AppUiColors.TextSecondary,
                )
                TextButton(
                    onClick = {
                        val intent = android.content.Intent(
                            android.provider.Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                            android.net.Uri.parse("package:" + context.packageName),
                        )
                        settingsMessage = if (runCatching { context.startActivity(intent) }.isSuccess) "" else
                            "Откройте настройки приложений телевизора вручную."
                    },
                    modifier = Modifier.tvRemoteHighlight(RoundedCornerShape(12.dp)),
                ) { Text("Настройки приложения") }
                if (settingsMessage.isNotEmpty()) {
                    Text(settingsMessage, style = MaterialTheme.typography.bodySmall,
                        color = AppUiColors.TextSecondary)
                }
            }
        }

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
        SettingsEntryField(
            value = code,
            onValueChange = {
                code = sanitizeSkryonActivationCode(it)
                statusText = ""
            },
            enabled = !isLoading,
            label = "Новый код",
            sanitize = ::sanitizeSkryonActivationCode,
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

/** TV navigation focus is intentionally not text-input focus. Only a deliberate
 * click/DPAD_CENTER opens an editor. The settings page keeps its scroll position.
 */
@Composable
private fun SettingsEntryField(
    value: String,
    onValueChange: (String) -> Unit,
    label: String,
    enabled: Boolean = true,
    placeholder: String = "",
    shape: androidx.compose.ui.graphics.Shape = androidx.compose.material3.OutlinedTextFieldDefaults.shape,
    sanitize: (String) -> String = { it },
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
) {
    val context = LocalContext.current
    val isTv = remember(context) { isSkryonTelevision(context) }
    if (!isTv) {
        OutlinedTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier.fillMaxWidth().tvRemoteHighlight(RoundedCornerShape(12.dp)),
            enabled = enabled,
            singleLine = true,
            label = { Text(label) },
            placeholder = if (placeholder.isNotEmpty()) ({ Text(placeholder) }) else null,
            shape = shape,
            keyboardOptions = keyboardOptions,
        )
        return
    }

    var editing by remember { mutableStateOf(false) }
    val fieldShape = RoundedCornerShape(12.dp)
    // Plain clickable control, never an EditText or text-input session.
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 60.dp)
            .border(1.dp, AppUiColors.Border, fieldShape)
            .tvRemoteHighlight(fieldShape)
            .clickable(enabled = enabled) { editing = true }
            .padding(horizontal = 14.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.Center,
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = AppUiColors.TextSecondary)
        Spacer(Modifier.height(3.dp))
        Text(
            text = value.ifBlank { placeholder.ifBlank { "Нажмите OK для ввода" } },
            style = MaterialTheme.typography.bodyLarge,
            color = if (value.isBlank()) AppUiColors.TextSecondary else AppUiColors.TextPrimary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }

    if (editing) {
        var draft by remember { mutableStateOf(value) }
        val editorFocus = remember { FocusRequester() }
        val keyboard = LocalSoftwareKeyboardController.current
        val commit = {
            keyboard?.hide()
            onValueChange(sanitize(draft))
            editing = false
        }
        val cancel = {
            keyboard?.hide()
            editing = false
        }
        AlertDialog(
            onDismissRequest = cancel,
            containerColor = Color.White,
            title = { Text(label, color = AppUiColors.TextPrimary) },
            text = {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = sanitize(it) },
                    modifier = Modifier.fillMaxWidth().focusRequester(editorFocus),
                    singleLine = true,
                    placeholder = if (placeholder.isNotEmpty()) ({ Text(placeholder) }) else null,
                    keyboardOptions = keyboardOptions.copy(imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { commit() }),
                    shape = fieldShape,
                )
                LaunchedEffect(Unit) {
                    editorFocus.requestFocus()
                    delay(150L)
                    keyboard?.show()
                }
            },
            confirmButton = {
                TextButton(onClick = commit, modifier = Modifier.tvRemoteHighlight()) {
                    Text("Готово", color = AppUiColors.TextPrimary)
                }
            },
            dismissButton = {
                TextButton(onClick = cancel, modifier = Modifier.tvRemoteHighlight()) {
                    Text("Отмена", color = AppUiColors.TextSecondary)
                }
            },
        )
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
        SettingsEntryField(
            value = dnsValue,
            onValueChange = onDnsChange,
            label = "DNS сервер",
            placeholder = "1.1.1.1,8.8.8.8",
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
                // Same 18x18 path geometry as the Windows Advanced tab.
                val knobX = floatArrayOf(6f, 12f, 8f)
                repeat(3) { index ->
                    val y = 5f + index * 5f
                    val lineWidth = minSide * (1.4f / 18f)
                    drawLine(tint, Offset(sw * 2f / 18f, sh * y / 18f),
                        Offset(sw * 16f / 18f, sh * y / 18f),
                        strokeWidth = lineWidth, cap = StrokeCap.Round)
                    drawLine(tint, Offset(sw * knobX[index] / 18f, sh * (y - 2f) / 18f),
                        Offset(sw * knobX[index] / 18f, sh * (y + 2f) / 18f),
                        strokeWidth = lineWidth, cap = StrokeCap.Round)
                }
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
