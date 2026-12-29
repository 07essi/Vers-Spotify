package com.music.bitchord.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathMeasure
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * Premium Monochrome Matte Silver & Chrome Palette:
 * Derived directly from vers-design-reference-infinity.webm and vers-logo-still.png
 */
val VersPureBlack = Color(0xFF000000)
val VersSilverWhite = Color(0xFFF3F5F8)
val VersSilverMid = Color(0xFFCBD1DC)
val VersSilverDark = Color(0xFF8E96A4)
val VersCharcoal = Color(0xFF555B67)
val VersSteelShadow = Color(0xFF1E2229)
val VersGlowColor = Color(0x35FFFFFF)
val VersAccentSilver = Color(0xFFE5E7EB)
val VersSubtleBorder = Color(0x28FFFFFF)

// Palette aliases mapped to the monochrome matte silver design language:
val VersCyberCyan = VersSilverWhite
val VersNeonEmerald = VersSilverMid
val VersElectricViolet = VersSilverDark
val VersElectricBlue = VersAccentSilver
val VersCyan = VersCyberCyan
val VersNeonViolet = VersElectricViolet
val VersDeepBg = VersPureBlack
val VersCardBg = Color(0xFF0E1015)

/**
 * 60fps Hardware-Accelerated Matte Silver Infinity Loop Logo:
 * Matches vers-design-reference-infinity.webm & vers-logo-still.png with exact cubic Bézier geometry.
 *
 * Uses drawWithCache to preallocate and cache Paths on size changes.
 * All animations execute through GPU graphicsLayer transforms without recomposition overhead.
 */
