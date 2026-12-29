package com.music.bitchord.data.sources

import android.util.Base64
import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.drm.DefaultDrmSessionManager
import androidx.media3.exoplayer.drm.DrmSessionManager
import androidx.media3.exoplayer.drm.ExoMediaDrm
import androidx.media3.exoplayer.drm.FrameworkMediaDrm
import androidx.media3.exoplayer.drm.MediaDrmCallback
import androidx.media3.exoplayer.drm.MediaDrmCallbackException
import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import androidx.core.net.toUri

/**
 * Widevine DRM license coordination for Apple Music Enhanced HLS / WebPlayback streams.
 *
 * Streams from Apple Music arrive through `bitchord://` virtual playback URIs whose real
 * HLS URL is resolved inside `ResolvingDataSource`, after `DefaultMediaSourceFactory` asks
 * for a [DrmSessionManager]. Storing the license metadata by both stream URL and playback
 * `mediaId` lets the factory attach Widevine licensing seamlessly without changing the queue's
 * item-building contract.
 */
object AppleMusicDrmRegistry {

    const val DEFAULT_LICENSE_URL =
        "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/acquireWebPlaybackLicense"
    const val WIDEVINE_UUID_STRING = "edef8ba9-79d6-4ace-a3c8-27dcd51d21ed"

    data class Entry(
        val adamId: String,
        val streamUrl: String,
        val licenseUrl: String,
        val devToken: String,
        val userToken: String,
        val defaultKeyUri: String = "",
    )

    private val byUrl = ConcurrentHashMap<String, Entry>()
    private val byMediaId = ConcurrentHashMap<String, Entry>()

    fun register(entry: Entry) {
        if (byUrl.size >= MAX_ENTRIES) byUrl.clear()
        byUrl[entry.streamUrl] = entry
    }

    fun bindMediaId(mediaId: String, streamUrl: String) {
        val entry = byUrl[streamUrl]
        if (entry != null) {
            if (byMediaId.size >= MAX_ENTRIES) byMediaId.clear()
            byMediaId[mediaId] = entry
        } else {
            byMediaId.remove(mediaId)
        }
    }

    fun clearMediaId(mediaId: String) {
        byMediaId.remove(mediaId)
    }

    fun forMediaId(mediaId: String): Entry? = byMediaId[mediaId]

    fun forStreamUrl(url: String): Entry? = byUrl[url]

    @OptIn(UnstableApi::class)
    fun buildSessionManager(entry: Entry): DrmSessionManager =
        DefaultDrmSessionManager.Builder()
            .setUuidAndExoMediaDrmProvider(C.WIDEVINE_UUID, FrameworkMediaDrm.DEFAULT_PROVIDER)
            .setMultiSession(false)
            .build(AppleMusicMediaDrmCallback(entry))

    private const val MAX_ENTRIES = 64
}

@OptIn(UnstableApi::class)
internal class AppleMusicMediaDrmCallback(
    private val entry: AppleMusicDrmRegistry.Entry,
) : MediaDrmCallback {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    override fun executeProvisionRequest(
        uuid: UUID,
        request: ExoMediaDrm.ProvisionRequest,
    ): MediaDrmCallback.Response {
        val url = "${request.defaultUrl}&signedRequest=${String(request.data, Charsets.UTF_8)}"
        val httpReq = Request.Builder()
            .url(url)
            .post(ByteArray(0).toRequestBody(null))
            .build()
        return MediaDrmCallback.Response(executeBytes(httpReq, url))
    }

    override fun executeKeyRequest(
        uuid: UUID,
        request: ExoMediaDrm.KeyRequest,
    ): MediaDrmCallback.Response {
        val challengeB64 = Base64.encodeToString(request.data, Base64.NO_WRAP)
        val keyUri = request.licenseServerUrl.takeIf { it.isNotBlank() } ?: entry.defaultKeyUri
        val payload = buildJsonObject {
            put("adamId", entry.adamId)
            put("challenge", challengeB64)
            put("key-system", "com.widevine.alpha")
            if (keyUri.isNotBlank()) put("uri", keyUri)
        }.toString()

        val httpReq = Request.Builder()
            .url(entry.licenseUrl)
            .post(payload.toRequestBody("application/json".toMediaType()))
            .header("Authorization", "Bearer ${entry.devToken}")
            .header("Media-User-Token", entry.userToken)
            .header("Origin", "https://music.apple.com")
            .header("Referer", "https://music.apple.com/")
            .header("User-Agent", APPLE_MUSIC_UA)
            .build()

        val raw = executeString(httpReq, entry.licenseUrl)
        val obj = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrElse { err ->
            throw MediaDrmCallbackException(
                DataSpec(entry.licenseUrl.toUri()),
                entry.licenseUrl.toUri(),
                emptyMap(),
                0L,
                IOException("Invalid Apple Music license JSON: ${err.message}", err),
            )
        }
        val licenseB64 = extractLicenseBase64(obj) ?: run {
            val status = obj["status"]?.jsonPrimitive?.contentOrNull ?: "unknown"
            TrackLog.w("AppleMusicDRM", "License denied (status=$status) for adamId=${entry.adamId}")
            throw MediaDrmCallbackException(
                DataSpec(entry.licenseUrl.toUri()),
                entry.licenseUrl.toUri(),
                emptyMap(),
                0L,
                IOException("Apple Music license error (status=$status)"),
            )
        }
        return MediaDrmCallback.Response(Base64.decode(licenseB64, Base64.DEFAULT))
    }

    private fun extractLicenseBase64(obj: JsonObject): String? {
        obj["license"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
        val streamingResp = obj["streaming-response"]
        if (streamingResp is JsonPrimitive) {
            streamingResp.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
        } else if (streamingResp is JsonObject) {
            streamingResp["license"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }?.let { return it }
        }
        return null
    }

    private fun executeBytes(request: Request, url: String): ByteArray {
        val uri = url.toUri()
        return try {
            Http.client.newCall(request).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("Provision HTTP ${resp.code}")
                }
                resp.body?.bytes() ?: throw IOException("Empty provision response")
            }
        } catch (e: Exception) {
            throw MediaDrmCallbackException(DataSpec(uri), uri, emptyMap(), 0L, e)
        }
    }

    private fun executeString(request: Request, url: String): String {
        val uri = url.toUri()
        return try {
            Http.client.newCall(request).execute().use { resp ->
                val body = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("License HTTP ${resp.code}: ${body.take(200)}")
                }
                body
            }
        } catch (e: Exception) {
            throw MediaDrmCallbackException(DataSpec(uri), uri, emptyMap(), 0L, e)
        }
    }

    private companion object {
        const val APPLE_MUSIC_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
    }
}
