package com.music.bitchord.data.spotify

import android.content.Context
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json

/**
 * Android JNI wrapper over the Rust `bitchord_spotify` (`librespot`) native library.
 *
 * Exposes a localhost HTTP range streaming server (`127.0.0.1:<port>/track/<id>?quality=...`)
 * that decrypts Spotify Premium 320 kbps Ogg Vorbis (and FLAC when available) on the fly so
 * BitChord's ExoPlayer / FFmpeg / Crossfade / Automix / Equalizer / USB DAC pipeline works
 * without re-encoding.
 */
object SpotifyRustBridge : SpotifyPlaybackEngine {

    private const val TAG = "SpotifyRustBridge"
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val connectMutex = Mutex()

    @Volatile
    private var loaded = false

    @Volatile
    private var appContext: Context? = null

    @Volatile
    private var streamPortCached: Int = -1

    fun install(context: Context) {
        appContext = context.applicationContext
        SpotifyEngineHolder.engine = this
        ensureLoaded()
    }

    private fun ensureLoaded(): Boolean {
        if (loaded) return true
        return synchronized(this) {
            if (loaded) return@synchronized true
            try {
                System.loadLibrary("bitchord_spotify")
                loaded = true
                true
            } catch (t: Throwable) {
                Log.e(TAG, "Failed to load libbitchord_spotify.so", t)
                false
            }
        }
    }

    override fun initEngine(): Int {
        if (!ensureLoaded()) return -1
        if (streamPortCached > 0) return streamPortCached
        val ctx = appContext ?: return -1
        val port = nativeInit(ctx.cacheDir.absolutePath, ctx.filesDir.absolutePath)
        if (port > 0) {
            streamPortCached = port
        }
        return port
    }

    override fun connectWithToken(accessToken: String): SpotifyConnectResult {
        if (initEngine() <= 0) {
            return SpotifyConnectResult(ok = false, error = "Rust Spotify engine failed to initialize")
        }
        val raw = nativeConnectWithToken(accessToken)
        return runCatching { json.decodeFromString<SpotifyConnectResult>(raw) }
            .getOrElse { SpotifyConnectResult(ok = false, error = "Malformed Rust response: $raw") }
            .also { res ->
                if (res.ok) {
                    SpotifyOAuthManager.isPremium = res.premium
                    SpotifyOAuthManager.productType = res.product_type
                }
            }
    }

    override fun reconnectCached(): SpotifyConnectResult {
        if (initEngine() <= 0) {
            return SpotifyConnectResult(ok = false, error = "Rust Spotify engine failed to initialize")
        }
        val raw = nativeReconnectCached()
        return runCatching { json.decodeFromString<SpotifyConnectResult>(raw) }
            .getOrElse { SpotifyConnectResult(ok = false, error = "Malformed Rust response: $raw") }
            .also { res ->
                if (res.ok) {
                    SpotifyOAuthManager.isPremium = res.premium
                    SpotifyOAuthManager.productType = res.product_type
                }
            }
    }

    override fun hasCachedCredentials(): Boolean {
        if (!ensureLoaded()) return false
        return nativeHasCachedCredentials()
    }

    override fun isConnected(): Boolean {
        if (!ensureLoaded()) return false
        return nativeIsConnected()
    }

    override fun logout() {
        if (!ensureLoaded()) return
        nativeLogout()
    }

    override fun streamPort(): Int {
        if (streamPortCached > 0) return streamPortCached
        if (!ensureLoaded()) return -1
        val p = nativeGetStreamPort()
        if (p > 0) streamPortCached = p
        return p
    }

    override fun resolveTrack(trackId: String, quality: String): SpotifyResolvedStream {
        if (initEngine() <= 0) {
            return SpotifyResolvedStream(ok = false, error = "Rust Spotify engine not initialized")
        }
        val cleanId = trackId.removePrefix("spotify:track:").substringBefore('?')
        val raw = nativeResolveTrackInfo(cleanId, quality)
        return runCatching { json.decodeFromString<SpotifyResolvedStream>(raw) }
            .getOrElse { SpotifyResolvedStream(ok = false, error = "Malformed Rust resolve JSON: $raw") }
    }

    /**
     * Ensures the Rust `librespot` session is connected, using cached credentials first and
     * falling back to the current OAuth access token.
     */
    override suspend fun ensureConnected(): Result<SpotifyConnectResult> = withContext(Dispatchers.IO) {
        connectMutex.withLock {
            if (initEngine() <= 0) {
                return@withLock Result.failure(IllegalStateException("Spotify Rust engine unavailable"))
            }
            if (isConnected()) {
                return@withLock Result.success(
                    SpotifyConnectResult(
                        ok = true,
                        premium = SpotifyOAuthManager.isPremium,
                        product_type = SpotifyOAuthManager.productType,
                    ),
                )
            }
            if (hasCachedCredentials()) {
                val cached = reconnectCached()
                if (cached.ok) return@withLock Result.success(cached)
                Log.w(TAG, "Cached librespot reconnect failed (${cached.error}); trying OAuth token")
            }
            val token = SpotifyOAuthManager.validAccessToken()
                ?: return@withLock Result.failure(IllegalStateException("Not signed in to Spotify"))
            val res = connectWithToken(token)
            if (res.ok) {
                Result.success(res)
            } else {
                // Retry once with a freshly refreshed OAuth token in case the access token just expired.
                val fresh = SpotifyOAuthManager.validAccessToken(forceRefresh = true)
                if (fresh != null && fresh != token) {
                    val retry = connectWithToken(fresh)
                    if (retry.ok) return@withLock Result.success(retry)
                    return@withLock Result.failure(IllegalStateException(retry.error ?: "Spotify connect failed"))
                }
                Result.failure(IllegalStateException(res.error ?: "Spotify connect failed"))
            }
        }
    }

    private external fun nativeInit(cacheDir: String, filesDir: String): Int
    private external fun nativeConnectWithToken(accessToken: String): String
    private external fun nativeReconnectCached(): String
    private external fun nativeHasCachedCredentials(): Boolean
    private external fun nativeIsConnected(): Boolean
    private external fun nativeLogout()
    private external fun nativeGetStreamPort(): Int
    private external fun nativeResolveTrackInfo(trackId: String, quality: String): String
}
