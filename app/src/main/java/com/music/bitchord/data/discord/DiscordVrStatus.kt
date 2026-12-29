package com.music.bitchord.data.discord

import android.util.Base64
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.concurrent.TimeUnit

/**
 * Implements Discord's headless Meta Quest session flow (matching DaXcess/discord-vr-status)
 * so Discord displays the official green VR headset status indicator while music Rich Presence
 * remains active on the gateway socket.
 */
object DiscordVrStatus {

    private const val TAG = "DiscordVrStatus"
    const val META_APPLICATION_ID = "1417273808645259344"
    const val META_REDIRECT_URL = "https://oculus.com/oauth_account_linking/login_redirect"
    private const val DISCORD_AUTHORIZE_URL = "https://discord.com/oauth2/authorize"
    private const val DISCORD_TOKEN_URL = "https://discord.com/api/v10/oauth2/token"
    private const val HEADLESS_SESSIONS_URL = "https://discord.com/api/v10/users/@me/headless-sessions"
    private const val HEADLESS_SESSIONS_DELETE_URL =
        "https://discord.com/api/v10/users/@me/headless-sessions/delete"

    private val client: OkHttpClient by lazy {
        Http.transportClient.newBuilder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(15, TimeUnit.SECONDS)
            .writeTimeout(15, TimeUnit.SECONDS)
            .build()
    }

    data class PkceSession(
        val state: String,
        val codeVerifier: String,
        val authorizeUrl: String,
    )

    data class VrOAuthTokens(
        val accessToken: String,
        val refreshToken: String,
        val expiresAtMs: Long,
    ) {
        fun toJson(): String = JSONObject().apply {
            put("access_token", accessToken)
            put("refresh_token", refreshToken)
            put("expires_at_ms", expiresAtMs)
        }.toString()

        companion object {
            fun fromJson(raw: String?): VrOAuthTokens? {
                if (raw.isNullOrBlank()) return null
                return runCatching {
                    val obj = JSONObject(raw)
                    val access = obj.optString("access_token")
                    val refresh = obj.optString("refresh_token")
                    val expires = obj.optLong("expires_at_ms", 0L)
                    if (access.isBlank() || refresh.isBlank()) null
                    else VrOAuthTokens(access, refresh, expires)
                }.getOrNull()
            }
        }
    }

    class UnauthorizedException(message: String) : IllegalStateException(message)

    fun createPkceSession(): PkceSession {
        val random = SecureRandom()
        val verifierBytes = ByteArray(32).also { random.nextBytes(it) }
        val stateBytes = ByteArray(16).also { random.nextBytes(it) }
        val codeVerifier = base64Url(verifierBytes)
        val state = base64Url(stateBytes)
        val digest = MessageDigest.getInstance("SHA-256").digest(codeVerifier.toByteArray(Charsets.US_ASCII))
        val challenge = base64Url(digest)

        val scopes = urlEncode("identify activities.read activities.write")
        val redirect = urlEncode(META_REDIRECT_URL)
        val url = "$DISCORD_AUTHORIZE_URL" +
            "?response_type=code" +
            "&client_id=$META_APPLICATION_ID" +
            "&redirect_uri=$redirect" +
            "&scope=$scopes" +
            "&state=${urlEncode(state)}" +
            "&code_challenge=${urlEncode(challenge)}" +
            "&code_challenge_method=S256"

        return PkceSession(state = state, codeVerifier = codeVerifier, authorizeUrl = url)
    }

    suspend fun exchangeCode(code: String, codeVerifier: String): Result<VrOAuthTokens> =
        withContext(Dispatchers.IO) {
            runCatching {
                val form = FormBody.Builder()
                    .add("grant_type", "authorization_code")
                    .add("client_id", META_APPLICATION_ID)
                    .add("code", code)
                    .add("redirect_uri", META_REDIRECT_URL)
                    .add("code_verifier", codeVerifier)
                    .build()
                requestToken(form)
            }
        }

    suspend fun refreshToken(refreshToken: String): Result<VrOAuthTokens> =
        withContext(Dispatchers.IO) {
            runCatching {
                val form = FormBody.Builder()
                    .add("grant_type", "refresh_token")
                    .add("client_id", META_APPLICATION_ID)
                    .add("refresh_token", refreshToken)
                    .build()
                requestToken(form)
            }
        }

    private fun requestToken(form: FormBody): VrOAuthTokens {
        val req = Request.Builder()
            .url(DISCORD_TOKEN_URL)
            .post(form)
            .build()
        client.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                if (resp.code == 400 || resp.code == 401 || resp.code == 403) {
                    throw UnauthorizedException("Token exchange failed (${resp.code}): $raw")
                }
                error("Token request failed (${resp.code}): $raw")
            }
            val obj = JSONObject(raw)
            val access = obj.optString("access_token")
            val refresh = obj.optString("refresh_token")
            val expiresInSec = obj.optLong("expires_in", 3600L).coerceAtLeast(60L)
            if (access.isBlank() || refresh.isBlank()) {
                error("Discord OAuth response missing token fields")
            }
            return VrOAuthTokens(
                accessToken = access,
                refreshToken = refresh,
                expiresAtMs = System.currentTimeMillis() + expiresInSec * 1000L,
            )
        }
    }

    suspend fun updateHeadlessSession(
        accessToken: String,
        sessionToken: String?,
    ): Result<String?> = withContext(Dispatchers.IO) {
        runCatching {
            val activity = JSONObject().apply {
                put("application_id", META_APPLICATION_ID)
                put("name", "~~")
                put("type", 6) // HANG activity keeps custom status & music presence intact
                put("platform", "meta_quest")
            }
            val payload = JSONObject().apply {
                put("activities", JSONArray().put(activity))
                if (!sessionToken.isNullOrBlank()) put("token", sessionToken)
            }.toString()

            val req = Request.Builder()
                .url(HEADLESS_SESSIONS_URL)
                .header("Authorization", "Bearer $accessToken")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    if (resp.code == 401 || resp.code == 403) {
                        throw UnauthorizedException("Headless session unauthorized (${resp.code})")
                    }
                    error("Headless session update failed (${resp.code}): $raw")
                }
                JSONObject(raw).optString("token").takeIf { it.isNotBlank() } ?: sessionToken
            }
        }
    }

    suspend fun deleteHeadlessSession(
        accessToken: String,
        sessionToken: String,
    ) = withContext(Dispatchers.IO) {
        runCatching {
            val payload = JSONObject().apply {
                put("token", sessionToken)
            }.toString()
            val req = Request.Builder()
                .url(HEADLESS_SESSIONS_DELETE_URL)
                .header("Authorization", "Bearer $accessToken")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()
            client.newCall(req).execute().close()
        }.onFailure {
            Log.d(TAG, "Headless session delete failed: ${it.message}")
        }
    }

    private fun base64Url(bytes: ByteArray): String =
        Base64.encodeToString(bytes, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)

    private fun urlEncode(value: String): String =
        URLEncoder.encode(value, Charsets.UTF_8.name()).replace("+", "%20")
}
