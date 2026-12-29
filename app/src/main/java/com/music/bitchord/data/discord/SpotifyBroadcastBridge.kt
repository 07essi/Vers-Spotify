package com.music.bitchord.data.discord

import android.content.Context
import android.content.Intent
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.model.Song

/**
 * Emits standard Android Spotify playback broadcasts (`com.spotify.music.*`),
 * matching the open-source PowerampRichPresence / Spotify Device Broadcast
 * Status mechanism so the local Discord Android client can display a native
 * "Listening to Spotify" card when Spotify is linked in Discord Connections.
 */
object SpotifyBroadcastBridge {

    private const val TAG = "SpotifyBroadcastBridge"
    const val ACTION_METADATA_CHANGED = "com.spotify.music.metadatachanged"
    const val ACTION_PLAYBACK_STATE_CHANGED = "com.spotify.music.playbackstatechanged"

    private val SPOTIFY_TRACK_ID_REGEX = Regex("^[A-Za-z0-9]{22}$")

    fun formatSpotifyTrackUri(videoId: String): String {
        val trimmed = videoId.trim()
        return when {
            trimmed.startsWith("spotify:track:") -> trimmed
            SPOTIFY_TRACK_ID_REGEX.matches(trimmed) -> "spotify:track:$trimmed"
            else -> trimmed
        }
    }

    fun publish(
        context: Context,
        song: Song,
        isPlaying: Boolean,
        positionMs: Long,
        durationMs: Long,
    ) {
        val trackUri = formatSpotifyTrackUri(song.videoId)
        val nowMs = System.currentTimeMillis()
        val safeDuration = durationMs.coerceAtLeast(0L)
        val safePosition = positionMs.coerceAtLeast(0L)
        val album = song.albumName?.takeIf { it.isNotBlank() }.orEmpty()

        val metadataIntent = Intent(ACTION_METADATA_CHANGED).apply {
            putExtra("id", trackUri)
            putExtra("artist", song.artist)
            putExtra("album", album)
            putExtra("track", song.title)
            putExtra("length", safeDuration)
            putExtra("timeSent", nowMs)
        }
        val stateIntent = Intent(ACTION_PLAYBACK_STATE_CHANGED).apply {
            putExtra("id", trackUri)
            putExtra("playing", isPlaying)
            putExtra("playbackPosition", safePosition)
            putExtra("length", safeDuration)
            putExtra("timeSent", nowMs)
        }

        runCatching {
            context.sendBroadcast(metadataIntent)
            context.sendBroadcast(stateIntent)
        }.onFailure {
            Log.d(TAG, "Spotify broadcast failed: ${it.message}")
        }
    }

    fun clear(context: Context, song: Song?, positionMs: Long = 0L, durationMs: Long = 0L) {
        val trackUri = song?.let { formatSpotifyTrackUri(it.videoId) }.orEmpty()
        val stateIntent = Intent(ACTION_PLAYBACK_STATE_CHANGED).apply {
            if (trackUri.isNotEmpty()) putExtra("id", trackUri)
            putExtra("playing", false)
            putExtra("playbackPosition", positionMs.coerceAtLeast(0L))
            putExtra("length", durationMs.coerceAtLeast(0L))
            putExtra("timeSent", System.currentTimeMillis())
        }
        runCatching {
            context.sendBroadcast(stateIntent)
        }.onFailure {
            Log.d(TAG, "Spotify broadcast clear failed: ${it.message}")
        }
    }
}
