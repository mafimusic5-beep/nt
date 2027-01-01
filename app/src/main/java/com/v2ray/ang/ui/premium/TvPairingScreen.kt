package com.v2ray.ang.ui.premium

import android.os.SystemClock
import android.util.Base64
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import com.v2ray.ang.ui.premium.vpn.animatedTvFocusBorder
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.v2ray.ang.BuildConfig
import com.v2ray.ang.R
import com.v2ray.ang.ui.premium.vpn.TvCrispText as Text
import com.v2ray.ang.ui.premium.vpn.tvRemoteHighlight
import com.v2ray.ang.util.QRCodeDecoder
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.spec.MGF1ParameterSpec
import java.util.concurrent.TimeUnit
import javax.crypto.Cipher
import javax.crypto.spec.OAEPParameterSpec
import javax.crypto.spec.PSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject

private val pairingHttp by lazy {
    OkHttpClient.Builder()
        .connectTimeout(8, TimeUnit.SECONDS)
        .callTimeout(12, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .followRedirects(false)
        .followSslRedirects(false)
        .build()
}

private suspend fun pairingRequest(action: String, payload: JSONObject): JSONObject =
    withContext(Dispatchers.IO) {
        val request = Request.Builder()
            .url(BuildConfig.EMERY_API_BASE_URL.trimEnd('/') + "/api/tv-pair/" + action)
            .post(payload.toString().toRequestBody("application/json".toMediaType()))
            .header("Cache-Control", "no-store")
            .build()
        pairingHttp.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IOException("pairing HTTP ${response.code}")
            JSONObject(response.body?.string().orEmpty())
        }
    }

private val TvPairBackground = Color(0xFFEFEFEF)
private val TvPairTone = androidx.compose.ui.graphics.ColorFilter.colorMatrix(
    androidx.compose.ui.graphics.ColorMatrix(floatArrayOf(
        239f / 255f, 0f, 0f, 0f, 0f,
        0f, 239f / 255f, 0f, 0f, 0f,
        0f, 0f, 239f / 255f, 0f, 0f,
        0f, 0f, 0f, 1f, 0f,
    ))
)

