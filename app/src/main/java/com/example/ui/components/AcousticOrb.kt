package com.example.ui.components

import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.ui.LiveConnectionState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

@Composable
fun AcousticOrb(
    liveState: LiveConnectionState,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    size: Dp = 188.dp,
    audioLevel: Float = 0f
) {
    val primaryColor = MaterialTheme.colorScheme.primary
    val secondaryColor = MaterialTheme.colorScheme.secondary
    val tertiaryColor = MaterialTheme.colorScheme.tertiary
    val errorColor = MaterialTheme.colorScheme.error

    val smoothedLevel by androidx.compose.animation.core.animateFloatAsState(
        targetValue = audioLevel.coerceIn(0f, 1f),
        animationSpec = tween(durationMillis = 90),
        label = "orb_audio_level"
    )

    val transition = rememberInfiniteTransition(label = "acoustic_orb_motion")

    val pulseDuration = when (liveState) {
        LiveConnectionState.LIVE_SPEAKING -> 650
        LiveConnectionState.LIVE_LISTENING -> 1200
        LiveConnectionState.CONNECTING -> 850
        LiveConnectionState.MUTED -> 2600
        LiveConnectionState.IDLE -> 2400
    }

    val pulse by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = pulseDuration, easing = FastOutSlowInEasing),
            repeatMode = RepeatMode.Reverse
        ),
        label = "orb_pulse"
    )

    val sweepAngle by transition.animateFloat(
        initialValue = 0f,
        targetValue = 360f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = if (liveState == LiveConnectionState.LIVE_SPEAKING) 3200 else 9000,
                easing = LinearEasing
            ),
            repeatMode = RepeatMode.Restart
        ),
        label = "orb_rotation"
    )

    val ringPrimary = when (liveState) {
        LiveConnectionState.IDLE -> primaryColor
        LiveConnectionState.CONNECTING -> secondaryColor
        LiveConnectionState.LIVE_LISTENING -> primaryColor
        LiveConnectionState.LIVE_SPEAKING -> secondaryColor
        LiveConnectionState.MUTED -> errorColor
    }

    val ringSecondary = when (liveState) {
        LiveConnectionState.LIVE_LISTENING -> tertiaryColor
        LiveConnectionState.LIVE_SPEAKING -> primaryColor
        else -> secondaryColor
    }

    val isActive = liveState != LiveConnectionState.IDLE

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .clickable(
                role = Role.Button,
                onClickLabel = stringResource(
                    when (liveState) {
                        LiveConnectionState.LIVE_SPEAKING -> R.string.action_interrupt_speak
                        LiveConnectionState.IDLE -> R.string.action_start_live
                        else -> R.string.action_end_live
                    }
                ),
                onClick = onClick
            )
            .testTag("live_acoustic_orb")
    ) {
        Canvas(modifier = Modifier.fillMaxSize()) {
            val minDim = this.size.minDimension
            val center = Offset(this.size.width / 2f, this.size.height / 2f)
            val maxRadius = minDim / 2f
            val dynamicEnergy = if (isActive && liveState != LiveConnectionState.MUTED) {
                (pulse * 0.45f + smoothedLevel * 0.85f).coerceIn(0f, 1.15f)
            } else {
                pulse * 0.35f
            }

            // Ambient radial glow behind the orb
            drawCircle(
                brush = Brush.radialGradient(
                    colors = listOf(
                        ringPrimary.copy(alpha = if (isActive) (0.30f + 0.22f * dynamicEnergy).coerceAtMost(0.62f) else 0.16f),
                        ringSecondary.copy(alpha = if (isActive) 0.14f else 0.05f),
                        Color.Transparent
                    ),
                    center = center,
                    radius = maxRadius
                ),
                radius = maxRadius,
                center = center
            )

            // Outer pulsing acoustic wave ring driven by real speech RMS
            val outerWaveRadius = maxRadius * (0.74f + 0.18f * dynamicEnergy)
            drawCircle(
                color = ringPrimary.copy(alpha = if (isActive) (0.58f - 0.24f * pulse).coerceAtLeast(0.2f) else 0.22f),
                radius = outerWaveRadius,
                center = center,
                style = Stroke(width = if (isActive) 3.dp.toPx() else 1.5.dp.toPx())
            )

            // Rotating dual-tone harmonic arc
            rotate(degrees = sweepAngle, pivot = center) {
                val arcRadius = maxRadius * 0.68f
                drawCircle(
                    brush = Brush.sweepGradient(
                        colors = listOf(
                            ringPrimary.copy(alpha = 0.92f),
                            ringSecondary.copy(alpha = 0.85f),
                            Color.Transparent,
                            ringPrimary.copy(alpha = 0.92f)
                        ),
                        center = center
                    ),
                    radius = arcRadius,
                    center = center,
                    style = Stroke(width = 3.5.dp.toPx(), cap = StrokeCap.Round)
                )

                // Equalizer frequency ticks around the perimeter when live
                if (isActive && liveState != LiveConnectionState.MUTED) {
                    val tickCount = 24
                    val baseR = maxRadius * 0.72f
                    val maxBoost = if (liveState == LiveConnectionState.LIVE_SPEAKING) 12.dp.toPx() else 9.dp.toPx()
                    for (i in 0 until tickCount) {
                        val angleRad = (i.toDouble() / tickCount) * 2.0 * PI
                        val wave = sin(angleRad * 3.0 + pulse * PI).toFloat()
                        val tickLen = (3.5.dp.toPx() + maxBoost * ((wave + 1f) / 2f) * (0.4f + 0.85f * smoothedLevel))
                        val start = Offset(
                            x = center.x + (baseR * cos(angleRad)).toFloat(),
                            y = center.y + (baseR * sin(angleRad)).toFloat()
                        )
                        val end = Offset(
                            x = center.x + ((baseR + tickLen) * cos(angleRad)).toFloat(),
                            y = center.y + ((baseR + tickLen) * sin(angleRad)).toFloat()
                        )
                        drawLine(
                            color = if (i % 2 == 0) ringPrimary.copy(alpha = 0.85f) else ringSecondary.copy(alpha = 0.78f),
                            start = start,
                            end = end,
                            strokeWidth = 2.dp.toPx(),
                            cap = StrokeCap.Round
                        )
                    }
                }
            }
        }

        // Centered Raj Dev brand emblem inside the orb
        val coreSize = size * 0.56f
        Image(
            painter = painterResource(id = R.drawable.img_rajdev_logo_1796829842747),
            contentDescription = stringResource(R.string.cd_brand_logo),
            contentScale = ContentScale.Crop,
            modifier = Modifier
                .size(coreSize)
                .clip(CircleShape)
                .border(
                    width = 2.dp,
                    brush = Brush.linearGradient(listOf(ringPrimary, ringSecondary)),
                    shape = CircleShape
                )
        )
    }
}
