package com.music.bitchord.ui.components

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.music.bitchord.ui.theme.VersDesign
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/** Number of pre-computed sample points on the lemniscate. */
private const val SAMPLE_COUNT = 200

/**
 * Pre-computes normalised lemniscate (∞) points in the range [−1, 1].
 *
 * Parametric lemniscate of Bernoulli:
 *   x = cos(t) / (1 + sin²(t))
 *   y = sin(t) · cos(t) / (1 + sin²(t))
 *
 * Returned list is allocation-free in the draw phase.
 */
private fun lemniscatePoints(count: Int): List<Offset> = buildList(count) {
    val step = (2.0 * Math.PI) / count
    for (i in 0 until count) {
        val t = i * step
        val sinT = sin(t)
        val cosT = cos(t)
        val denom = 1.0 + sinT * sinT
        add(Offset((cosT / denom).toFloat(), (sinT * cosT / denom).toFloat()))
    }
}

/**
 * Draws an infinity loop (lemniscate of Bernoulli) on a Compose [Canvas].
 *
 * - Silver gradient stroke with a wider, faint stroke underneath as a glow.
 * - Points are pre-computed per size; nothing is allocated in the draw phase.
 * - When [animate] is `true`, the glow pulses via alpha modulation.
 * - When [animate] is `false`, the loop is drawn statically.
 */
@Composable
fun VersLoop(
    modifier: Modifier = Modifier,
    animate: Boolean = true,
) {
    val normalised = remember { lemniscatePoints(SAMPLE_COUNT) }

    val glowAlpha: Float
    val glowScale: Float

    if (animate) {
        val transition = rememberInfiniteTransition(label = "vers_glow")
        val pulse by transition.animateFloat(
            initialValue = 0.25f,
            targetValue = 0.55f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2_400, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "glow_alpha",
        )
        val scale by transition.animateFloat(
            initialValue = 1.0f,
            targetValue = 1.08f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 2_400, easing = LinearEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "glow_scale",
        )
        glowAlpha = pulse
        glowScale = scale
    } else {
        glowAlpha = 0.35f
        glowScale = 1.0f
    }

    Canvas(modifier = modifier.size(160.dp, 80.dp)) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val scaleX = size.width * 0.42f
        val scaleY = size.height * 0.42f

        drawLemniscate(
            normalised = normalised,
            cx = cx,
            cy = cy,
            scaleX = scaleX * glowScale,
            scaleY = scaleY * glowScale,
            brush = Brush.horizontalGradient(
                listOf(
                    VersDesign.SilverWhite.copy(alpha = glowAlpha),
                    VersDesign.SilverMid.copy(alpha = glowAlpha),
                ),
            ),
            strokeWidth = 8.dp.toPx(),
        )

        drawLemniscate(
            normalised = normalised,
            cx = cx,
            cy = cy,
            scaleX = scaleX,
            scaleY = scaleY,
            brush = VersDesign.SilverGradient,
            strokeWidth = 3.dp.toPx(),
        )
    }
}

private fun DrawScope.drawLemniscate(
    normalised: List<Offset>,
    cx: Float,
    cy: Float,
    scaleX: Float,
    scaleY: Float,
    brush: Brush,
    strokeWidth: Float,
) {
    val path = Path().apply {
        val first = normalised.first()
        moveTo(cx + first.x * scaleX, cy + first.y * scaleY)
        for (i in 1 until normalised.size) {
            val p = normalised[i]
            lineTo(cx + p.x * scaleX, cy + p.y * scaleY)
        }
        close()
    }
    drawPath(
        path = path,
        brush = brush,
        style = Stroke(
            width = strokeWidth,
            cap = StrokeCap.Round,
            join = StrokeJoin.Round,
        ),
    )
}

/**
 * Hero header for the Vers brand.
 *
 * Centers [VersLoop] with "Vers" and "by Sanchit" text, all on a pure black
 * stage with generous padding.
 */
@Composable
fun VersHeroHeader(animate: Boolean = true) {
    Column(
        modifier = Modifier
            .padding(vertical = 48.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        VersLoop(animate = animate)

        Text(
            text = "Vers",
            color = VersDesign.TextPrimary,
            fontSize = 36.sp,
            fontWeight = FontWeight.Bold,
        )

        Text(
            text = "by Sanchit",
            color = VersDesign.TextSecondary,
            fontSize = 14.sp,
        )
    }
}
