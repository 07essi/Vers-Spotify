package com.music.bitchord.data.spotify

import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.FormBody
import okhttp3.Request
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

@Serializable
data class SpotifyConnectResult(
    val ok: Boolean,
    val username: String? = null,
    val premium: Boolean = false,
    val product_type: String? = null,
    val error: String? = null,
)

@Serializable
data class SpotifyResolvedStream(
    val ok: Boolean,
    val url: String? = null,
    val format: String? = null,
    val kbps: Int? = null,
    val mime: String? = null,
    val size: Long? = null,
    val duration_ms: Int? = null,
    val error: String? = null,
)

/**
 * Platform bridge implemented on Android by [com.music.bitchord.data.spotify.SpotifyRustBridge]
 * backed by `librespot` compiled to native Rust `.so`.
 */
interface SpotifyPlaybackEngine {
    fun initEngine(): Int
    fun connectWithToken(accessToken: String): SpotifyConnectResult
    fun reconnectCached(): SpotifyConnectResult
    suspend fun ensureConnected(): Result<SpotifyConnectResult>
    fun hasCachedCredentials(): Boolean
    fun isConnected(): Boolean
    fun logout()
    fun streamPort(): Int
    fun resolveTrack(trackId: String, quality: String = "very_high"): SpotifyResolvedStream
}

object SpotifyEngineHolder {
    @Volatile
    var engine: SpotifyPlaybackEngine? = null
}

data class SpotifyWebPlayerAuth(
    val bearer: String,
    val clientToken: String? = null,
)

data class SpotifyOAuthTokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAtMs: Long,
)

data class SpotifyPkceChallenge(
    val authorizeUrl: String,
    val codeVerifier: String,
    val state: String,
)

/**
 * Spotify OAuth 2.0 PKCE client matching `librespot-oauth` scopes and client ID,
 * so one login powers both 320 kbps `librespot` playback and the Spotify Web API.
 */
object SpotifyOAuthManager {
    private const val TAG = "SpotifyOAuth"
    const val CLIENT_ID = "65b708073fc0480ea92a077233ca87bd"
    const val REDIRECT_URI = "http://127.0.0.1:8898/login"

    private val SCOPES = listOf(
        "streaming",
        "user-read-private",
        "user-read-email",
        "user-library-read",
        "user-library-modify",
        "playlist-read-private",
        "playlist-read-collaborative",
        "playlist-modify-public",
        "playlist-modify-private",
        "user-read-recently-played",
        "user-top-read",
        "user-follow-read",
        "user-follow-modify",
        "user-read-playback-position",
    )

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mutex = Mutex()

    @Volatile
    private var currentTokens: SpotifyOAuthTokens? = null

    /** Installed by Android app startup to persist rotated tokens into encrypted AuthStore. */
    @Volatile
    var onTokensUpdated: ((SpotifyOAuthTokens?) -> Unit)? = null

    /** Optional first-party WebPlayer bearer + Client-Token provider (avoids public client 429s). */
    @Volatile
    var webPlayerAuthProvider: (suspend (forceRefresh: Boolean) -> SpotifyWebPlayerAuth?)? = null

    /** Optional account profile summary from Rust librespot or `/v1/me`. */
    @Volatile
    var isPremium: Boolean = false

    @Volatile
    var productType: String? = null

    fun restoreTokens(tokens: SpotifyOAuthTokens?) {
        currentTokens = tokens
    }

    fun hasTokens(): Boolean = currentTokens != null

    fun createPkceRequest(): SpotifyPkceChallenge {
        val random = SecureRandom()
        val verifierBytes = ByteArray(64)
        random.nextBytes(verifierBytes)
        val verifier = Base64.getUrlEncoder().withoutPadding().encodeToString(verifierBytes)

        val stateBytes = ByteArray(16)
        random.nextBytes(stateBytes)
        val state = Base64.getUrlEncoder().withoutPadding().encodeToString(stateBytes)

        val digest = MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray(Charsets.US_ASCII))
        val challenge = Base64.getUrlEncoder().withoutPadding().encodeToString(digest)

