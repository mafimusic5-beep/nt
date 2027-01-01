package com.v2ray.ang.ui.premium.vpn

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.runtime.withFrameNanos

private enum class TvPage { Home, Servers, Advanced }
private val TvGreen = Color(0xFF277A55)
private val TvInk = Color(0xFF15221C)
private val TvPale = Color(0xFFEAF5EE)

/**
 * Android TV / Google TV UI. Uses the SAME VpnMainViewModel callbacks as the
 * phone UI; only the presentation and D-pad focus graph are different.
 * All actions are native Compose Buttons, so DPAD_CENTER/ENTER invokes
 * clicks and arrow keys perform spatial focus movement without a mouse.
 */
@Composable
internal fun TvVpnScreen(
    uiState: VpnMainUiState,
    locations: List<VpnLocationOption>,
    onLocationSelected: (String) -> Unit,
    onConnectClick: () -> Unit,
    onDisconnectClick: () -> Unit,
    advancedContent: @Composable () -> Unit,
) {
    var page by remember { mutableStateOf(TvPage.Home) }
    val homeFocus = remember { FocusRequester() }
    val serversFocus = remember { FocusRequester() }
    val advancedFocus = remember { FocusRequester() }
    val firstServerFocus = remember { FocusRequester() }
    val isDisconnected = uiState.connectionState == VpnConnectionState.Disconnected
    val realLocations = locations.filter {
        it.id.toLongOrNull() != null || it.importText.isNotBlank()
    }

    BackHandler(enabled = page != TvPage.Home) { page = TvPage.Home }

    LaunchedEffect(page, realLocations.size) {
        // A focus request before the next composition may target a vanished
        // button (e.g. after navigating back from the server list).
        withFrameNanos { }
        runCatching {
            when (page) {
                TvPage.Home -> homeFocus.requestFocus()
                TvPage.Servers ->
                    if (realLocations.isNotEmpty() && isDisconnected) firstServerFocus.requestFocus()
                    else serversFocus.requestFocus()
                TvPage.Advanced -> advancedFocus.requestFocus()
            }
        }
    }

    BoxWithConstraints(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFFF7FBF8)),
    ) {
        val roomy = maxHeight >= 540.dp
        val sidePadding = if (roomy) 58.dp else 28.dp
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = sidePadding, vertical = if (roomy) 30.dp else 18.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Skryon", fontSize = 31.sp, fontWeight = FontWeight.Bold, color = TvInk)
                    Spacer(Modifier.width(10.dp))
                    Text("VPN  ·  Android TV", fontSize = 16.sp, color = TvGreen)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TvActionButton(
                        label = "Главная",
                        onClick = { page = TvPage.Home },
                        selected = page == TvPage.Home,
                        requester = homeFocus,
                        minHeight = 52.dp,
                    )
                    TvActionButton(
                        label = "Серверы",
                        onClick = { page = TvPage.Servers },
                        selected = page == TvPage.Servers,
                        requester = serversFocus,
                        minHeight = 52.dp,
                    )
                    TvActionButton(
                        label = "Настройки",
                        onClick = { page = TvPage.Advanced },
                        selected = page == TvPage.Advanced,
                        requester = advancedFocus,
                        minHeight = 52.dp,
                    )
                }
            }

            Spacer(Modifier.height(if (roomy) 32.dp else 14.dp))
            when (page) {
                TvPage.Home -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        val heading = when (uiState.connectionState) {
                            VpnConnectionState.Disconnected -> "Защита выключена"
                            VpnConnectionState.Connecting -> "Отменить подключение"
                            VpnConnectionState.Connected -> "Защита включена"
                        }
                        Text(
                            text = heading,
                            fontSize = if (roomy) 46.sp else 36.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = TvInk,
                        )
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = if (uiState.timerVisible) uiState.formattedDuration
                                   else "Безопасное подключение к интернету",
                            fontSize = if (uiState.timerVisible) 28.sp else 18.sp,
                            color = TvGreen,
                        )
                        Spacer(Modifier.height(if (roomy) 32.dp else 18.dp))
                        Text(
                            text = "Сервер: " + uiState.selectedLocation.cityLabel(),
                            fontSize = 20.sp,
                            color = TvInk,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Spacer(Modifier.height(18.dp))
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TvActionButton(
                                label = when (uiState.connectionState) {
                                    VpnConnectionState.Connected -> "Отключить VPN"
                                    VpnConnectionState.Connecting -> "Подключаемся…"
                                    VpnConnectionState.Disconnected -> "Включить VPN"
                                },
                                onClick = {
                                    if (uiState.connectionState != VpnConnectionState.Disconnected)
                                        onDisconnectClick()
                                    else onConnectClick()
                                },
                                enabled = uiState.connectButtonEnabled,
                                primary = true,
                                minHeight = 72.dp,
                            )
                            TvActionButton(
                                label = "Выбрать сервер",
                                onClick = { page = TvPage.Servers },
                                enabled = isDisconnected,
                                minHeight = 72.dp,
                            )
                        }
                        if (uiState.locationsError.isNotBlank()) {
                            Spacer(Modifier.height(12.dp))
                            Text(uiState.locationsError, color = Color(0xFFB42318))
                        }
                    }
                }

                TvPage.Servers -> {
                    Text("Выбор сервера", fontSize = 30.sp, fontWeight = FontWeight.SemiBold, color = TvInk)
                    Spacer(Modifier.height(12.dp))
                    if (!isDisconnected) {
                        Text("Чтобы сменить сервер, сначала отключите VPN.", color = TvInk)
                    } else if (realLocations.isEmpty()) {
                        Text("Список серверов пока недоступен.", color = TvInk)
                    } else {
                        LazyColumn(
                            modifier = Modifier.weight(1f).fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                            contentPadding = PaddingValues(bottom = 24.dp),
                        ) {
                            itemsIndexed(realLocations) { index, location ->
                                TvActionButton(
                                    label = (if (location.id == uiState.selectedLocation.id) "✓  " else "") +
                                        location.cityLabel(),
                                    onClick = {
                                        onLocationSelected(location.title)
                                        page = TvPage.Home
                                    },
                                    modifier = Modifier.fillMaxWidth(),
                                    requester = if (index == 0) firstServerFocus else null,
                                    minHeight = 66.dp,
                                )
                            }
                        }
                    }
                }

                TvPage.Advanced -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f),
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Text("Дополнительные настройки", fontSize = 27.sp, color = TvInk)
                        Spacer(Modifier.height(12.dp))
                        // Keep the original settings (policy, devices, key,
                        // autostart and DNS) rather than silently removing them
                        // on television devices.
                        Column(modifier = Modifier.fillMaxWidth(0.82f).weight(1f)) {
                            advancedContent()
                        }
                    }
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                "Пульт: стрелки для выбора · OK для подтверждения · Назад для возврата",
                color = Color(0xFF688374),
                fontSize = 14.sp,
                modifier = Modifier.align(Alignment.CenterHorizontally),
            )
        }
    }
}

@Composable
private fun TvActionButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = false,
    selected: Boolean = false,
    requester: FocusRequester? = null,
    minHeight: Dp = 62.dp,
) {
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(16.dp)
    val base = if (primary || selected) TvGreen else TvPale
    val ink = if (primary || selected) Color.White else TvInk

    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier
            .then(if (requester != null) Modifier.focusRequester(requester) else Modifier)
            .onFocusChanged { focused = it.isFocused }
            .heightIn(min = minHeight),
        border = animatedTvFocusBorder(focused),
        shape = shape,
        colors = ButtonDefaults.buttonColors(
            containerColor = base,
            contentColor = ink,
            disabledContainerColor = Color(0xFFE0E5E2),
            disabledContentColor = Color(0xFF849188),
        ),
        contentPadding = PaddingValues(horizontal = 24.dp, vertical = 12.dp),
    ) {
        Text(label, fontSize = 19.sp, fontWeight = FontWeight.Medium, maxLines = 1)
    }
}
