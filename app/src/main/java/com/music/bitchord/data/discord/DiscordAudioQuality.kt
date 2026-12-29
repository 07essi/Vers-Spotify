package com.music.bitchord.data.discord

import com.music.bitchord.data.NerdStats

/**
 * Concise audio quality badge shown on Vers's Discord activity card.
 *
 * Keeps the card clean and minimal (only Lossless / Hi-Res / Dolby tags);
 * standard lossy tracks omit technical codec clutter so Discord shows "Vers Music".
 */
fun discordAudioQualityLine(stats: NerdStats.Snapshot?): String? {
    stats ?: return null

    return when {
        stats.isDolbyAtmos -> "◗◖ Dolby Atmos"
        stats.isHiRes -> "Hi-Res Lossless"
        stats.isLossless -> "Lossless"
        else -> null
    }
}
