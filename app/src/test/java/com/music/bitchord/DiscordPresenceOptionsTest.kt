package com.music.bitchord

import com.music.bitchord.data.canvas.CanvasArtwork
import com.music.bitchord.data.canvas.CanvasSource
import com.music.bitchord.data.discord.DiscordBrandAssets
import com.music.bitchord.data.discord.DiscordGifConverter
import com.music.bitchord.data.discord.DiscordPlatformBadge
import com.music.bitchord.data.discord.DiscordPresencePreset
import com.music.bitchord.data.discord.DiscordPresenceResolver
import com.music.bitchord.data.discord.DiscordRPC
import com.music.bitchord.data.discord.SpotifyBroadcastBridge
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.Song
import com.music.bitchord.ui.performance.resolvePerformanceRefreshRate
import com.music.bitchord.ui.performance.supportedPerformanceRefreshRates
import com.my.kizzy.gateway.entities.presence.Activity
import com.my.kizzy.gateway.entities.presence.Metadata
import com.my.kizzy.gateway.entities.presence.Party
import com.my.kizzy.rpc.KizzyRPC
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DiscordPresenceOptionsTest {

    @Test
    fun `default vers mode with auto badge keeps clean cover and custom activity`() {
        val resolved = DiscordPresenceResolver.resolve(
            presetValue = DiscordPresencePreset.VERS.value,
            badgeValue = DiscordPlatformBadge.AUTO.value,
            customActivityType = "listening",
            customActivityName = "",
            defaultAppName = "Vers ∞",
        )

        assertEquals("listening", resolved.activityType)
        assertEquals("Vers ∞", resolved.activityName)
        assertEquals(DiscordPlatformBadge.NONE, resolved.effectiveBadge)
        assertNull(resolved.platform)
        assertTrue(resolved.smallImageUrls.isEmpty())
        assertNull(resolved.smallText)
    }

    @Test
    fun `playing spotify preset uses playing verb, Spotify name, and no corner icon`() {
        val resolved = DiscordPresenceResolver.resolve(
            presetValue = DiscordPresencePreset.PLAYING_SPOTIFY.value,
            badgeValue = DiscordPlatformBadge.AUTO.value,
            customActivityType = "listening",
            customActivityName = "Custom",
            defaultAppName = "Vers ∞",
        )

        assertEquals("playing", resolved.activityType)
        assertEquals("Spotify", resolved.activityName)
        assertEquals(DiscordPlatformBadge.SPOTIFY, resolved.effectiveBadge)
        assertNull(resolved.platform)
        assertTrue(resolved.smallImageUrls.isEmpty())
        assertNull(resolved.smallText)
    }

    @Test
    fun `listening spotify preset uses native spotify header with clean artwork`() {
        val resolved = DiscordPresenceResolver.resolve(
            presetValue = DiscordPresencePreset.LISTENING_SPOTIFY.value,
            badgeValue = DiscordPlatformBadge.AUTO.value,
            customActivityType = "playing",
            customActivityName = "",
            defaultAppName = "Vers ∞",
        )

        assertEquals("listening", resolved.activityType)
        assertEquals("Spotify", resolved.activityName)
        assertEquals(DiscordPlatformBadge.SPOTIFY, resolved.effectiveBadge)
        assertTrue(resolved.useNativeSpotifyHeader)
        assertTrue(resolved.smallImageUrls.isEmpty())
        assertNull(resolved.smallText)
        assertNull(resolved.platform)
    }

    @Test
    fun `listening spotify with explicit console badge keeps platform without corner icon`() {
        val resolved = DiscordPresenceResolver.resolve(
            presetValue = DiscordPresencePreset.LISTENING_SPOTIFY.value,
            badgeValue = DiscordPlatformBadge.PLAYSTATION.value,
            customActivityType = "listening",
            customActivityName = "",
            defaultAppName = "Vers ∞",
        )

        assertEquals("listening", resolved.activityType)
        assertEquals("Spotify", resolved.activityName)
        assertFalse(resolved.useNativeSpotifyHeader)
        assertEquals("ps5", resolved.platform)
        assertTrue(resolved.smallImageUrls.isEmpty())
        assertNull(resolved.smallText)
    }

    @Test
    fun `console listening and playing presets set verb name and platform with no small icon`() {
        val listeningPs = DiscordPresenceResolver.resolve(
            presetValue = DiscordPresencePreset.LISTENING_PLAYSTATION.value,
            badgeValue = DiscordPlatformBadge.AUTO.value,
            customActivityType = "playing",
            customActivityName = "",
            defaultAppName = "Vers ∞",
        )
        assertEquals("listening", listeningPs.activityType)
        assertEquals("PlayStation", listeningPs.activityName)
        assertEquals("ps5", listeningPs.platform)
        assertTrue(listeningPs.smallImageUrls.isEmpty())
        assertNull(listeningPs.smallText)

        val playingXbox = DiscordPresenceResolver.resolve(
            presetValue = DiscordPresencePreset.PLAYING_XBOX.value,
            badgeValue = DiscordPlatformBadge.AUTO.value,
            customActivityType = "listening",
            customActivityName = "",
            defaultAppName = "Vers ∞",
        )
        assertEquals("playing", playingXbox.activityType)
        assertEquals("Xbox", playingXbox.activityName)
        assertEquals("xbox", playingXbox.platform)
        assertTrue(playingXbox.smallImageUrls.isEmpty())

        val custom = DiscordPresenceResolver.resolve(
            presetValue = DiscordPresencePreset.CUSTOM.value,
            badgeValue = DiscordPlatformBadge.NONE.value,
            customActivityType = "watching",
            customActivityName = "My Custom App",
            defaultAppName = "Vers ∞",
        )
        assertEquals("watching", custom.activityType)
        assertEquals("My Custom App", custom.activityName)
        assertNull(custom.platform)
        assertTrue(custom.smallImageUrls.isEmpty())
    }

    @Test
    fun `native spotify activity serializes party sync_id flags and metadata without button_urls`() {
        val json = Json { encodeDefaults = true }
        val activity = Activity(
            name = "Spotify",
            type = 2,
            details = "Tera Naam Doon",
            state = "Sachin-Jigar",
            party = Party(id = "spotify:123456789012345678"),
            syncId = "4uLU6hMCjMI75M1A2tKUQC",
            flags = 48,
            metadata = Metadata(
                albumId = "6AAmvxoPoDbJAwbatKwMb9",
                artistIds = listOf("2j00CVYTPx6q9ANbmB2keb"),
                contextUri = "spotify:album:6AAmvxoPoDbJAwbatKwMb9",
            ),
        )
        val encoded = json.encodeToString(activity)
        assertTrue(encoded.contains("\"party\":{\"id\":\"spotify:123456789012345678\"}"))
        assertTrue(encoded.contains("\"sync_id\":\"4uLU6hMCjMI75M1A2tKUQC\""))
        assertTrue(encoded.contains("\"flags\":48"))
        assertTrue(encoded.contains("\"album_id\":\"6AAmvxoPoDbJAwbatKwMb9\""))
        assertFalse(encoded.contains("\"button_urls\""))
        assertFalse(encoded.contains("\"platform\""))
    }

    @Test
    fun `decodeUserIdFromToken extracts numeric discord user id`() {
        // Base64url("123456789012345678") = "MTIzNDU2Nzg5MDEyMzQ1Njc4"
        assertEquals(
            "123456789012345678",
            KizzyRPC.decodeUserIdFromToken("MTIzNDU2Nzg5MDEyMzQ1Njc4.abcdef.ghijkl"),
        )
        assertNull(KizzyRPC.decodeUserIdFromToken("not-a-user-id.abc.def"))
    }

    @Test
    fun `discord timestamps omit endTime when duration unknown and compute remaining time when known`() {
        val (unknownStart, unknownEnd) = DiscordRPC.computeTimestamps(
            nowMs = 1_000_000L,
            positionMs = 5_000L,
            durationMs = 0L,
        )
        assertEquals(995_000L, unknownStart)
        assertNull(unknownEnd)

        val (knownStart, knownEnd) = DiscordRPC.computeTimestamps(
            nowMs = 1_000_000L,
            positionMs = 12_000L,
            durationMs = 168_000L,
            playbackSpeed = 1.0f,
        )
        assertEquals(988_000L, knownStart)
        assertEquals(1_156_000L, knownEnd)
    }

    @Test
    fun `null display preserves 120Hz performance preference instead of clamping to 60Hz`() {
        val nullDisplay: android.view.Display? = null
        assertEquals(120, nullDisplay.resolvePerformanceRefreshRate(120))
        assertTrue(nullDisplay.supportedPerformanceRefreshRates().contains(120))
    }

    @Test
    fun `explicit playstation xbox and meta quest badges resolve platform without small icons`() {
        val ps = DiscordPresenceResolver.resolve(
            presetValue = DiscordPresencePreset.PLAYING_SPOTIFY.value,
            badgeValue = DiscordPlatformBadge.PLAYSTATION.value,
            customActivityType = "listening",
            customActivityName = "",
            defaultAppName = "Vers ∞",
        )
        assertEquals("ps5", ps.platform)
        assertNull(ps.smallText)
        assertTrue(ps.smallImageUrls.isEmpty())

        val xbox = DiscordPresenceResolver.resolve(
            presetValue = DiscordPresencePreset.VERS.value,
            badgeValue = DiscordPlatformBadge.XBOX.value,
            customActivityType = "playing",
            customActivityName = "",
            defaultAppName = "Vers ∞",
        )
        assertEquals("xbox", xbox.platform)
        assertNull(xbox.smallText)
        assertTrue(xbox.smallImageUrls.isEmpty())

        val quest = DiscordPresenceResolver.resolve(
            presetValue = DiscordPresencePreset.VERS.value,
            badgeValue = DiscordPlatformBadge.META_QUEST.value,
            customActivityType = "playing",
            customActivityName = "",
            defaultAppName = "Vers ∞",
        )
        assertEquals("meta_quest", quest.platform)
        assertNull(quest.smallText)
        assertTrue(quest.smallImageUrls.isEmpty())
    }

    @Test
    fun `spotify broadcast bridge formats 22 char track ids as spotify uris`() {
        assertEquals(
            "spotify:track:4uLU6hMCjMI75M1A2tKUQC",
            SpotifyBroadcastBridge.formatSpotifyTrackUri("4uLU6hMCjMI75M1A2tKUQC"),
        )
        assertEquals(
            "spotify:track:4uLU6hMCjMI75M1A2tKUQC",
            SpotifyBroadcastBridge.formatSpotifyTrackUri("spotify:track:4uLU6hMCjMI75M1A2tKUQC"),
        )
        assertEquals(
            "dQw4w9WgXcQ",
            SpotifyBroadcastBridge.formatSpotifyTrackUri("dQw4w9WgXcQ"),
        )
    }

    @Test
    fun `activity serialization omits null platform and includes non null platform`() {
        val json = Json { encodeDefaults = true }
        val withoutPlatform = json.encodeToString(Activity(name = "Spotify", type = 0))
        assertFalse(withoutPlatform.contains("\"platform\""))

        val withPlatform = json.encodeToString(
            Activity(name = "Spotify", type = 0, platform = "ps5"),
        )
        assertTrue(withPlatform.contains("\"platform\":\"ps5\""))
    }

    @Test
    fun `canvas candidate urls preserve primary fallback and portrait order`() {
        val artwork = CanvasArtwork(
            url = "https://mvod.itunes.apple.com/square.m3u8",
            fallbackUrl = "https://mvod.itunes.apple.com/raw.m3u8",
            portraitUrl = "https://mvod.itunes.apple.com/tall.m3u8",
            source = CanvasSource.APPLE,
        )
        assertEquals(
            listOf(
                "https://mvod.itunes.apple.com/square.m3u8",
                "https://mvod.itunes.apple.com/raw.m3u8",
                "https://mvod.itunes.apple.com/tall.m3u8",
            ),
            DiscordGifConverter.candidateVideoUrls(artwork),
        )
    }

    @Test
    fun `hls master and fmp4 media playlists parse and resolve relative urls`() {
        val master = """
            #EXTM3U
            #EXT-X-STREAM-INF:BANDWIDTH=1800000,RESOLUTION=720x720
            720p/prog.m3u8
            #EXT-X-STREAM-INF:BANDWIDTH=900000,RESOLUTION=480x480
            480p/prog.m3u8
        """.trimIndent()
        val parsedMaster = DiscordGifConverter.parseHlsPlaylist(
            "https://cdn.example.com/motion/master.m3u8",
            master,
        )
        assertEquals(
            listOf(
                "https://cdn.example.com/motion/480p/prog.m3u8",
                "https://cdn.example.com/motion/720p/prog.m3u8",
            ),
            parsedMaster.variantUrls,
        )

        val media = """
            #EXTM3U
            #EXT-X-VERSION:7
            #EXT-X-MAP:URI="init.mp4"
            #EXTINF:2.0,
            seg1.m4s
            #EXTINF:2.0,
            seg2.m4s
        """.trimIndent()
        val parsedMedia = DiscordGifConverter.parseHlsPlaylist(
            "https://cdn.example.com/motion/480p/prog.m3u8",
            media,
        )
        assertEquals("https://cdn.example.com/motion/480p/init.mp4", parsedMedia.initSegmentUrl)
        assertEquals(
            listOf(
                "https://cdn.example.com/motion/480p/seg1.m4s",
                "https://cdn.example.com/motion/480p/seg2.m4s",
            ),
            parsedMedia.mediaSegmentUrls,
        )
    }

    @Test
    fun `discord watch and artist urls always use spotify and never music youtube`() {
        val spotifySong = Song(
            videoId = "4uLU6hMCjMI75M1A2tKUQC",
            title = "Show Me Love",
            artist = "WizTheMc",
            thumbnailUrl = null,
            fromAutoplay = false,
            artistId = "UCsp_3t5xRXzsuZmMDkQzgOX35S",
        )
        assertEquals(
            "https://open.spotify.com/track/4uLU6hMCjMI75M1A2tKUQC",
            DiscordRPC.watchUrl(spotifySong),
        )
        assertEquals(
            "https://open.spotify.com/artist/3t5xRXzsuZmMDkQzgOX35S",
            DiscordRPC.artistUrl(spotifySong),
        )
        assertEquals(
            "https://open.spotify.com/album/6AAmvxoPoDbJAwbatKwMb9",
            DiscordRPC.browseUrl("MPREbsp_6AAmvxoPoDbJAwbatKwMb9", BrowseType.ALBUM),
        )
        assertEquals(
            "https://open.spotify.com/playlist/37i9dQZF1DXcBWIGoYBM5M",
            DiscordRPC.browseUrl("VLsp_37i9dQZF1DXcBWIGoYBM5M", BrowseType.PLAYLIST),
        )

        val ytSong = Song(
            videoId = "dQw4w9WgXcQ",
            title = "Saawariya",
            artist = "Arijit Singh",
            thumbnailUrl = null,
            fromAutoplay = false,
            artistId = "UC-9-kyTW8ZkZNDHQJ6FgpwQ",
        )
        val watch = DiscordRPC.watchUrl(ytSong)
        val artist = DiscordRPC.artistUrl(ytSong)
        assertTrue(watch.startsWith("https://open.spotify.com/search/"))
        assertFalse(watch.contains("youtube"))
        assertTrue(artist!!.startsWith("https://open.spotify.com/search/"))
        assertFalse(artist.contains("youtube"))
    }

    @Test
    fun `formatSyncedLyric trims blanks and prefixes note symbol within 128 chars`() {
        assertNull(DiscordRPC.formatSyncedLyric(null))
        assertNull(DiscordRPC.formatSyncedLyric("   "))
        assertEquals("♪ Dancing in the moonlight", DiscordRPC.formatSyncedLyric("  Dancing in the moonlight "))
        val longLine = "a".repeat(200)
        assertEquals(128, DiscordRPC.formatSyncedLyric(longLine)?.length)
    }
}
