package com.v2ray.ang.ui.premium

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.handler.RegionalPolicyMode
import com.v2ray.ang.ui.premium.vpn.TvCrispText as Text
import com.v2ray.ang.ui.premium.vpn.animatedTvFocusBorder
import com.v2ray.ang.ui.premium.vpn.animatedTvFocusColor
import com.v2ray.ang.ui.premium.vpn.tvRemoteHighlight

private val SetupInk = Color(0xFF111319)
private val SetupMuted = Color(0xFF51565B)
private val SetupGreen = Color(0xFF176B43)
private val SetupLine = Color(0xFFD1D3D2)

@Composable
internal fun TvRegionalPolicySetup(
    selectedMode: RegionalPolicyMode?,
    saving: Boolean,
    error: String,
    onSelect: (RegionalPolicyMode) -> Unit,
    onContinue: () -> Unit,
) {
    val first = remember { FocusRequester() }
    BoxWithConstraints(Modifier.fillMaxSize().background(Color(0xFFEFEFEF)).navigationBarsPadding()) {
        val scale = minOf(maxWidth.value / 960f, maxHeight.value / 540f).coerceIn(0.65f, 1.5f)
        fun d(n: Int) = (n * scale).dp
        fun t(n: Int) = (n * scale).sp
        Column(
            Modifier.fillMaxSize().verticalScroll(rememberScrollState())
                .padding(start = d(44), end = d(40), top = d(28), bottom = d(38))
        ) {
            Text("Skryon", color = SetupInk, fontSize = t(26), lineHeight = t(32), fontWeight = FontWeight.Bold)
            Spacer(Modifier.height(d(24)))
            Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min), verticalAlignment = Alignment.Top) {
                Column(Modifier.weight(0.53f).padding(end = d(28))) {
                    Text("Настройка режима", color = SetupInk, fontSize = t(30), lineHeight = t(37), fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(d(10)))
                    Text("Активация завершена. Выберите территорию использования VPN.", color = SetupMuted,
                        fontSize = t(17), lineHeight = t(23))
                    Spacer(Modifier.height(d(16)))
                    SetupChoice(
                        title = "Международный",
                        description = "Для использования за пределами России",
                        selected = selectedMode == RegionalPolicyMode.International,
                        enabled = !saving, scale = scale,
                        modifier = Modifier.focusRequester(first),
                        onClick = { onSelect(RegionalPolicyMode.International) },
                    )
                    Spacer(Modifier.height(d(12)))
                    SetupChoice(
                        title = "Российская Федерация",
                        description = "Для использования в России.\nДоступ к заблокированным ресурсам ограничен.",
                        selected = selectedMode == RegionalPolicyMode.Russia,
                        enabled = !saving, scale = scale,
                        onClick = { onSelect(RegionalPolicyMode.Russia) },
                    )
                    Spacer(Modifier.height(d(12)))
                    var focused by remember { mutableStateOf(false) }
                    val shape = RoundedCornerShape(d(10))
                    Button(
                        onClick = onContinue,
                        enabled = selectedMode != null && !saving,
                        modifier = Modifier.fillMaxWidth().height(d(48))
                            .onFocusChanged { focused = it.isFocused }
                            .tvRemoteHighlight(shape, drawBorder = false),
                        shape = shape,
                        border = if (focused) androidx.compose.foundation.BorderStroke(d(2), Color(0xFF258451)) else null,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = SetupInk, contentColor = Color.White,
                            disabledContainerColor = Color(0xFFD5D7D6),
                            disabledContentColor = SetupMuted,
                        ),
                        contentPadding = PaddingValues(horizontal = d(20)),
                    ) {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            if (saving) {
                                CircularProgressIndicator(
                                    Modifier.align(Alignment.CenterStart).size(d(18)),
                                    strokeWidth = d(2), color = SetupMuted,
                                )
                            }
                            Text(
                                text = when {
                                    saving -> "Сохраняем…"
                                    selectedMode == null -> "Выберите режим"
                                    else -> "Продолжить"
                                },
                                modifier = Modifier.fillMaxWidth().padding(horizontal = d(26)),
                                fontSize = t(17), lineHeight = t(21),
                                fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center,
                            )
                            if (!saving) {
                                val arrowColor = if (selectedMode == null) SetupMuted else Color.White
                                Canvas(Modifier.align(Alignment.CenterEnd).size(d(18))) {
                                    val stroke = size.minDimension * .10f
                                    val a = Offset(size.width * .35f, size.height * .18f)
                                    val b = Offset(size.width * .68f, size.height * .5f)
                                    val c = Offset(size.width * .35f, size.height * .82f)
                                    drawLine(arrowColor, a, b, stroke, StrokeCap.Round)
                                    drawLine(arrowColor, b, c, stroke, StrokeCap.Round)
                                }
                            }
                        }
                    }
                    if (error.isNotBlank()) {
                        Spacer(Modifier.height(d(8)))
                        Text(error, color = Color(0xFFB42318), fontSize = t(14), lineHeight = t(19))
                    }
                }
                Box(Modifier.width(d(1)).fillMaxHeight().background(SetupLine))
                Column(Modifier.weight(0.47f).padding(start = d(28), top = d(4))) {
                    Text("Что важно знать", color = SetupInk, fontSize = t(22), lineHeight = t(29), fontWeight = FontWeight.Bold)
                    Spacer(Modifier.height(d(20)))
                    Text("Выбранный режим определяет правила работы VPN для текущей территории использования.",
                        color = SetupInk, fontSize = t(17), lineHeight = t(24))
                    Spacer(Modifier.height(d(20)))
                    Box(Modifier.fillMaxWidth().height(d(1)).background(SetupLine))
                    Spacer(Modifier.height(d(20)))
                    Text("Если вы находитесь не в РФ, выберите «Международный». Позже политику можно переключить в разделе «Расширенные».",
                        color = SetupInk, fontSize = t(16), lineHeight = t(23))
                    Spacer(Modifier.height(d(20)))
                    Box(Modifier.fillMaxWidth().height(d(1)).background(SetupLine))
                    Spacer(Modifier.height(d(20)))
                    Text("Сервис не определяет, не проверяет и не сохраняет ваше местоположение.",
                        color = SetupMuted, fontSize = t(16), lineHeight = t(23))
                }
            }
        }
        LaunchedEffect(Unit) { first.requestFocus() }
    }
}

