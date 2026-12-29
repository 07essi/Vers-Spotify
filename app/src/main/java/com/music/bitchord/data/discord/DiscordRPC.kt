package com.music.bitchord.data.discord

import android.content.Context
import com.music.bitchord.R
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import com.music.bitchord.data.model.youTubeThumbnailFallback
import com.music.bitchord.data.spotify.SpotifyCatalogRepository
import com.my.kizzy.gateway.DiscordWebSocket
import com.my.kizzy.gateway.entities.presence.Party
import com.my.kizzy.rpc.KizzyRPC
import com.my.kizzy.rpc.RpcImage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLEncoder
import java.util.Locale

/**
 * Publishes what's playing to Discord as a Rich Presence activity.
 *
 * This talks to Discord as a *user*, over the same gateway its own client
 * uses — there is no official API for a third-party app to set a user's
 * presence, so the token in [token] is the account's own bearer token and the
 * socket identifies itself as Discord Android (see [SuperProperties]). That is
 * the only way this feature can exist, and it is why the settings screen warns
 * about it before asking for a login.
 *
 * The presence Discord renders from one [updateSong] call:
 *
 * ```
 *   Listening to BitChord          <- activityName, or the app's own name
 *   ┌────┐  Song title             <- details
 *   │art │  Artist                 <- state
 *   └────┘  Hi-Res Lossless · FLAC · 4608 kbps · 24-bit · 96 kHz
 *           ▁▁▁▁▁▁ 1:04 / 3:47     <- from the timestamps
 *   [ Listen on YouTube Music ]    <- button 1
 *   [ Visit BitChord           ]   <- button 2
 * ```
 */
