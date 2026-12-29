package com.music.bitchord.ui.theme

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color

/**
 * Design tokens for the Vers rebrand.
 *
 * Pure black stage, matte silver / chrome infinity loop, pure monochrome,
 * minimal. No colour accents.
 */
object VersDesign {

    // ---- stage ----

    val StageBlack = Color(0xFF000000)

    // ---- surfaces ----

    val SurfaceDark = Color(0xFF0A0A0C)
    val SurfaceElevated = Color(0xFF101014)

    // ---- silver scale ----

    val SilverWhite = Color(0xFFFFFFFF)
    val SilverLight = Color(0xFFD7DCE4)
    val SilverMid = Color(0xFF9AA3B2)
    val SilverDark = Color(0xFF6E7684)

    // ---- text ----

    val TextPrimary = Color(0xFFFFFFFF)
    val TextSecondary = Color(0xFFA8AEBB)

    // ---- fake-glass ----

    /** ~8 % white fill for glass surfaces. */
    val GlassFill = Color(0x14FFFFFF)

    /** ~20 % white border for glass surfaces. */
    val GlassBorder = Color(0x33FFFFFF)

    // ---- gradients ----

    /** Horizontal silver gradient — white to mid-silver. */
    val SilverGradient: Brush
        get() = Brush.horizontalGradient(listOf(SilverWhite, SilverMid))

    /** Vertical stage gradient — pure black to dark surface. */
    val StageGradient: Brush
        get() = Brush.verticalGradient(listOf(StageBlack, SurfaceDark))
}