@Composable
private fun SetupChoice(
    title: String, description: String, selected: Boolean, enabled: Boolean,
    scale: Float, modifier: Modifier = Modifier, onClick: () -> Unit,
) {
    fun d(n: Int) = (n * scale).dp
    fun t(n: Int) = (n * scale).sp
    val shape = RoundedCornerShape(d(12))
    var focused by remember { mutableStateOf(false) }
    val focusColor = if (focused) Color(0xFF258451) else Color(0xFFC9CECB)
    Row(
        modifier.fillMaxWidth().heightIn(min = d(88)).clip(shape)
            .background(Color.White)
            .border(if (focused) d(2) else d(1),
                focusColor, shape)
            .onFocusChanged { focused = it.isFocused }
            .tvRemoteHighlight(shape, drawBorder = false)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = d(18), vertical = d(14)),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Canvas(Modifier.size(d(25))) {
            val ink = if (selected) SetupGreen else Color(0xFF828985)
            drawCircle(ink.copy(alpha = if (enabled) 1f else .45f),
                radius = size.minDimension * .43f, style = Stroke(size.minDimension * .075f))
            if (selected) drawCircle(ink, radius = size.minDimension * .26f)
        }
        Spacer(Modifier.width(d(14)))
        Column(Modifier.weight(1f)) {
            Text(title, color = SetupInk, fontSize = t(19), lineHeight = t(24), fontWeight = FontWeight.SemiBold)
            Spacer(Modifier.height(d(5)))
            Text(description, color = SetupMuted, fontSize = t(15), lineHeight = t(20))
        }
    }
}