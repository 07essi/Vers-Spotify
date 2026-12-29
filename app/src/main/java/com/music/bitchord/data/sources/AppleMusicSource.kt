package com.music.bitchord.data.sources

import com.music.bitchord.data.Http
import com.music.bitchord.data.TrackLog
import com.music.bitchord.data.canvas.AppleMusicCanvas
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.playback.StreamContainer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.util.Collections
import java.util.Locale

/**
 * Apple Music Lossless (`ALAC`) catalog and playback source backed by the subscriber's
 * `media-user-token` and Apple's `amp-api.music.apple.com` / `play.itunes.apple.com` endpoints.
 */
class AppleMusicSource(
    override val config: SourceConfig,
) : MusicSource, SourceRegistry.ConfigBacked {

    override val configId: String get() = config.id
    override val kind: SourceKind get() = SourceKind.APPLE_MUSIC
    override val displayName: String get() = config.label.ifBlank { SourceKind.APPLE_MUSIC.label }

    override suspend fun health(): SourceHealth {
        val userToken = AppSettings.appleMusicUserToken.value
        if (userToken.isBlank()) {
            return SourceHealth.Rejected("Connect your Apple Music subscription in Accounts")
        }
        val devToken = AppleMusicCanvas.developerToken()
            ?: return SourceHealth.Unreachable("Could not fetch Apple Music web player token")
        val storefront = resolveStorefront(devToken, userToken)
        return SourceHealth.Ok("ALAC Lossless (${storefront.uppercase(Locale.ROOT)})")
    }

    override suspend fun search(
        query: String,
        limit: Int,
        waitForAll: Boolean,
        request: StreamRequest?,
        target: TrackMatcher.Target?,
    ): List<Song> {
        val userToken = AppSettings.appleMusicUserToken.value
        if (userToken.isBlank()) return emptyList()
        val devToken = AppleMusicCanvas.developerToken() ?: return emptyList()
        val storefront = resolveStorefront(devToken, userToken)

        val searchTerm = target?.let {
            if (it.artist.isNotBlank() && !it.title.contains(it.artist, ignoreCase = true)) {
                "${it.artist} ${it.title}"
            } else {
                it.title
            }
        } ?: query

        val url = "$AMP_BASE/catalog/$storefront/search".toHttpUrl().newBuilder()
            .addQueryParameter("term", searchTerm)
            .addQueryParameter("types", "songs")
            .addQueryParameter("limit", limit.coerceIn(1, 25).toString())
            .addQueryParameter("extend", "extendedAssetUrls")
            .build()
            .toString()

        val body = apiGet(url, devToken, userToken) ?: return emptyList()
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return emptyList()
        val hits = root["results"]?.jsonObject
            ?.get("songs")?.jsonObject
            ?.get("data")?.jsonArray
            ?: return emptyList()

        return hits.mapNotNull { item ->
            val obj = item as? JsonObject ?: return@mapNotNull null
            parseSong(obj)
        }
    }

    override suspend fun stream(trackId: String, request: StreamRequest): SourceStream? {
        val userToken = AppSettings.appleMusicUserToken.value
        if (userToken.isBlank()) return null
        val devToken = AppleMusicCanvas.developerToken() ?: return null
        val storefront = resolveStorefront(devToken, userToken)
        val headers = authHeaders(devToken, userToken)

        val enhancedHlsUrl = cachedEnhancedHls[trackId] ?: fetchEnhancedHlsUrl(
            storefront = storefront,
            adamId = trackId,
            devToken = devToken,
            userToken = userToken,
        )

        val wantsLossless = request is StreamRequest.Lossless || request is StreamRequest.Best

        if (!enhancedHlsUrl.isNullOrBlank()) {
            val masterPlaylist = httpGet(enhancedHlsUrl, headers)
            if (!masterPlaylist.isNullOrBlank()) {
                val variants = parseHlsMasterVariants(enhancedHlsUrl, masterPlaylist)
                val masterHasWidevine = containsWidevineDrm(masterPlaylist)
                val chosen = pickVariant(variants, wantsLossless)
                if (chosen != null) {
                    val variantBody = httpGet(chosen.url, headers).orEmpty()
                    val variantHasWidevine = containsWidevineDrm(variantBody)
                    val fairPlayOnly = containsFairPlayDrm(variantBody) && !variantHasWidevine && !masterHasWidevine
                    if (!fairPlayOnly) {
                        val streamUrl = if (!variantHasWidevine && masterHasWidevine) enhancedHlsUrl else chosen.url
                        val keyUri = extractWidevineKeyUri(variantBody) ?: extractWidevineKeyUri(masterPlaylist).orEmpty()
                        StreamContainer.declare(streamUrl, "hls")
                        AppleMusicDrmRegistry.register(
                            AppleMusicDrmRegistry.Entry(
                                adamId = trackId,
                                streamUrl = streamUrl,
                                licenseUrl = AppleMusicDrmRegistry.DEFAULT_LICENSE_URL,
                                devToken = devToken,
                                userToken = userToken,
                                defaultKeyUri = keyUri,
                            ),
                        )
                        val fmt = if (chosen.isAlac) {
                            StreamFormat(
                                codec = "alac",
                                sampleRateHz = chosen.sampleRateHz ?: 44_100,
                                bitDepth = chosen.bitDepth ?: 16,
                            )
                        } else {
                            StreamFormat(
                                codec = "aac",
                                kbps = (chosen.bandwidth / 1000).takeIf { it > 0 } ?: 256,
                            )
                        }
                        TrackLog.d(TAG, "Apple Music resolved $trackId as ${fmt.summary} (HLS)")
                        return SourceStream(
                            url = streamUrl,
                            format = fmt,
                            headers = headers,
                            belowRequest = request is StreamRequest.Lossless && !chosen.isAlac,
                        )
                    }
                    TrackLog.d(TAG, "Apple Music enhancedHls for $trackId is FairPlay-only; trying webPlayback")
                }
            }
        }

        // Fallback to webPlayback (Widevine-protected HLS asset) when enhancedHls is unavailable or FairPlay-only.
        return resolveViaWebPlayback(
            adamId = trackId,
            devToken = devToken,
            userToken = userToken,
            wantsLossless = request is StreamRequest.Lossless,
            headers = headers,
        )
    }

    private fun fetchEnhancedHlsUrl(
        storefront: String,
        adamId: String,
        devToken: String,
        userToken: String,
    ): String? {
        val url = "$AMP_BASE/catalog/$storefront/songs/$adamId?extend=extendedAssetUrls"
        val body = apiGet(url, devToken, userToken) ?: return null
        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val first = root["data"]?.jsonArray?.firstOrNull() as? JsonObject ?: return null
        val enhanced = first["attributes"]?.jsonObject
            ?.get("extendedAssetUrls")?.jsonObject
            ?.get("enhancedHls")?.jsonPrimitive?.contentOrNull
        if (!enhanced.isNullOrBlank()) {
            cachedEnhancedHls[adamId] = enhanced
        }
        return enhanced
    }

    private fun resolveViaWebPlayback(
        adamId: String,
        devToken: String,
        userToken: String,
        wantsLossless: Boolean,
        headers: Map<String, String>,
    ): SourceStream? {
        val payload = buildJsonObject {
            put("salableAdamId", adamId)
        }.toString()
        val req = Request.Builder()
            .url(WEB_PLAYBACK_URL)
            .post(payload.toRequestBody("application/json".toMediaType()))
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()

        val body = runCatching {
            Http.client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull() ?: return null

        val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
        val songObj = root["songList"]?.jsonArray?.firstOrNull() as? JsonObject ?: return null
        val assets = songObj["assets"]?.jsonArray ?: return null

        var bestUrl: String? = null
        var bestKeyServer: String? = null
        var bestIsAlac = false
        var bestKbps = 256
        var bestSampleRate = 44_100
        var bestBitDepth = 16

        for (assetElem in assets) {
            val asset = assetElem as? JsonObject ?: continue
            val url = asset["URL"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: continue
            val flavor = asset["flavor"]?.jsonPrimitive?.contentOrNull.orEmpty().lowercase(Locale.ROOT)
            val isAlac = "alac" in flavor || "lossless" in flavor
            if (isAlac || bestUrl == null) {
                bestUrl = url
                bestKeyServer = asset["hls-key-server-url"]?.jsonPrimitive?.contentOrNull
                bestIsAlac = isAlac
                val metadata = asset["metadata"]?.jsonObject
                bestKbps = metadata?.get("bitRate")?.jsonPrimitive?.intOrNull ?: if (isAlac) 1411 else 256
                bestSampleRate = metadata?.get("sampleRate")?.jsonPrimitive?.intOrNull ?: 44_100
                bestBitDepth = if (isAlac) 24 else 16
                if (isAlac) break
            }
        }

        val finalUrl = bestUrl ?: return null
        val licenseUrl = bestKeyServer?.takeIf { it.isNotBlank() } ?: AppleMusicDrmRegistry.DEFAULT_LICENSE_URL
        StreamContainer.declare(finalUrl, "hls")
        AppleMusicDrmRegistry.register(
            AppleMusicDrmRegistry.Entry(
                adamId = adamId,
                streamUrl = finalUrl,
                licenseUrl = licenseUrl,
                devToken = devToken,
                userToken = userToken,
            ),
        )
        val format = if (bestIsAlac) {
            StreamFormat(codec = "alac", sampleRateHz = bestSampleRate, bitDepth = bestBitDepth)
        } else {
            StreamFormat(codec = "aac", kbps = bestKbps)
        }
        TrackLog.d(TAG, "Apple Music webPlayback resolved $adamId as ${format.summary}")
        return SourceStream(
            url = finalUrl,
            format = format,
            headers = headers,
            belowRequest = wantsLossless && !bestIsAlac,
        )
    }

    private fun parseSong(obj: JsonObject): Song? {
        val id = obj["id"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val attrs = obj["attributes"]?.jsonObject ?: return null
        val title = attrs["name"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: return null
        val artist = attrs["artistName"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() } ?: "Unknown Artist"
        val album = attrs["albumName"]?.jsonPrimitive?.contentOrNull?.takeIf { it.isNotBlank() }
        val durationMs = attrs["durationInMillis"]?.jsonPrimitive?.longOrNull ?: 0L
        val durationText = (durationMs / 1000L).takeIf { it > 0L }?.let { sec ->
            String.format(Locale.ROOT, "%d:%02d", sec / 60L, sec % 60L)
        }
        val thumb = attrs["artwork"]?.jsonObject
            ?.get("url")?.jsonPrimitive?.contentOrNull
            ?.replace("{w}", "600")
            ?.replace("{h}", "600")
        val traits = attrs["audioTraits"]?.jsonArray?.mapNotNull { it.jsonPrimitive.contentOrNull }.orEmpty()
        val sourceQuality = when {
            "hi-res-lossless" in traits -> "HI_RES_LOSSLESS"
            "lossless" in traits -> "LOSSLESS"
            else -> "HIGH"
        }
        attrs["extendedAssetUrls"]?.jsonObject
            ?.get("enhancedHls")?.jsonPrimitive?.contentOrNull
            ?.takeIf { it.isNotBlank() }
            ?.let { cachedEnhancedHls[id] = it }

        val isExplicit = attrs["contentRating"]?.jsonPrimitive?.contentOrNull.equals("explicit", ignoreCase = true)

        return Song(
            videoId = SourceRegistry.trackKey(config.id, id),
            title = title,
            artist = artist,
            albumName = album,
            thumbnailUrl = thumb,
            durationText = durationText,
            sourceQuality = sourceQuality,
            isExplicit = isExplicit,
        )
    }

    private fun resolveStorefront(devToken: String, userToken: String): String {
        val stored = AppSettings.appleMusicStorefront.value
        if (stored.isNotBlank()) return stored
        val fetched = fetchStorefront(devToken, userToken)
        if (!fetched.isNullOrBlank()) {
            AppSettings.setAppleMusicAccount(userToken, fetched)
            return fetched
        }
        return AppleMusicCanvas.storefront
    }

    private fun apiGet(url: String, devToken: String, userToken: String): String? =
        httpGet(url, authHeaders(devToken, userToken))

    private fun httpGet(url: String, headers: Map<String, String>): String? {
        val req = Request.Builder().url(url)
            .apply { headers.forEach { (k, v) -> header(k, v) } }
            .build()
        return runCatching {
            Http.client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) resp.body?.string() else null
            }
        }.getOrNull()
    }

    companion object {
        private const val TAG = "BitChord"
        private const val AMP_BASE = "https://amp-api.music.apple.com/v1"
        private const val WEB_PLAYBACK_URL = "https://play.itunes.apple.com/WebObjects/MZPlay.woa/wa/webPlayback"
        private const val APPLE_MUSIC_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/141.0.0.0 Safari/537.36"
        private val json = Json { ignoreUnknownKeys = true; isLenient = true }
        private val cachedEnhancedHls = Collections.synchronizedMap(
            object : LinkedHashMap<String, String>(64, 0.75f, true) {
                override fun removeEldestEntry(eldest: Map.Entry<String, String>) = size > 128
            },
        )

        internal data class HlsAudioVariant(
            val url: String,
            val codecs: String,
            val bandwidth: Int,
            val isAlac: Boolean,
            val sampleRateHz: Int? = null,
            val bitDepth: Int? = null,
        )

        fun authHeaders(devToken: String, userToken: String): Map<String, String> = mapOf(
            "Authorization" to "Bearer $devToken",
            "Media-User-Token" to userToken,
            "Origin" to "https://music.apple.com",
            "Referer" to "https://music.apple.com/",
            "User-Agent" to APPLE_MUSIC_UA,
        )

        fun fetchStorefront(userToken: String): String? {
            val devToken = AppleMusicCanvas.developerToken() ?: return null
            return fetchStorefront(devToken, userToken)
        }

        private fun fetchStorefront(devToken: String, userToken: String): String? {
            val req = Request.Builder()
                .url("$AMP_BASE/me/storefront")
                .apply { authHeaders(devToken, userToken).forEach { (k, v) -> header(k, v) } }
                .build()
            val body = runCatching {
                Http.client.newCall(req).execute().use { resp ->
                    if (resp.isSuccessful) resp.body?.string() else null
                }
            }.getOrNull() ?: return null
            val root = runCatching { json.parseToJsonElement(body).jsonObject }.getOrNull() ?: return null
            return root["data"]?.jsonArray?.firstOrNull()?.jsonObject
                ?.get("id")?.jsonPrimitive?.contentOrNull
                ?.takeIf { it.length == 2 }
                ?.lowercase(Locale.ROOT)
        }

        internal fun parseHlsMasterVariants(baseUrl: String, playlist: String): List<HlsAudioVariant> {
            val lines = playlist.lines().map { it.trim() }
            val variants = mutableListOf<HlsAudioVariant>()
            val audioUriByGroup = mutableMapOf<String, String>()
            val audioGroupCodecs = mutableMapOf<String, String>()

            for (line in lines) {
                if (line.startsWith("#EXT-X-MEDIA:") && line.contains("TYPE=AUDIO")) {
                    val groupId = attrValue(line, "GROUP-ID") ?: continue
                    val uri = attrValue(line, "URI")
                    if (!uri.isNullOrBlank()) {
                        audioUriByGroup[groupId] = resolveUrl(baseUrl, uri)
                        audioGroupCodecs[groupId] = groupId
                    }
                }
            }

            var i = 0
            while (i < lines.size) {
                val line = lines[i]
                if (line.startsWith("#EXT-X-STREAM-INF:")) {
                    val nextUrl = lines.getOrNull(i + 1)?.takeIf { it.isNotBlank() && !it.startsWith("#") }
                    val codecs = attrValue(line, "CODECS").orEmpty()
                    val audioGroup = attrValue(line, "AUDIO").orEmpty()
                    val bandwidth = attrInt(line, "BANDWIDTH") ?: 0
                    val targetUrl = nextUrl?.let { resolveUrl(baseUrl, it) }
                        ?: audioUriByGroup[audioGroup]
                    if (!targetUrl.isNullOrBlank()) {
                        val descriptor = "$codecs $audioGroup $targetUrl".lowercase(Locale.ROOT)
                        val isAlac = "alac" in descriptor
                        val (rate, depth) = parseSampleRateAndDepth(descriptor)
                        variants += HlsAudioVariant(
                            url = targetUrl,
                            codecs = codecs,
                            bandwidth = bandwidth,
                            isAlac = isAlac,
                            sampleRateHz = rate,
                            bitDepth = depth,
                        )
                    }
                    i += 2
                    continue
                }
                i++
            }

            // Include standalone #EXT-X-MEDIA audio renditions if no #EXT-X-STREAM-INF matched them.
            if (variants.isEmpty()) {
                for ((groupId, uri) in audioUriByGroup) {
                    val descriptor = "$groupId $uri".lowercase(Locale.ROOT)
                    val isAlac = "alac" in descriptor
                    val (rate, depth) = parseSampleRateAndDepth(descriptor)
                    variants += HlsAudioVariant(
                        url = uri,
                        codecs = if (isAlac) "alac" else "mp4a.40.2",
                        bandwidth = if (isAlac) 1_411_000 else 256_000,
                        isAlac = isAlac,
                        sampleRateHz = rate,
                        bitDepth = depth,
                    )
                }
            }
            return variants
        }

        internal fun pickVariant(
            variants: List<HlsAudioVariant>,
            wantsLossless: Boolean,
        ): HlsAudioVariant? {
            if (variants.isEmpty()) return null
            if (wantsLossless) {
                val alac = variants.filter { it.isAlac }
                if (alac.isNotEmpty()) {
                    return alac.maxWithOrNull(
                        compareBy<HlsAudioVariant> { it.bitDepth ?: 0 }
                            .thenBy { it.sampleRateHz ?: 0 }
                            .thenBy { it.bandwidth },
                    )
                }
            }
            val aac = variants.filter { !it.isAlac }
            return (aac.ifEmpty { variants }).maxByOrNull { it.bandwidth }
        }

        internal fun containsWidevineDrm(playlist: String): Boolean =
            playlist.contains(AppleMusicDrmRegistry.WIDEVINE_UUID_STRING, ignoreCase = true)

        internal fun containsFairPlayDrm(playlist: String): Boolean =
            playlist.contains("skd://", ignoreCase = true) ||
                playlist.contains("com.apple.streamingkeydelivery", ignoreCase = true)

        internal fun extractWidevineKeyUri(playlist: String): String? {
            for (line in playlist.lines()) {
                if ((line.startsWith("#EXT-X-KEY:") || line.startsWith("#EXT-X-SESSION-KEY:")) &&
                    line.contains(AppleMusicDrmRegistry.WIDEVINE_UUID_STRING, ignoreCase = true)
                ) {
                    return attrValue(line, "URI")
                }
            }
            return null
        }

        private fun parseSampleRateAndDepth(text: String): Pair<Int?, Int?> {
            val match = Regex("""(?:alac|stereo|audio)[-_](\d{5,6})[-_](\d{2})""").find(text)
            if (match != null) {
                return match.groupValues[1].toIntOrNull() to match.groupValues[2].toIntOrNull()
            }
            val rateOnly = Regex("""\b(44100|48000|88200|96000|176400|192000)\b""").find(text)
                ?.groupValues?.get(1)?.toIntOrNull()
            val depthOnly = Regex("""\b(16|24)\b""").find(text)?.groupValues?.get(1)?.toIntOrNull()
            return rateOnly to depthOnly
        }

        private fun attrValue(line: String, key: String): String? {
            val quoted = Regex("""$key="([^"]*)"""").find(line)?.groupValues?.get(1)
            if (quoted != null) return quoted
            return Regex("""$key=([^,\s]+)""").find(line)?.groupValues?.get(1)
        }

        private fun attrInt(line: String, key: String): Int? =
            attrValue(line, key)?.toIntOrNull()

        private fun resolveUrl(baseUrl: String, relative: String): String =
            runCatching { URI(baseUrl).resolve(relative).toString() }.getOrDefault(relative)
    }
}