class DiscordRPC(
    val context: Context,
    token: String,
) : KizzyRPC(
    token = token,
    os = "Android",
    browser = "Discord Android",
    device = android.os.Build.DEVICE,
    userAgent = SuperProperties.userAgent,
    superPropertiesBase64 = SuperProperties.superPropertiesBase64,
) {
    /**
     * Pushes [song] to Discord as the current activity.
     *
     * [currentPlaybackTimeMillis] and [durationMillis] are turned into a
     * start/end timestamp pair rather than a progress value, because Discord
     * counts the bar down on its own clock from those two instants. So a
     * presence set once stays correct for the rest of the track, and the only
     * reason to send another is that something about the track *changed* —
     * which is also why [playbackSpeed] has to be divided out of both: at 1.5x
     * the wall-clock time left is not the media time left, and a presence that
     * ignored it would finish its countdown while the song was still playing.
     */
    suspend fun updateSong(
        song: Song,
        currentPlaybackTimeMillis: Long,
        durationMillis: Long,
        playbackSpeed: Float = 1.0f,
        useDetails: Boolean = false,
        status: String = "online",
        button1Text: String = "",
        button1Visible: Boolean = true,
        button2Text: String = "",
        button2Visible: Boolean = true,
        activityType: String = "listening",
        activityName: String = "",
        applicationIdOverride: String = "",
        presencePreset: String = DiscordPresencePreset.LISTENING_SPOTIFY.value,
        platformBadge: String = DiscordPlatformBadge.AUTO.value,
        audioQuality: String? = null,
        syncedLyric: String? = null,
        animatedArtworkUrl: String? = null,
    ) = runCatching {
        val currentTime = System.currentTimeMillis()
        val (calculatedStartTime, resolvedEndTime) = computeTimestamps(
            nowMs = currentTime,
            positionMs = currentPlaybackTimeMillis,
            durationMs = durationMillis,
            playbackSpeed = playbackSpeed,
        )

        val songTitleWithRate = if (playbackSpeed != 1.0f) {
            "${song.title} [${String.format(Locale.ROOT, "%.2fx", playbackSpeed)}]"
        } else {
            song.title
        }

        val buttonsList = mutableListOf<Pair<String, String>>()
        if (button1Visible) {
            val resolvedText = resolveVariables(
                button1Text.ifEmpty { DEFAULT_BUTTON_1 },
                song,
            )
            buttonsList.add(resolvedText to watchUrl(song))
        }
        if (button2Visible) {
            val resolvedText = resolveVariables(
                button2Text.ifEmpty { DEFAULT_BUTTON_2 },
                song,
            )
            buttonsList.add(resolvedText to PROJECT_URL)
        }

        val resolvedConfig = DiscordPresenceResolver.resolve(
            presetValue = presencePreset,
            badgeValue = platformBadge,
            customActivityType = activityType,
            customActivityName = activityName,
            defaultAppName = appName(),
        )

        val type = when (resolvedConfig.activityType) {
            "playing" -> Type.PLAYING
            "watching" -> Type.WATCHING
            "competing" -> Type.COMPETING
            else -> Type.LISTENING
        }

        val name = resolvedConfig.activityName
        val customAppId = applicationIdOverride.trim()
        val resolvedAppId = customAppId.ifEmpty { DiscordApplication.ID }
        val isSpotify = com.music.bitchord.data.YtMusicRepository.useSpotifyBackend
        val fallbackLogo = if (
            isSpotify || resolvedConfig.effectiveBadge == DiscordPlatformBadge.SPOTIFY
        ) SPOTIFY_LOGO_URL else null
        val primaryCoverUrl = song.artworkAt(ART_PX)?.takeIf { it.startsWith("http") }
        val fallbackCoverUrl = primaryCoverUrl?.let(::youTubeThumbnailFallback)?.takeIf { it.startsWith("http") }
        val largeCandidates = listOfNotNull(
            animatedArtworkUrl?.takeIf { it.startsWith("https://") },
            primaryCoverUrl,
            fallbackCoverUrl,
            fallbackLogo,
        ).distinct()

        val largeTooltip = syncedLyric?.takeIf { it.isNotBlank() }?.take(128)
            ?: audioQuality?.takeIf { it.isNotBlank() }?.take(128)
            ?: song.albumName?.takeIf { it.isNotBlank() && resolvedConfig.useNativeSpotifyHeader }?.take(128)
            ?: "Vers Music"
        val largeRpcImage = largeCandidates.takeIf { it.isNotEmpty() }?.let { RpcImage.FallbackImage(it) }

        if (resolvedConfig.useNativeSpotifyHeader) {
            val rawVideoId = SpotifyCatalogRepository.rawTrackId(song.videoId).trim()
            val spotifyTrackId = rawVideoId.takeIf { SPOTIFY_BASE62_ID.matches(it) }
                ?: withTimeoutOrNull(SPOTIFY_SYNC_LOOKUP_TIMEOUT_MS) {
                    SpotifyCatalogRepository.findTrackId(song.title, song.artist)
                }?.let { SpotifyCatalogRepository.rawTrackId(it).trim() }
                    ?.takeIf { SPOTIFY_BASE62_ID.matches(it) }
            val spotifyAlbumId = song.albumId
                ?.let { SpotifyCatalogRepository.rawAlbumId(it).trim() }
                ?.takeIf { SPOTIFY_BASE62_ID.matches(it) }
            val spotifyArtistIds = (listOfNotNull(song.artistId) + song.artists.mapNotNull { it.browseId })
                .map { SpotifyCatalogRepository.rawArtistId(it).trim() }
                .filter { SPOTIFY_BASE62_ID.matches(it) && !it.startsWith("UC") }
                .distinct()
                .takeIf { it.isNotEmpty() }
            val spotifyContextUri = spotifyAlbumId?.let { "spotify:album:$it" }
                ?: spotifyTrackId?.let { "spotify:track:$it" }

            setActivity(
                name = name,
                details = songTitleWithRate,
                state = song.artist,
                stateUrl = null,
                detailsUrl = null,
                largeImage = largeRpcImage,
                smallImage = null,
                largeText = largeTooltip,
                smallText = null,
                buttons = null,
                type = Type.LISTENING,
                statusDisplayType = if (useDetails) StatusDisplayType.DETAILS else StatusDisplayType.NAME,
                since = currentTime,
                startTime = calculatedStartTime,
                endTime = resolvedEndTime,
                applicationId = resolvedAppId,
                omitGatewayApplicationId = true,
                platform = null,
                party = Party(id = DiscordWebSocket.PARTY_ID_SPOTIFY_AUTO),
                syncId = spotifyTrackId,
                flags = SPOTIFY_ACTIVITY_FLAGS,
                spotifyAlbumId = spotifyAlbumId,
                spotifyArtistIds = spotifyArtistIds,
                spotifyContextUri = spotifyContextUri,
                status = status,
            )
        } else {
            setActivity(
                name = name,
                details = songTitleWithRate,
                state = song.artist,
                stateUrl = artistUrl(song),
                detailsUrl = watchUrl(song),
                largeImage = largeRpcImage,
                smallImage = null,
                largeText = largeTooltip,
                smallText = null,
                buttons = if (buttonsList.isNotEmpty()) buttonsList else null,
                type = type,
                statusDisplayType = if (useDetails) StatusDisplayType.DETAILS else StatusDisplayType.STATE,
                since = currentTime,
                startTime = calculatedStartTime,
                endTime = resolvedEndTime,
                applicationId = resolvedAppId,
                sendApplicationIdAlways = customAppId.isNotEmpty(),
                platform = resolvedConfig.platform,
                status = status,
            )
        }
    }

    /**
     * The name Discord puts after "Listening to". Defaults to Vers's own label
     * without the dev flavor suffix unless overridden in Discord settings.
     */
    private fun appName(): String =
        "${context.getString(R.string.app_name).removeSuffix(" Dev")} ∞"

    companion object {
        const val PROJECT_URL = "https://open.spotify.com/"

        const val DEFAULT_BUTTON_1 = "Listen on Spotify"
        const val DEFAULT_BUTTON_2 = "Playing on Vers"

        /** Current formatted live lyric line published to Discord & live preview. */
        val liveLyricLine = MutableStateFlow<String?>(null)

        fun formatSyncedLyric(rawLine: String?): String? =
            rawLine?.trim()?.takeIf { it.isNotEmpty() }?.let { "♪ $it" }?.take(128)

        /** Official Spotify primary green mark mirrored through Discord's external-assets CDN. */
        const val SPOTIFY_LOGO_URL = DiscordBrandAssets.SPOTIFY_LOGO_URL

        /** High-resolution sleeve for Discord's presence card on desktop and mobile. */
        private const val ART_PX = 640
        private const val SPOTIFY_ACTIVITY_FLAGS = 48
        private const val SPOTIFY_SYNC_LOOKUP_TIMEOUT_MS = 1_500L
        private val SPOTIFY_BASE62_ID = Regex("^[A-Za-z0-9]{22}$")

        fun computeTimestamps(
            nowMs: Long,
            positionMs: Long,
            durationMs: Long,
            playbackSpeed: Float = 1.0f,
        ): Pair<Long, Long?> {
            val safeSpeed = playbackSpeed.takeIf { it > 0f } ?: 1.0f
            val safePos = positionMs.coerceAtLeast(0L)
            val startTime = nowMs - (safePos / safeSpeed).toLong()
            val endTime = if (durationMs > 0L) {
                val remaining = (durationMs - safePos).coerceAtLeast(0L)
                nowMs + (remaining / safeSpeed).toLong()
            } else {
                null
            }
            return startTime to endTime
        }

        private fun spotifySearchUrl(query: String): String {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8").replace("+", "%20")
            return "https://open.spotify.com/search/$encoded"
        }

        fun watchUrl(song: Song): String {
            val rawId = SpotifyCatalogRepository.rawTrackId(song.videoId).trim()
            return when {
                SPOTIFY_BASE62_ID.matches(rawId) ->
                    "https://open.spotify.com/track/$rawId"
                song.title.isNotBlank() ->
                    spotifySearchUrl("${song.title} ${song.artist}")
                else -> PROJECT_URL
            }
        }

        fun artistUrl(song: Song): String? {
            val rawId = song.artistId?.let { SpotifyCatalogRepository.rawArtistId(it).trim() }.orEmpty()
            return when {
                SPOTIFY_BASE62_ID.matches(rawId) && !rawId.startsWith("UC") ->
                    "https://open.spotify.com/artist/$rawId"
                song.artist.isNotBlank() ->
                    spotifySearchUrl(song.artist)
                else -> null
            }
        }

        fun browseUrl(browseId: String, type: BrowseType, title: String = ""): String {
            val rawId = when (type) {
                BrowseType.ARTIST -> SpotifyCatalogRepository.rawArtistId(browseId)
                BrowseType.ALBUM -> SpotifyCatalogRepository.rawAlbumId(browseId)
                BrowseType.PLAYLIST -> SpotifyCatalogRepository.rawPlaylistId(browseId)
                BrowseType.OTHER -> browseId
            }.trim()
            if (type != BrowseType.OTHER && SPOTIFY_BASE62_ID.matches(rawId) && !rawId.startsWith("UC")) {
                val segment = when (type) {
                    BrowseType.ARTIST -> "artist"
                    BrowseType.ALBUM -> "album"
                    BrowseType.PLAYLIST -> "playlist"
                    BrowseType.OTHER -> return PROJECT_URL
                }
                return "https://open.spotify.com/$segment/$rawId"
            }
            return if (title.isNotBlank()) spotifySearchUrl(title) else PROJECT_URL
        }

        /**
         * Resolves template variables in text.
         * Supported: {song_name}, {artist_name}, {album_name}
         */
        fun resolveVariables(text: String, song: Song): String {
            return text
                .replace("{song_name}", song.title)
                .replace("{artist_name}", song.artist)
                .replace("{album_name}", song.albumName ?: "")
        }
    }
}