        val enc = { s: String -> URLEncoder.encode(s, "UTF-8") }
        val url = buildString {
            append("https://accounts.spotify.com/authorize")
            append("?client_id=").append(enc(CLIENT_ID))
            append("&response_type=code")
            append("&redirect_uri=").append(enc(REDIRECT_URI))
            append("&code_challenge_method=S256")
            append("&code_challenge=").append(enc(challenge))
            append("&state=").append(enc(state))
            append("&scope=").append(enc(SCOPES.joinToString(" ")))
            append("&show_dialog=false")
        }
        return SpotifyPkceChallenge(authorizeUrl = url, codeVerifier = verifier, state = state)
    }

    suspend fun exchangeCode(code: String, codeVerifier: String): Result<SpotifyOAuthTokens> =
        withContext(Dispatchers.IO) {
            runCatching {
                val body = FormBody.Builder()
                    .add("grant_type", "authorization_code")
                    .add("code", code)
                    .add("redirect_uri", REDIRECT_URI)
                    .add("client_id", CLIENT_ID)
                    .add("code_verifier", codeVerifier)
                    .build()

                val request = Request.Builder()
                    .url("https://accounts.spotify.com/api/token")
                    .post(body)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .build()

                val tokens = Http.client.newCall(request).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("Spotify token exchange failed (${resp.code}): $raw")
                    }
                    parseTokenResponse(raw, fallbackRefresh = null)
                }
                currentTokens = tokens
                onTokensUpdated?.invoke(tokens)
                tokens
            }.onFailure {
                Log.e(TAG, "exchangeCode failed: ${it.message}", it)
            }
        }

    suspend fun validAccessToken(forceRefresh: Boolean = false): String? = mutex.withLock {
        val tokens = currentTokens ?: return@withLock null
        val now = System.currentTimeMillis()
        if (!forceRefresh && now + 60_000L < tokens.expiresAtMs && tokens.accessToken.isNotBlank()) {
            return@withLock tokens.accessToken
        }
        if (tokens.refreshToken.isBlank()) return@withLock tokens.accessToken.takeIf { it.isNotBlank() }

        val refreshed = withContext(Dispatchers.IO) {
            runCatching {
                val body = FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("refresh_token", tokens.refreshToken)
                    .add("client_id", CLIENT_ID)
                    .build()

                val request = Request.Builder()
                    .url("https://accounts.spotify.com/api/token")
                    .post(body)
                    .header("Content-Type", "application/x-www-form-urlencoded")
                    .build()

                Http.client.newCall(request).execute().use { resp ->
                    val raw = resp.body?.string().orEmpty()
                    if (!resp.isSuccessful) {
                        error("Spotify token refresh failed (${resp.code}): $raw")
                    }
                    parseTokenResponse(raw, fallbackRefresh = tokens.refreshToken)
                }
            }.onFailure {
                Log.w(TAG, "Token refresh failed: ${it.message}")
            }.getOrNull()
        }

        if (refreshed != null) {
            currentTokens = refreshed
            onTokensUpdated?.invoke(refreshed)
            return@withLock refreshed.accessToken
        }
        return@withLock tokens.accessToken.takeIf { it.isNotBlank() && now < tokens.expiresAtMs }
    }

    fun clear() {
        currentTokens = null
        isPremium = false
        productType = null
        onTokensUpdated?.invoke(null)
    }

    private fun parseTokenResponse(raw: String, fallbackRefresh: String?): SpotifyOAuthTokens {
        val obj = json.parseToJsonElement(raw).jsonObject
        val access = obj["access_token"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: error("Missing access_token in Spotify response")
        val refresh = obj["refresh_token"]?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?: fallbackRefresh
            ?: ""
        val expiresInSec = obj["expires_in"]?.jsonPrimitive?.intOrNull ?: 3600
        return SpotifyOAuthTokens(
            accessToken = access,
            refreshToken = refresh,
            expiresAtMs = System.currentTimeMillis() + (expiresInSec * 1000L),
        )
    }
}