@Composable
internal fun TvPairingScreen(
    onActivated: suspend (String) -> SkryonActivationResult,
) {
    var attempt by remember { mutableIntStateOf(0) }
    var qrDeadline by remember { mutableLongStateOf(0L) }
    var qr by remember { mutableStateOf<ImageBitmap?>(null) }
    var status by remember { mutableStateOf("Создаём защищённый QR-код…") }
    var retry by remember { mutableStateOf(false) }
    var retryFocused by remember { mutableStateOf(false) }
    var remainingSeconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(qrDeadline) {
        remainingSeconds = 0
        if (qrDeadline > 0L) {
            while (true) {
                val left = (qrDeadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)
                remainingSeconds = ((left + 999L) / 1000L).toInt()
                if (left == 0L) {
                    qr = null
                    break
                }
                delay(minOf(left, 250L))
            }
        }
    }

    val context = androidx.compose.ui.platform.LocalContext.current
    val preview = BuildConfig.DEBUG && (context as? android.app.Activity)
        ?.intent?.getBooleanExtra("skryon_tv_design_preview", false) == true

    LaunchedEffect(attempt, preview) {
        if (preview) {
            val sample = java.util.UUID.randomUUID().toString()
            qr = QRCodeDecoder.createHybridQRCode("https://skryon.ru/#preview-" + sample, 512)?.asImageBitmap()
            qrDeadline = SystemClock.elapsedRealtime() + 300_000L
            status = "Макет: авторизация не активна"
            retry = false
            delay(300_000L)
            attempt++
            return@LaunchedEffect
        }
        qrDeadline = 0L
        qr = null
        retry = false
        status = "Создаём защищённый QR-код…"
        try {
            val keys = withContext(Dispatchers.IO) {
                KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
            }
            val requestedAt = SystemClock.elapsedRealtime()
            val created = pairingRequest("start", JSONObject().put(
                "public_key", Base64.encodeToString(keys.public.encoded, Base64.NO_WRAP)
            ))
            val approveToken = created.getString("approve_token")
            val pollToken = created.getString("poll_token")
            val seconds = created.getInt("expires_in").coerceIn(1, 300)
            val url = BuildConfig.EMERY_API_BASE_URL.trimEnd('/') + "/api/tv-pair/confirm#" + approveToken
            qr = withContext(Dispatchers.Default) {
                QRCodeDecoder.createHybridQRCode(url, 512)?.asImageBitmap()
            } ?: throw IOException("QR creation failed")
            val deadline = requestedAt + seconds * 1000L
            qrDeadline = deadline
            status = "Отсканируйте QR-код камерой смартфона"
            while (true) {
                delay(minOf(3000L, (deadline - SystemClock.elapsedRealtime()).coerceAtLeast(0L)))
                val response = try {
                    pairingRequest("poll", JSONObject().put("token", pollToken))
                } catch (e: CancellationException) {
                    throw e
                } catch (_: IOException) {
                    if (SystemClock.elapsedRealtime() >= deadline) break
                    status = "Проверяем соединение…"
                    continue
                }
                when (response.optString("state")) {
                    "pending" -> {
                        if (SystemClock.elapsedRealtime() >= deadline) break
                        status = "Отсканируйте QR-код камерой смартфона"
                    }
                    "approved" -> {
                        qrDeadline = 0L
                        qr = null
                        status = "Проверяем подписку…"
                        val raw = withContext(Dispatchers.Default) {
                            val cipher = Cipher.getInstance("RSA/ECB/OAEPPadding")
                            cipher.init(Cipher.DECRYPT_MODE, keys.private, OAEPParameterSpec(
                                "SHA-256", "MGF1", MGF1ParameterSpec.SHA256, PSource.PSpecified.DEFAULT
                            ))
                            String(cipher.doFinal(Base64.decode(response.getString("ciphertext"), Base64.DEFAULT)), Charsets.UTF_8)
                        }
                        val code = sanitizeSkryonActivationCode(raw)
                        if (code.length != SKRYON_ACTIVATION_CODE_LENGTH) throw IOException("Invalid activation code")
                        val result = onActivated(code)
                        if (!result.ok) {
                            status = result.error.ifBlank { "Не удалось активировать подписку" }
                            retry = true
                        }
                        return@LaunchedEffect
                    }
                    "expired" -> break
                    else -> throw IOException("Unexpected pairing state")
                }
            }
            qr = null
            qrDeadline = 0L
            status = "Обновляем QR-код…"
            retry = false
            attempt++
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            qr = null
            status = "QR-вход временно недоступен. Попробуйте ещё раз."
            retry = true
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().background(TvPairBackground)) {
        val scale = minOf(maxWidth.value / 960f, maxHeight.value / 540f)
        val width = maxWidth
        val height = maxHeight
        val qrSize = (280f * scale).dp
        val retryFocus = remember { androidx.compose.ui.focus.FocusRequester() }

        Image(
            painterResource(R.drawable.skryon_panther_tv_reclining),
            null,
            Modifier.align(Alignment.CenterEnd).width(width * 0.5f).height(height),
            colorFilter = TvPairTone,
            contentScale = ContentScale.Fit,
        )
        Box(
            Modifier.align(Alignment.CenterEnd)
                .offset(x = -(width * 0.5f - (18f * scale).dp))
                .width((36f * scale).dp)
                .fillMaxHeight()
                .background(
                    androidx.compose.ui.graphics.Brush.horizontalGradient(
                        0f to TvPairBackground,
                        0.5f to TvPairBackground,
                        1f to Color.Transparent,
                    )
                )
        )
        Text(
            text = "Skryon",
            modifier = Modifier.align(Alignment.TopStart).padding(start = (28f * scale).dp, top = (12f * scale).dp),
            fontSize = (43f * scale).sp,
            fontWeight = FontWeight.Bold,
            color = Color.Black,
        )
        Column(
            modifier = Modifier.align(Alignment.CenterStart)
                .width(width * 0.52f)
                .padding(top = (36f * scale).dp, start = (24f * scale).dp, end = (24f * scale).dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = "Начнём?",
                fontSize = (42f * scale).sp,
                fontWeight = FontWeight.SemiBold,
                color = Color(0xFF111319),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height((6f * scale).dp))
            Text(
                text = "Отсканируйте QR-код смартфоном",
                fontSize = (17f * scale).sp,
                color = Color(0xFF64666A),
                textAlign = TextAlign.Center,
            )
            Spacer(Modifier.height((4f * scale).dp))
            Box(Modifier.size(qrSize), contentAlignment = Alignment.Center) {
                if (qr != null) {
                    qr?.let { bitmap ->
                        Image(
                            bitmap = bitmap,
                            contentDescription = "QR-код для входа в Skryon",
                            modifier = Modifier.fillMaxSize(),
                            contentScale = ContentScale.Fit,
                            colorFilter = TvPairTone,
                            filterQuality = androidx.compose.ui.graphics.FilterQuality.None,
                        )
                    }
                } else if (retry) {
                    Column(Modifier.padding(12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(text = status, color = Color(0xFF666B73), fontSize = (16f * scale).sp, textAlign = TextAlign.Center)
                        Spacer(Modifier.height(12.dp))
                        Button(
                            onClick = { attempt++ },
                            modifier = Modifier.focusRequester(retryFocus).onFocusChanged { retryFocused = it.isFocused }.tvRemoteHighlight(drawBorder = false),
                            border = animatedTvFocusBorder(retryFocused),
                            colors = ButtonDefaults.buttonColors(containerColor = Color.Black, contentColor = Color.White),
                        ) {
                            Text(text = "Обновить QR")
                        }
                        LaunchedEffect(Unit) { retryFocus.requestFocus() }
                    }
                } else {
                    androidx.compose.material3.CircularProgressIndicator(color = Color.Black, modifier = Modifier.size(36.dp))
                }
            }
            Box(Modifier.height((48f * scale).dp), contentAlignment = Alignment.Center) {
                if (qr != null) {
                    val time = "%02d:%02d".format(java.util.Locale.ROOT, remainingSeconds / 60, remainingSeconds % 60)
                    Row(
                        modifier = Modifier.offset(y = (-20f * scale).dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy((9f * scale).dp),
                    ) {
                        Text(
                            text = "Обновление через",
                            color = Color(0xFF64666A),
                            fontSize = (16f * scale).sp,
                        )
                        Text(
                            text = time,
                            color = Color(0xFF176B43),
                            fontSize = (21f * scale).sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                } else if (!retry) {
                    Text(text = status, color = Color(0xFF64666A), fontSize = (16f * scale).sp, textAlign = TextAlign.Center)
                }
            }
        }
    }
}
