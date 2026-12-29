package com.music.bitchord

import com.music.bitchord.data.sources.AppleMusicSource
import com.music.bitchord.playback.audio.LosslessOutput
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AppleMusicSourceTest {

    @Test
    fun `enhanced hls master parser picks highest ALAC lossless variant when requested`() {
        val master = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-SESSION-KEY:METHOD=SAMPLE-AES,URI="data:text/plain;base64,AAAA",KEYFORMAT="urn:uuid:edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-aac-256",NAME="AAC",URI="aac256/prog.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-alac-stereo-44100-16",NAME="Lossless",URI="alac16/prog.m3u8"
            #EXT-X-MEDIA:TYPE=AUDIO,GROUP-ID="audio-alac-stereo-96000-24",NAME="Hi-Res",URI="alac24/prog.m3u8"
            #EXT-X-STREAM-INF:BANDWIDTH=256000,CODECS="mp4a.40.2",AUDIO="audio-aac-256"
            aac256/prog.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=1411000,CODECS="alac",AUDIO="audio-alac-stereo-44100-16"
            alac16/prog.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=4608000,CODECS="alac",AUDIO="audio-alac-stereo-96000-24"
            alac24/prog.m3u8
        """.trimIndent()

        val variants = AppleMusicSource.parseHlsMasterVariants(
            "https://cdn.example.com/music/master.m3u8",
            master,
        )
        assertEquals(3, variants.size)
        assertTrue(AppleMusicSource.containsWidevineDrm(master))
        assertFalse(AppleMusicSource.containsFairPlayDrm(master))

        val hiRes = AppleMusicSource.pickVariant(variants, wantsLossless = true)
        assertNotNull(hiRes)
        assertTrue(hiRes!!.isAlac)
        assertEquals(96_000, hiRes.sampleRateHz)
        assertEquals(24, hiRes.bitDepth)
        assertEquals("https://cdn.example.com/music/alac24/prog.m3u8", hiRes.url)

        val lossy = AppleMusicSource.pickVariant(variants, wantsLossless = false)
        assertNotNull(lossy)
        assertFalse(lossy!!.isAlac)
        assertEquals("https://cdn.example.com/music/aac256/prog.m3u8", lossy.url)
    }

    @Test
    fun `lossless output bypass device gate overrides capable without mutating hardware state`() {
        val before = LosslessOutput.bypassDeviceGate
        try {
            LosslessOutput.bypassDeviceGate = false
            assertFalse(LosslessOutput.state.value.capable)
            LosslessOutput.bypassDeviceGate = true
            assertTrue(LosslessOutput.capable)
        } finally {
            LosslessOutput.bypassDeviceGate = before
        }
    }
}
