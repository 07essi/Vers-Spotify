package com.music.bitchord.ui.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.data.model.CARD_ART_PX
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.ui.player.PlayerPlatform
import com.music.bitchord.ui.theme.rememberArtworkPalette

/**
 * Song- and theme-reactive accent colors used by [DynamicMusicSymbol] and
 * player accents. Blends the current track's extracted artwork palette with
 * the active Light/Dark Material color scheme so the symbol stays vivid and
 * legible on every surface.
 */
@Immutable
data class SongThemeColors(
    val primary: Color,
    val secondary: Color,
    val glow: Color,
)

@Composable
fun rememberSongThemeColors(
    song: Song?,
    darkTheme: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
): SongThemeColors {
    val scheme = MaterialTheme.colorScheme
    val artUrl = song?.artworkAt(CARD_ART_PX)
    val palette = rememberArtworkPalette(imageUrl = artUrl, dark = darkTheme)

    val rawPrimary = if (artUrl != null) {
        if (darkTheme) {
            lerp(palette.accent, Color.White, 0.14f)
        } else {
            lerp(palette.accent, scheme.primary, 0.12f)
        }
    } else {
        scheme.primary
    }

    val rawSecondary = if (artUrl != null) {
        if (darkTheme) {
            lerp(palette.wash, palette.accent, 0.65f)
        } else {
            lerp(palette.background, palette.accent, 0.72f)
        }
    } else {
        scheme.onSurfaceVariant
    }

    val animSpec = tween<Color>(durationMillis = 420, easing = FastOutSlowInEasing)
    val primary by animateColorAsState(rawPrimary, animSpec, label = "songSymbolPrimary")
    val secondary by animateColorAsState(rawSecondary, animSpec, label = "songSymbolSecondary")

    return SongThemeColors(
        primary = primary,
        secondary = secondary,
        glow = primary.copy(alpha = if (darkTheme) 0.34f else 0.22f),
    )
}

/**
 * A sleek, zero-allocation animated music emblem (beamed music note + subtle
 * wave pulse) whose gradient color dynamically shifts according to the playing
 * [song]'s artwork palette and the current Light/Dark theme.
 */
@Composable
fun DynamicMusicSymbol(
    song: Song?,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    size: Dp = 20.dp,
    darkTheme: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
    showGlow: Boolean = true,
) {
    val colors = rememberSongThemeColors(song = song, darkTheme = darkTheme)
    val reduceAnimation by PlayerPlatform.host.settings.reduceAnimation.collectAsStateWithLifecycle()
    val animate = isPlaying && !reduceAnimation

    val pulseState = if (animate) {
        val transition = rememberInfiniteTransition(label = "vers_music_symbol")
        transition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 1200, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
            ),
            label = "musicSymbolPulse",
        )
    } else {
        null
    }

    Spacer(
        modifier = modifier
            .size(size)
            .graphicsLayer {
                val p = pulseState?.value ?: 0f
                val s = 1f + p * 0.08f
                scaleX = s
                scaleY = s
            }
            .drawWithCache {
                val w = this.size.width
                val h = this.size.height
                val brush = Brush.linearGradient(
                    colors = listOf(colors.primary, colors.secondary),
                    start = Offset(0f, 0f),
                    end = Offset(w, h),
                )
                val strokeW = (w * 0.115f).coerceAtLeast(1.8f)
                val noteRadiusX = w * 0.135f
                val noteRadiusY = h * 0.105f
                val leftHead = Offset(w * 0.30f, h * 0.72f)
                val rightHead = Offset(w * 0.70f, h * 0.64f)
                val leftTop = Offset(w * 0.40f, h * 0.24f)
                val rightTop = Offset(w * 0.80f, h * 0.16f)

                val leftHeadTopLeft = Offset(leftHead.x - noteRadiusX, leftHead.y - noteRadiusY)
                val rightHeadTopLeft = Offset(rightHead.x - noteRadiusX, rightHead.y - noteRadiusY)
                val headSize = Size(noteRadiusX * 2f, noteRadiusY * 2f)

                val stemPath = Path().apply {
                    moveTo(leftHead.x + noteRadiusX * 0.72f, leftHead.y)
                    lineTo(leftTop.x, leftTop.y)
                    lineTo(rightTop.x, rightTop.y)
                    lineTo(rightHead.x + noteRadiusX * 0.72f, rightHead.y)
                }
                val stemStroke = Stroke(
                    width = strokeW,
                    cap = StrokeCap.Round,
                    join = StrokeJoin.Round,
                )
                val barSize = Size(w * 0.44f, strokeW * 0.75f)
                val barCorner = CornerRadius(strokeW, strokeW)
                val center = Offset(w * 0.5f, h * 0.5f)
                val glowRadius = w * 0.52f
                val glowColor = colors.glow

                onDrawBehind {
                    val p = pulseState?.value ?: 0f
                    if (showGlow) {
                        drawCircle(
                            color = glowColor.copy(alpha = glowColor.alpha * (0.75f + 0.35f * p)),
                            radius = glowRadius,
                            center = center,
                        )
                    }
                    drawOval(
                        brush = brush,
                        topLeft = leftHeadTopLeft,
                        size = headSize,
                    )
                    drawOval(
                        brush = brush,
                        topLeft = rightHeadTopLeft,
                        size = headSize,
                    )
                    drawPath(
                        path = stemPath,
                        brush = brush,
                        style = stemStroke,
                    )
                    if (isPlaying) {
                        drawRoundRect(
                            brush = brush,
                            topLeft = Offset(w * 0.38f, h * (0.28f - p * 0.02f)),
                            size = barSize,
                            cornerRadius = barCorner,
                            alpha = 0.7f,
                        )
                    }
                }
            },
    )
}