@Composable
fun VersVrLogo(
    modifier: Modifier = Modifier,
    size: Dp = 64.dp,
    animated: Boolean = true,
    speedMultiplier: Float = 1.0f,
    drawInProgress: Float? = null,
    drawProgressProvider: (() -> Float)? = null,
) {
    val infiniteTransition = if (animated && drawInProgress == null && drawProgressProvider == null) {
        rememberInfiniteTransition(label = "VersInfinityAnim")
    } else null

    val breathing = infiniteTransition?.animateFloat(
        initialValue = 0.92f,
        targetValue = 1.0f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = (2400 / speedMultiplier.coerceAtLeast(0.1f)).roundToInt(),
                easing = FastOutSlowInEasing,
            ),
            repeatMode = RepeatMode.Reverse,
        ),
        label = "VersBreathingPulse",
    )

    val sweepPhase = infiniteTransition?.animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(
            animation = tween(
                durationMillis = (4500 / speedMultiplier.coerceAtLeast(0.1f)).roundToInt(),
                easing = LinearEasing,
            ),
            repeatMode = RepeatMode.Restart,
        ),
        label = "VersSpecularSweep",
    )

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val underColors = if (isDark) {
        listOf(VersSilverWhite, VersSilverMid, VersSilverDark, VersCharcoal)
    } else {
        listOf(Color(0xFF4A5160), Color(0xFF2D323D), Color(0xFF1A1D24), Color(0xFF0E1015))
    }
    val overColors = if (isDark) {
        listOf(VersSilverWhite, VersSilverMid, VersSilverDark, VersCharcoal)
    } else {
        listOf(Color(0xFF5D6577), Color(0xFF343A46), Color(0xFF1A1D24), Color(0xFF0D0E13))
    }
    val glowTint = if (isDark) VersGlowColor else Color(0x22000000)
    val shadowTint = if (isDark) Color(0xD0040608) else Color(0x88000000)
    val ridgeTint = if (isDark) Color.White.copy(alpha = 0.92f) else Color.White.copy(alpha = 0.65f)

    Spacer(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                alpha = breathing?.value ?: 1f
                val s = if (breathing != null) 0.985f + (breathing.value - 0.92f) * 0.18f else 1.0f
                scaleX = s
                scaleY = s
            }
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height

                // Precompute static geometry for settled infinity loop:
                val fullLoopPath = buildFullInfinityPath(w, h)
                val underRibbonPath = buildUnderRibbonPath(w, h)
                val overRibbonPath = buildOverRibbonPath(w, h)
                val crossoverShadowPath = buildCrossoverShadowPath(w, h)
                val specularRidgePath = buildSpecularRidgePath(w, h)

                val measure = PathMeasure()
                val trimmedPath = Path()

                val ribbonWidth = w * 0.108f
                val bevelWidth = ribbonWidth * 0.85f
                val glowWidth = ribbonWidth * 1.55f
                val ridgeWidth = (w * 0.012f).coerceAtLeast(1.5f)
                val shadowWidth = ribbonWidth * 0.40f

                val glowStroke = Stroke(
                    width = glowWidth,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val ribbonStroke = Stroke(
                    width = ribbonWidth,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val bevelStroke = Stroke(
                    width = bevelWidth,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val shadowStroke = Stroke(
                    width = shadowWidth,
                    cap = StrokeCap.Round,
                )
                val ridgeStroke = Stroke(
                    width = ridgeWidth,
                    cap = StrokeCap.Round,
                )

                val underGradient = Brush.linearGradient(
                    colors = underColors,
                    start = Offset(w * 0.16f, h * 0.32f),
                    end = Offset(w * 0.84f, h * 0.68f),
                )
                val overGradient = Brush.linearGradient(
                    colors = overColors,
                    start = Offset(w * 0.84f, h * 0.68f),
                    end = Offset(w * 0.16f, h * 0.32f),
                )
                val bevelGradient = Brush.verticalGradient(
                    0.0f to Color.White.copy(alpha = if (isDark) 0.95f else 0.55f),
                    0.4f to VersAccentSilver.copy(alpha = if (isDark) 0.45f else 0.22f),
                    1.0f to VersSteelShadow.copy(alpha = 0.10f),
                    startY = h * 0.30f,
                    endY = h * 0.70f,
                )
                val sweepRadius = w * 0.12f
                val sweepBrush = Brush.radialGradient(
                    colors = listOf(Color.White.copy(alpha = 0.55f), Color.Transparent),
                    center = Offset.Zero,
                    radius = sweepRadius,
                )

                onDrawBehind {
                    val progress = drawProgressProvider?.invoke()?.coerceIn(0f, 1f)
                        ?: drawInProgress?.coerceIn(0f, 1f)
                        ?: 1f

                    if (progress < 0.99f) {
                        // Stage 1: Draw-in neon light-trail
                        trimmedPath.reset()
                        measure.setPath(fullLoopPath, false)
                        val drawLen = measure.length * progress
                        measure.getSegment(0f, drawLen, trimmedPath, true)

                        // Light trail glow
                        drawPath(
                            path = trimmedPath,
                            color = Color.White.copy(alpha = 0.25f),
                            style = glowStroke,
                        )
                        // Light trail core neon
                        drawPath(
                            path = trimmedPath,
                            brush = Brush.linearGradient(
                                colors = listOf(Color(0xFFE0E7FF), Color.White, Color(0xFFD1D5DB)),
                                start = Offset(0f, 0f),
                                end = Offset(w, h),
                            ),
                            style = ribbonStroke,
                            alpha = 0.95f,
                        )
                    } else {
                        // Settled Matte Silver Infinity Ribbon:
                        // 1. Soft ambient glow behind
                        drawPath(
                            path = fullLoopPath,
                            color = glowTint,
                            style = glowStroke,
                        )

                        // 2. Under-ribbon half (base + specular bevel)
                        drawPath(
                            path = underRibbonPath,
                            brush = underGradient,
                            style = ribbonStroke,
                        )
                        drawPath(
                            path = underRibbonPath,
                            brush = bevelGradient,
                            style = bevelStroke,
                        )

                        // 3. Center crossover shadow
                        drawPath(
                            path = crossoverShadowPath,
                            color = shadowTint,
                            style = shadowStroke,
                        )

                        // 4. Over-ribbon half (base + specular bevel)
                        drawPath(
                            path = overRibbonPath,
                            brush = overGradient,
                            style = ribbonStroke,
                        )
                        drawPath(
                            path = overRibbonPath,
                            brush = bevelGradient,
                            style = bevelStroke,
                        )

                        // 5. Center specular ridge line
                        drawPath(
                            path = specularRidgePath,
                            color = ridgeTint,
                            style = ridgeStroke,
                        )

                        // 6. Optional dynamic specular light sweep across loop in idle
                        val sweep = sweepPhase?.value
                        if (sweep != null) {
                            val sweepAngle = sweep * 2f * Math.PI.toFloat()
                            val sweepX = w * 0.5f + cos(sweepAngle) * w * 0.35f
                            val sweepY = h * 0.5f + sin(sweepAngle) * h * 0.18f
                            translate(left = sweepX, top = sweepY) {
                                drawCircle(
                                    brush = sweepBrush,
                                    center = Offset.Zero,
                                    radius = sweepRadius,
                                )
                            }
                        }
                    }
                }
            },
    )
}

