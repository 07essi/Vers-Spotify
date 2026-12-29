package com.music.bitchord.ui.performance

import android.view.Display
import kotlin.math.abs
import kotlin.math.roundToInt

private const val MIN_PERFORMANCE_REFRESH_RATE = 50
private const val MAX_REASONABLE_REFRESH_RATE = 240

/** Refresh rates the current display can actually select, normalized for UI labels. */
fun Display?.supportedPerformanceRefreshRates(): List<Int> {
    val modes = this?.supportedModes
        ?.asSequence()
        ?.map { it.refreshRate.roundToInt() }
        ?.filter { it in MIN_PERFORMANCE_REFRESH_RATE..MAX_REASONABLE_REFRESH_RATE }
        ?.distinct()
        ?.sorted()
        ?.toList()
    if (!modes.isNullOrEmpty()) return modes
    val fallback = this?.refreshRate?.roundToInt()?.coerceIn(MIN_PERFORMANCE_REFRESH_RATE, MAX_REASONABLE_REFRESH_RATE)
    return listOfNotNull(fallback).ifEmpty { listOf(60, 120) }
}

/** Maps a saved preference to a real mode, preserving the preference when display is not yet attached. */
fun Display?.resolvePerformanceRefreshRate(preferred: Int): Int {
    val clamped = preferred.coerceIn(MIN_PERFORMANCE_REFRESH_RATE, MAX_REASONABLE_REFRESH_RATE)
    if (this == null) return clamped
    return supportedPerformanceRefreshRates().minWith(
        compareBy<Int> { abs(it - clamped) }.thenByDescending { it },
    )
}

/** Picks the best [Display.Mode] matching [preferredRefreshRate] at the active resolution. */
fun Display?.bestPerformanceMode(preferredRefreshRate: Int): Display.Mode? {
    val display = this ?: return null
    val activeMode = display.mode
    val sameSizeModes = display.supportedModes.filter {
        it.physicalWidth == activeMode.physicalWidth &&
            it.physicalHeight == activeMode.physicalHeight
    }
    val pool = sameSizeModes.ifEmpty { display.supportedModes.toList() }
    return pool.minWithOrNull(
        compareBy<Display.Mode> { abs(it.refreshRate.roundToInt() - preferredRefreshRate) }
            .thenByDescending { it.refreshRate },
    )
}
