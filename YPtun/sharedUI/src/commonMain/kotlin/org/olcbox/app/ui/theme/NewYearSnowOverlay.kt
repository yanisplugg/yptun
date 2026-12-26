package org.olcbox.app.ui.theme

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.sin
import kotlin.random.Random

private data class Snowflake(
    val xFraction: Float,
    val yOffset: Float,
    val speed: Float,
    val radius: Float,
    val drift: Float,
    val phase: Float,
    val alpha: Float,
)

/**
 * Lightweight, non-interactive falling snow overlay rendered only while [ThemeState.newYearTheme]
 * is enabled. Uses a single Canvas draw pass per frame with 26 translucent flakes.
 */
@Composable
fun NewYearSnowOverlay(modifier: Modifier = Modifier) {
    val lightMode = ThemeState.lightMode
    val flakes = remember {
        val rng = Random(2027)
        List(26) {
            Snowflake(
                xFraction = rng.nextFloat(),
                yOffset = rng.nextFloat(),
                speed = 0.55f + rng.nextFloat() * 0.9f,
                radius = 1.6f + rng.nextFloat() * 2.4f,
                drift = 8f + rng.nextFloat() * 14f,
                phase = rng.nextFloat() * (2f * PI.toFloat()),
                alpha = 0.16f + rng.nextFloat() * 0.24f,
            )
        }
    }
    val transition = rememberInfiniteTransition(label = "new_year_snow")
    val progress by transition.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(durationMillis = 14_000, easing = LinearEasing),
            repeatMode = RepeatMode.Restart,
        ),
        label = "snow_progress",
    )
    val baseColor = if (lightMode) Color(0xFF7FA6C9) else Color(0xFFEAF6FF)
    Canvas(modifier = modifier.fillMaxSize()) {
        val w = size.width
        val h = size.height
        if (w <= 0f || h <= 0f) return@Canvas
        flakes.forEach { f ->
            val yFrac = (f.yOffset + progress * f.speed) % 1f
            val x = (f.xFraction * w + sin((progress * 2f * PI.toFloat() + f.phase).toDouble()).toFloat() * f.drift)
                .coerceIn(0f, w)
            val y = yFrac * h
            drawCircle(
                color = baseColor.copy(alpha = f.alpha),
                radius = f.radius * density,
                center = Offset(x, y),
            )
        }
    }
}
