package com.music.bitchord

import com.music.bitchord.data.NerdStats
import com.music.bitchord.data.discord.discordAudioQualityLine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscordAudioQualityTest {

    @Test
    fun `hi-res line stays concise without codec clutter`() {
        val stats = NerdStats.Snapshot(
            mimeType = "audio/flac",
            bitrateKbps = 4608,
            sampleRateHz = 96000,
            channels = 2,
            bitDepth = 24,
        )

        assertEquals("Hi-Res Lossless", discordAudioQualityLine(stats))
    }

    @Test
    fun `cd-quality lossless returns clean lossless label`() {
        val stats = NerdStats.Snapshot(
            mimeType = "audio/alac",
            bitrateKbps = 1411,
            sampleRateHz = 44100,
            channels = null,
            bitDepth = 16,
        )

        assertEquals("Lossless", discordAudioQualityLine(stats))
    }

    @Test
    fun `dolby line keeps dolby badge`() {
        val stats = NerdStats.Snapshot(
            mimeType = "audio/eac3-joc",
            bitrateKbps = 768,
            sampleRateHz = 48000,
            channels = 6,
        )

        assertEquals("◗◖ Dolby Atmos", discordAudioQualityLine(stats))
    }

    @Test
    fun `ordinary lossy audio has no quality line`() {
        val stats = NerdStats.Snapshot(
            mimeType = "audio/opus",
            bitrateKbps = 160,
            sampleRateHz = 48000,
            channels = 2,
        )

        assertNull(discordAudioQualityLine(stats))
        assertNull(discordAudioQualityLine(null))
    }

    @Test
    fun `dsd line returns concise hi-res label and preserves mhz helper`() {
        val stats = NerdStats.Snapshot(
            mimeType = "audio/dsd64",
            bitrateKbps = 5644,
            sampleRateHz = 2_822_400,
            channels = 2,
        )

        assertEquals("Hi-Res Lossless", discordAudioQualityLine(stats))
        assertEquals("45.1584 MHz", NerdStats.megahertzLabel(45_158_400))
        assertNull(NerdStats.megahertzLabel(192_000))
    }
}