/**
 * Normalized cubic Bézier paths derived from pixel-aligned mathematical contours of vers-logo-still.png.
 */
private fun buildFullInfinityPath(w: Float, h: Float): Path = Path().apply {
    val cx = w * 0.50f
    val cy = h * 0.50f
    val rw = w * 0.342f
    val rh = h * 0.154f

    moveTo(cx, cy)
    // Right loop top
    cubicTo(cx + rw * 0.35f, cy - rh * 1.15f, cx + rw * 0.82f, cy - rh * 1.15f, cx + rw, cy)
    // Right loop bottom
    cubicTo(cx + rw * 0.82f, cy + rh * 1.15f, cx + rw * 0.35f, cy + rh * 1.15f, cx, cy)
    // Left loop top
    cubicTo(cx - rw * 0.35f, cy - rh * 1.15f, cx - rw * 0.82f, cy - rh * 1.15f, cx - rw, cy)
    // Left loop bottom
    cubicTo(cx - rw * 0.82f, cy + rh * 1.15f, cx - rw * 0.35f, cy + rh * 1.15f, cx, cy)
    close()
}

private fun buildUnderRibbonPath(w: Float, h: Float): Path = Path().apply {
    val cx = w * 0.50f
    val cy = h * 0.50f
    val rw = w * 0.342f
    val rh = h * 0.154f

    moveTo(cx - rw, cy)
    cubicTo(cx - rw * 0.82f, cy + rh * 1.15f, cx - rw * 0.35f, cy + rh * 1.15f, cx, cy)
    cubicTo(cx + rw * 0.35f, cy - rh * 1.15f, cx + rw * 0.82f, cy - rh * 1.15f, cx + rw, cy)
}

private fun buildOverRibbonPath(w: Float, h: Float): Path = Path().apply {
    val cx = w * 0.50f
    val cy = h * 0.50f
    val rw = w * 0.342f
    val rh = h * 0.154f

    moveTo(cx + rw, cy)
    cubicTo(cx + rw * 0.82f, cy + rh * 1.15f, cx + rw * 0.35f, cy + rh * 1.15f, cx, cy)
    cubicTo(cx - rw * 0.35f, cy - rh * 1.15f, cx - rw * 0.82f, cy - rh * 1.15f, cx - rw, cy)
}

private fun buildCrossoverShadowPath(w: Float, h: Float): Path = Path().apply {
    val cx = w * 0.50f
    val cy = h * 0.50f
    moveTo(cx + w * 0.012f, cy - h * 0.050f)
    lineTo(cx + w * 0.055f, cy + h * 0.042f)
}

private fun buildSpecularRidgePath(w: Float, h: Float): Path = Path().apply {
    val cx = w * 0.50f
    val cy = h * 0.50f
    moveTo(cx + w * 0.080f, cy + h * 0.080f)
    cubicTo(cx + w * 0.038f, cy + h * 0.038f, cx - w * 0.038f, cy - h * 0.038f, cx - w * 0.080f, cy - h * 0.080f)
}

/**
 * Animated Splash Screen:
 * Directly reproduces the 4-stage sequence of vers-design-reference-infinity.webm:
 * - Stage 1 (0ms - 800ms): Neon light-trail draws the infinity loop on pure OLED black.
 * - Stage 2 (800ms - 1700ms): 3D perspective flip and rotation of the chrome/glass ribbon.
 * - Stage 3 (1700ms - 2100ms): Settles as the matte silver metallic infinity loop with soft glow.
 * - Stage 4 (2000ms - 2400ms): "VERS" wordmark + "BY SANCHIT" fade in.
 */
