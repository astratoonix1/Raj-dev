package com.example.ui.components

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.example.R
import com.example.ui.LiveConnectionState
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import kotlin.math.min

private const val PORTRAIT_ASSET_URL = "file:///android_asset/ascii_portrait/index.html"

/**
 * Displays Raj Dev's talking ASCII portrait inside a sleek, glowing studio frame.
 * Zero visible numbers, controls, or URLs — mouth openness and aura are driven strictly
 * by real-time AI speech loudness while idle eyes blink and look around naturally.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun AsciiPortraitFrame(
    liveState: LiveConnectionState,
    isSpeakingOutput: Boolean,
    outputAudioLevel: Float,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var pageLoaded by remember { mutableStateOf(false) }

    // Pre-encode bundled portrait drawable into a compact data URL once
    val portraitDataUrl = remember(context) {
        try {
            val opts = BitmapFactory.Options().apply {
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val raw = BitmapFactory.decodeResource(context.resources, R.drawable.img_rajdev_photo, opts)
            if (raw != null) {
                val maxSide = 640
                val scale = min(1f, maxSide.toFloat() / maxOf(raw.width, raw.height).toFloat())
                val scaled = if (scale < 1f) {
                    Bitmap.createScaledBitmap(
                        raw,
                        (raw.width * scale).toInt().coerceAtLeast(1),
                        (raw.height * scale).toInt().coerceAtLeast(1),
                        true
                    )
                } else raw
                val out = ByteArrayOutputStream()
                scaled.compress(Bitmap.CompressFormat.JPEG, 82, out)
                if (scaled !== raw) scaled.recycle()
                raw.recycle()
                "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
            } else {
                ""
            }
        } catch (_: Exception) {
            ""
        }
    }

    val smoothedLevel by animateFloatAsState(
        targetValue = if (isSpeakingOutput) outputAudioLevel.coerceIn(0f, 1f) else 0f,
        animationSpec = tween(durationMillis = 65),
        label = "portrait_voice_level"
    )

    val mouthLevelFloat = if (isSpeakingOutput) {
        (outputAudioLevel.coerceIn(0f, 1f) * 5.6f).coerceIn(0f, 5f)
    } else {
        0f
    }

    val transition = rememberInfiniteTransition(label = "portrait_frame_glow")
    val pulse by transition.animateFloat(
        initialValue = 0.35f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (isSpeakingOutput) 550 else 1800,
                easing = FastOutSlowInEasing
            ),
            repeatMode = RepeatMode.Reverse
        ),
        label = "frame_pulse"
    )

    // Inject portrait photo once WebView finishes loading the pure offline ASCII engine
    LaunchedEffect(pageLoaded, portraitDataUrl) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (pageLoaded && portraitDataUrl.isNotBlank()) {
            val quoted = JSONObject.quote(portraitDataUrl)
            wv.evaluateJavascript("window.loadPortraitImage && window.loadPortraitImage($quoted);", null)
        }
    }

    // Drive speaking aura & mouth openness invisibly from live audio RMS
    LaunchedEffect(pageLoaded, isSpeakingOutput, mouthLevelFloat) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (!pageLoaded) return@LaunchedEffect
        val speakingLiteral = if (isSpeakingOutput) "true" else "false"
        val roundedMouth = (mouthLevelFloat * 100f).toInt() / 100f
        wv.evaluateJavascript(
            "window.setSpeakingState && window.setSpeakingState($speakingLiteral);" +
                "window.setMouth && window.setMouth($roundedMouth);",
            null
        )
    }

    DisposableEffect(Unit) {
        onDispose {
            webViewRef?.apply {
                stopLoading()
                destroy()
            }
            webViewRef = null
        }
    }

    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val errorColor = MaterialTheme.colorScheme.error

    val frameAccentStart = when {
        isSpeakingOutput -> secondaryColor
        liveState == LiveConnectionState.LIVE_LISTENING -> tertiaryColor
        liveState == LiveConnectionState.MUTED -> errorColor
        else -> primaryColor
    }
    val frameAccentEnd = when {
        isSpeakingOutput -> primaryColor
        liveState == LiveConnectionState.CONNECTING -> secondaryColor
        else -> secondaryColor
    }
    val frameShape = RoundedCornerShape(30.dp)
    val glowAlpha = (0.35f + 0.35f * pulse + smoothedLevel * 0.3f).coerceIn(0.25f, 1f)

    Box(
        modifier = modifier
            .shadow(
                elevation = if (isSpeakingOutput) 22.dp else 12.dp,
                shape = frameShape,
                ambientColor = frameAccentStart.copy(alpha = 0.5f),
                spotColor = frameAccentStart.copy(alpha = 0.65f)
            )
            .clip(frameShape)
            .background(Color(0xFF06070A))
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(
                    when {
                        liveState == LiveConnectionState.LIVE_SPEAKING -> R.string.action_interrupt_speak
                        liveState == LiveConnectionState.IDLE -> R.string.action_start_live
                        else -> R.string.action_end_live
                    }
                ),
                onClick = onClick
            )
            .testTag("talking_ascii_portrait_frame")
    ) {
        AndroidView(
            factory = { ctx ->
                WebView(ctx).apply {
                    setBackgroundColor(android.graphics.Color.parseColor("#06070A"))
                    settings.javaScriptEnabled = true
                    settings.domStorageEnabled = false
                    settings.allowFileAccess = true
                    @Suppress("DEPRECATION")
                    settings.allowFileAccessFromFileURLs = false
                    @Suppress("DEPRECATION")
                    settings.allowUniversalAccessFromFileURLs = false
                    settings.allowContentAccess = false
                    settings.javaScriptCanOpenWindowsAutomatically = false
                    settings.setSupportZoom(false)

                    // Forward taps cleanly to the Compose frame so the user can tap to talk/interrupt
                    setOnTouchListener { _, _ -> false }
                    isClickable = false
                    isFocusable = false
                    isFocusableInTouchMode = false

                    webViewClient = object : WebViewClient() {
                        override fun shouldOverrideUrlLoading(
                            view: WebView?,
                            request: WebResourceRequest?
                        ): Boolean {
                            val url = request?.url?.toString().orEmpty()
                            return url != PORTRAIT_ASSET_URL
                        }

                        override fun onPageFinished(view: WebView?, url: String?) {
                            super.onPageFinished(view, url)
                            pageLoaded = true
                        }
                    }

                    loadUrl(PORTRAIT_ASSET_URL)
                    webViewRef = this
                }
            },
            modifier = Modifier
                .fillMaxSize()
                .padding(3.dp)
                .clip(RoundedCornerShape(27.dp))
        )

        // Polished glass rim + pulsing dual-tone studio border + crisp corner brackets
        Canvas(modifier = Modifier.fillMaxSize()) {
            val minDim = min(size.width, size.height)
            val isCompact = minDim < 140.dp.toPx()
            val strokeW = (if (isSpeakingOutput) 2.6.dp else 1.6.dp).toPx()
            val radius = min(29.dp.toPx(), minDim * 0.22f)

            drawRoundRect(
                brush = Brush.linearGradient(
                    colors = listOf(
                        frameAccentStart.copy(alpha = glowAlpha),
                        frameAccentEnd.copy(alpha = glowAlpha * 0.72f),
                        frameAccentStart.copy(alpha = glowAlpha * 0.9f)
                    )
                ),
                cornerRadius = CornerRadius(radius, radius),
                style = Stroke(width = strokeW)
            )

            // Subtle inner dark vignette edge so portrait melts into the frame cleanly
            drawRoundRect(
                color = Color.Black.copy(alpha = 0.25f),
                cornerRadius = CornerRadius((radius - 2.dp.toPx()).coerceAtLeast(2f), (radius - 2.dp.toPx()).coerceAtLeast(2f)),
                style = Stroke(width = if (isCompact) 3.dp.toPx() else 6.dp.toPx())
            )

            // Sleek corner studio brackets
            val bracketLen = min(22.dp.toPx(), minDim * 0.16f)
            val inset = if (isCompact) 6.dp.toPx() else 12.dp.toPx()
            val bracketColor = frameAccentStart.copy(alpha = (0.65f + 0.35f * pulse).coerceAtMost(1f))
            val bStroke = if (isCompact) 1.8.dp.toPx() else 2.6.dp.toPx()

            // Top-Left
            drawLine(bracketColor, Offset(inset, inset + bracketLen), Offset(inset, inset), bStroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(inset, inset), Offset(inset + bracketLen, inset), bStroke, StrokeCap.Round)
            // Top-Right
            drawLine(bracketColor, Offset(size.width - inset - bracketLen, inset), Offset(size.width - inset, inset), bStroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(size.width - inset, inset), Offset(size.width - inset, inset + bracketLen), bStroke, StrokeCap.Round)
            // Bottom-Left
            drawLine(bracketColor, Offset(inset, size.height - inset - bracketLen), Offset(inset, size.height - inset), bStroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(inset, size.height - inset), Offset(inset + bracketLen, size.height - inset), bStroke, StrokeCap.Round)
            // Bottom-Right
            drawLine(bracketColor, Offset(size.width - inset - bracketLen, size.height - inset), Offset(size.width - inset, size.height - inset), bStroke, StrokeCap.Round)
            drawLine(bracketColor, Offset(size.width - inset, size.height - inset), Offset(size.width - inset, size.height - inset - bracketLen), bStroke, StrokeCap.Round)
        }
    }
}