@Composable
fun VersSplashScreen(
    onSplashComplete: () -> Unit,
    modifier: Modifier = Modifier,
    animationSpeedMultiplier: Float = 1.0f,
    allowSkip: Boolean = true,
) {
    val drawProgress = remember { Animatable(0f) }
    val rotationY = remember { Animatable(0f) }
    val rotationX = remember { Animatable(0f) }
    val settlingScale = remember { Animatable(0.92f) }
    val glowPulse = remember { Animatable(1.0f) }
    val textAlpha = remember { Animatable(0f) }
    val screenFadeOut = remember { Animatable(1f) }

    LaunchedEffect(Unit) {
        val speed = animationSpeedMultiplier.coerceAtLeast(0.1f)

        // Stage 1: Neon light-trail draws the infinity loop (0 - 800ms)
        drawProgress.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = (800 / speed).roundToInt(), easing = FastOutSlowInEasing),
        )

        // Stage 2: 3D perspective flip / ribbon rotation (800 - 1700ms)
        settlingScale.animateTo(
            targetValue = 1.08f,
            animationSpec = tween(durationMillis = (450 / speed).roundToInt(), easing = FastOutSlowInEasing),
        )
        rotationY.animateTo(
            targetValue = 360f,
            animationSpec = tween(durationMillis = (900 / speed).roundToInt(), easing = FastOutSlowInEasing),
        )

        // Stage 3: Settles into matte silver loop with soft pulse (1700 - 2100ms)
        settlingScale.animateTo(
            targetValue = 1.0f,
            animationSpec = tween(durationMillis = (400 / speed).roundToInt(), easing = FastOutSlowInEasing),
        )
        glowPulse.animateTo(
            targetValue = 1.25f,
            animationSpec = tween(durationMillis = (200 / speed).roundToInt(), easing = FastOutSlowInEasing),
        )
        glowPulse.animateTo(
            targetValue = 1.0f,
            animationSpec = tween(durationMillis = (200 / speed).roundToInt(), easing = FastOutSlowInEasing),
        )

        // Stage 4: "VERS" wordmark + "BY SANCHIT" fade in (2000 - 2400ms)
        textAlpha.animateTo(
            targetValue = 1f,
            animationSpec = tween(durationMillis = (350 / speed).roundToInt(), easing = LinearEasing),
        )

        delay((400 / speed).toLong())

        screenFadeOut.animateTo(
            targetValue = 0f,
            animationSpec = tween(durationMillis = (300 / speed).roundToInt(), easing = FastOutSlowInEasing),
        )
        onSplashComplete()
    }

    Box(
        modifier = modifier
            .fillMaxSize()
            .graphicsLayer { alpha = screenFadeOut.value }
            .background(VersPureBlack)
            .clickable(
                interactionSource = remember { MutableInteractionSource() },
                indication = null,
                enabled = allowSkip,
                onClick = onSplashComplete,
            ),
        contentAlignment = Alignment.Center,
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            VersVrLogo(
                size = 140.dp,
                drawProgressProvider = { drawProgress.value },
                animated = false,
                modifier = Modifier.graphicsLayer {
                    this.rotationY = rotationY.value
                    this.rotationX = rotationX.value
                    this.scaleX = settlingScale.value
                    this.scaleY = settlingScale.value
                    this.cameraDistance = 16f * density
                    this.alpha = glowPulse.value.coerceIn(0.5f, 1.5f)
                },
            )

            Spacer(Modifier.height(28.dp))

            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.graphicsLayer { alpha = textAlpha.value },
            ) {
                Text(
                    text = "VERS",
                    style = MaterialTheme.typography.headlineLarge.copy(
                        fontWeight = FontWeight.Black,
                        letterSpacing = 6.sp,
                    ),
                    color = Color.White,
                )

                Spacer(Modifier.height(6.dp))

                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.Center,
                ) {
                    Box(
                        Modifier
                            .size(5.dp)
                            .clip(CircleShape)
                            .background(VersSilverMid),
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = "BY SANCHIT",
                        style = MaterialTheme.typography.labelMedium.copy(
                            fontWeight = FontWeight.SemiBold,
                            letterSpacing = 3.sp,
                        ),
                        color = VersSilverMid,
                    )
                }
            }
        }
    }
}

/**
 * Vers Wordmark card for Settings and About
 */
@Composable
fun VersWordmark(
    modifier: Modifier = Modifier,
    tagline: String? = null,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Text(
            text = "VERS",
            style = MaterialTheme.typography.titleLarge.copy(
                fontWeight = FontWeight.Black,
                letterSpacing = 4.sp,
            ),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Spacer(Modifier.height(3.dp))
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Box(
                Modifier
                    .size(4.dp)
                    .clip(CircleShape)
                    .background(VersSilverMid),
            )
            Spacer(Modifier.width(6.dp))
            Text(
                text = "BY SANCHIT",
                style = MaterialTheme.typography.labelSmall.copy(
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 2.sp,
                ),
                color = VersSilverDark,
            )
        }
        if (tagline != null) {
            Spacer(Modifier.height(6.dp))
            Text(
                text = tagline,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
        }
    }
}
