package com.music.bitchord.data.discord

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Matrix
import android.graphics.Paint
import android.media.MediaMetadataRetriever
import android.os.Build
import android.util.LruCache
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.Http
import com.music.bitchord.data.canvas.CanvasRepository
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.artworkAt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.OutputStream
import java.util.Locale
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * Converts a track's looping Canvas preview (MP4) — or, when a track has no
 * MP4 Canvas, its album cover art — into a compact animated GIF89a and uploads
 * it to get a direct `https://...gif` URL that Discord's Rich Presence
 * external-assets proxy animates inside the presence card.
 *
 * Results are cached in-memory by track ID and source URL so repeated plays
 * never re-encode or re-upload the same artwork.
 */
object DiscordGifConverter {

    private const val TAG = "DiscordGifConverter"
    private const val FRAME_SIZE = 160
    private const val FRAME_COUNT = 8
    private const val FRAME_DELAY_CS = 11 // 110ms (~9 fps, ~70-90 KB compact GIF)
    private const val CANVAS_LOOKUP_TIMEOUT_MS = 4_500L
    private const val MAX_CLIP_BYTES = 10L * 1024 * 1024
    private const val MAX_HLS_SEGMENTS = 4
    private const val MAX_ART_BYTES = 5L * 1024 * 1024
    private const val MAX_DURATION_US = 3_600_000L
    private const val FAILURE_COOLDOWN_MS = 60_000L
    private const val BROWSER_USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 Chrome/120.0.0.0 Safari/537.36"

    private val gifClient: OkHttpClient by lazy {
        Http.transportClient.newBuilder()
            .connectTimeout(8, TimeUnit.SECONDS)
            .readTimeout(12, TimeUnit.SECONDS)
            .writeTimeout(12, TimeUnit.SECONDS)
            .build()
    }

    private val urlCache = LruCache<String, String>(96)
    private val videoSongCache = LruCache<String, String>(96)
    private val failedUrls = LruCache<String, Long>(96)
    private val mutex = Mutex()
    @Volatile
    private var sxcuCooldownUntilMs = 0L

    private fun isCoolingOff(key: String): Boolean {
        val failedAt = failedUrls.get(key) ?: return false
        if (System.currentTimeMillis() - failedAt < FAILURE_COOLDOWN_MS) return true
        failedUrls.remove(key)
        return false
    }

    fun cachedGifUrl(key: String?): String? =
        key?.let { urlCache.get(it) }

    fun hasVideoGifForSong(song: Song): Boolean =
        song.videoId.isNotBlank() && videoSongCache.get(song.videoId) != null

    fun cachedGifUrlForSong(song: Song): String? {
        if (song.videoId.isNotBlank()) {
            videoSongCache.get(song.videoId)?.let { return it }
            // If a Canvas video is already known for this track, don't serve a
            // previously cached static-cover GIF so the video GIF can upgrade it.
            if (CanvasRepository.cached(song) == null) {
                urlCache.get(songCacheKey(song.videoId))?.let { return it }
            }
        }
        if (CanvasRepository.cached(song) != null) return null
        val coverUrl = coverSourceUrl(song)
        return coverUrl?.let { urlCache.get(coverCacheKey(it)) }
    }

    private fun songCacheKey(videoId: String): String = "song:$videoId"
    private fun coverCacheKey(url: String): String = "cover:$url"

    private fun coverSourceUrl(song: Song): String? =
        (song.artworkAt(480) ?: song.thumbnailUrl)?.takeIf {
            it.startsWith("https://") || it.startsWith("http://")
        }

    suspend fun resolveGifUrl(context: Context, song: Song): String? = withContext(Dispatchers.IO) {
        try {
            if (song.videoId.isNotBlank()) {
                videoSongCache.get(song.videoId)?.let { return@withContext it }
            }

            val cachedCanvas = CanvasRepository.cached(song)
            val coverUrl = coverSourceUrl(song)
            val coverKey = coverUrl?.let(::coverCacheKey)

            var prefetchedCover: Bitmap? = null
            val canvas = if (cachedCanvas != null) {
                cachedCanvas
            } else {
                // Race Canvas lookup (up to 4.5s) alongside cover bitmap fetch so
                // tracks with a Canvas video always win while non-Canvas tracks
                // already have their cover bitmap decoded and ready.
                coroutineScope {
                    val canvasJob = async {
                        withTimeoutOrNull(CANVAS_LOOKUP_TIMEOUT_MS) {
                            runCatching { CanvasRepository.canvasFor(song) }.getOrNull()
                        }
                    }
                    val coverJob = async {
                        if (coverUrl != null && (coverKey == null || !isCoolingOff(coverKey))) {
                            loadCoverBitmapFast(context, song, coverUrl)
                        } else {
                            null
                        }
                    }
                    val resolvedCanvas = canvasJob.await()
                    val canvasUrls = resolvedCanvas?.let(::candidateVideoUrls).orEmpty()
                    if (canvasUrls.isEmpty()) {
                        prefetchedCover = coverJob.await()
                    } else {
                        coverJob.cancel()
                        runCatching { coverJob.getCompleted()?.recycle() }
                    }
                    resolvedCanvas
                }
            }

            // 1. Prefer track's Canvas video / GIF (MP4, GIF, WebP, or HLS .m3u8) whenever available.
            val canvasCandidates = canvas?.let(::candidateVideoUrls).orEmpty()
            for (canvasSourceUrl in canvasCandidates) {
                val lower = canvasSourceUrl.substringBefore('?').lowercase(Locale.ROOT)
                if (lower.endsWith(".gif") || lower.endsWith(".webp")) {
                    prefetchedCover?.let { if (!it.isRecycled) it.recycle() }
                    if (song.videoId.isNotBlank()) {
                        videoSongCache.put(song.videoId, canvasSourceUrl)
                        urlCache.put(songCacheKey(song.videoId), canvasSourceUrl)
                    }
                    return@withContext canvasSourceUrl
                }
                urlCache.get(canvasSourceUrl)?.let { cached ->
                    prefetchedCover?.let { if (!it.isRecycled) it.recycle() }
                    if (song.videoId.isNotBlank()) {
                        videoSongCache.put(song.videoId, cached)
                        urlCache.put(songCacheKey(song.videoId), cached)
                    }
                    return@withContext cached
                }
                if (!isCoolingOff(canvasSourceUrl)) {
                    val uploaded = convertWithLock(canvasSourceUrl) {
                        val clipFile = downloadTempClip(context.cacheDir, canvasSourceUrl) ?: return@convertWithLock null
                        try {
                            val frames = extractSquareFrames(clipFile)
                            if (frames.isEmpty()) return@convertWithLock null
                            val gifBytes = try {
                                encodeAnimatedGif(frames, FRAME_SIZE, FRAME_SIZE, FRAME_DELAY_CS)
                            } finally {
                                frames.forEach { if (!it.isRecycled) it.recycle() }
                            }
                            uploadGif(gifBytes)
                        } finally {
                            clipFile.delete()
                        }
                    }
                    if (!uploaded.isNullOrBlank()) {
                        prefetchedCover?.let { if (!it.isRecycled) it.recycle() }
                        if (song.videoId.isNotBlank()) {
                            videoSongCache.put(song.videoId, uploaded)
                            urlCache.put(songCacheKey(song.videoId), uploaded)
                        }
                        return@withContext uploaded
                    }
                }
            }

            // 2. Fallback: convert the album cover art itself into a pure animated GIF.
            if (coverUrl == null || coverKey == null) {
                prefetchedCover?.let { if (!it.isRecycled) it.recycle() }
                return@withContext null
            }
            urlCache.get(coverKey)?.let { cached ->
                prefetchedCover?.let { if (!it.isRecycled) it.recycle() }
                if (song.videoId.isNotBlank()) urlCache.put(songCacheKey(song.videoId), cached)
                return@withContext cached
            }
            if (isCoolingOff(coverKey)) {
                prefetchedCover?.let { if (!it.isRecycled) it.recycle() }
                return@withContext null
            }

            val uploadedCoverGif = convertWithLock(coverKey) {
                val rawCover = prefetchedCover?.takeIf { !it.isRecycled }
                    ?: loadCoverBitmapFast(context, song, coverUrl)
                    ?: return@convertWithLock null
                prefetchedCover = null
                val frames = try {
                    animateCoverBitmap(rawCover)
                } finally {
                    if (!rawCover.isRecycled) rawCover.recycle()
                }
                if (frames.isEmpty()) return@convertWithLock null
                val gifBytes = try {
                    encodeAnimatedGif(frames, FRAME_SIZE, FRAME_SIZE, FRAME_DELAY_CS)
                } finally {
                    frames.forEach { if (!it.isRecycled) it.recycle() }
                }
                uploadGif(gifBytes)
            }
            prefetchedCover?.let { if (!it.isRecycled) it.recycle() }
            if (!uploadedCoverGif.isNullOrBlank() && song.videoId.isNotBlank()) {
                urlCache.put(songCacheKey(song.videoId), uploadedCoverGif)
            }
            uploadedCoverGif
        } catch (t: Throwable) {
            Log.d(TAG, "GIF pipeline aborted cleanly: ${t.message}")
            null
        }
    }

    private suspend fun convertWithLock(
        cacheKey: String,
        block: suspend () -> String?,
    ): String? = mutex.withLock {
        urlCache.get(cacheKey)?.let { return@withLock it }
        if (isCoolingOff(cacheKey)) return@withLock null

        val uploaded = runCatching { block() }
            .onFailure { Log.d(TAG, "GIF conversion failed ($cacheKey): ${it.message}") }
            .getOrNull()

        if (!uploaded.isNullOrBlank()) {
            failedUrls.remove(cacheKey)
            urlCache.put(cacheKey, uploaded)
            uploaded
        } else {
            failedUrls.put(cacheKey, System.currentTimeMillis())
            null
        }
    }

    internal fun candidateVideoUrls(canvas: com.music.bitchord.data.canvas.CanvasArtwork): List<String> =
        listOfNotNull(
            canvas.url.takeIf { it.startsWith("http") },
            canvas.fallbackUrl?.takeIf { it.startsWith("http") },
            canvas.portraitUrl?.takeIf { it.startsWith("http") },
        ).distinct()

    internal data class ParsedHlsPlaylist(
        val variantUrls: List<String>,
        val initSegmentUrl: String?,
        val mediaSegmentUrls: List<String>,
    )

    internal fun parseHlsPlaylist(baseUrl: String, text: String): ParsedHlsPlaylist {
        val base = baseUrl.toHttpUrlOrNull()
        fun resolve(ref: String): String {
            val cleaned = ref.trim().trim('"')
            return base?.resolve(cleaned)?.toString() ?: cleaned
        }

        val lines = text.lines()
        val variants = mutableListOf<Pair<Int, String>>()
        var initUri: String? = null
        val segments = mutableListOf<String>()

        var pendingBandwidth = 0
        var expectSegment = false
        for (raw in lines) {
            val line = raw.trim()
            if (line.isEmpty()) continue
            when {
                line.startsWith("#EXT-X-STREAM-INF:") -> {
                    val bw = Regex("""BANDWIDTH=(\d+)""").find(line)?.groupValues?.get(1)?.toIntOrNull() ?: 0
                    pendingBandwidth = bw
                }
                line.startsWith("#EXT-X-MAP:") -> {
                    val uri = Regex("""URI="([^"]+)"""").find(line)?.groupValues?.get(1)
                    if (!uri.isNullOrBlank()) initUri = resolve(uri)
                }
                line.startsWith("#EXTINF:") -> {
                    expectSegment = true
                }
                line.startsWith("#") -> Unit
                pendingBandwidth > 0 -> {
                    variants += pendingBandwidth to resolve(line)
                    pendingBandwidth = 0
                }
                expectSegment -> {
                    segments += resolve(line)
                    expectSegment = false
                }
            }
        }

        val orderedVariants = variants
            .sortedBy { it.first }
            .map { it.second }
            .ifEmpty {
                // Handle simple master playlists without BANDWIDTH parsed
                lines.asSequence()
                    .map { it.trim() }
                    .filter { it.isNotEmpty() && !it.startsWith("#") && it.contains(".m3u8", ignoreCase = true) }
                    .map(::resolve)
                    .toList()
            }

        return ParsedHlsPlaylist(
            variantUrls = orderedVariants,
            initSegmentUrl = initUri,
            mediaSegmentUrls = segments,
        )
    }

    private fun downloadTempClip(cacheDir: File, url: String): File? {
        val cleanPath = url.substringBefore('?').lowercase(Locale.ROOT)
        if (cleanPath.endsWith(".m3u8")) {
            return downloadHlsToTempClip(cacheDir, url)
        }
        val req = Request.Builder().url(url).get().build()
        gifClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body ?: return null
            val contentLength = body.contentLength()
            if (contentLength > MAX_CLIP_BYTES) return null

            val outFile = File.createTempFile("vers_rpc_", ".mp4", cacheDir)
            body.byteStream().use { input ->
                outFile.outputStream().use { output ->
                    val buf = ByteArray(16 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        if (total > MAX_CLIP_BYTES) {
                            outFile.delete()
                            return null
                        }
                        output.write(buf, 0, n)
                    }
                }
            }
            return outFile
        }
    }

    private fun downloadHlsToTempClip(cacheDir: File, playlistUrl: String): File? {
        fun fetchText(u: String): String? {
            val req = Request.Builder().url(u).get().build()
            return gifClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return null
                val bytes = resp.body?.bytes() ?: return null
                if (bytes.size > 512 * 1024) return null
                String(bytes, Charsets.UTF_8)
            }
        }

        val rootText = fetchText(playlistUrl) ?: return null
        val rootParsed = parseHlsPlaylist(playlistUrl, rootText)
        val (mediaParsed, targetMediaUrl) = if (rootParsed.variantUrls.isNotEmpty()) {
            // Pick middle/compact variant so frames decode fast without downloading 4K video
            val chosen = rootParsed.variantUrls[rootParsed.variantUrls.size / 2]
            val mediaText = fetchText(chosen) ?: return null
            parseHlsPlaylist(chosen, mediaText) to chosen
        } else {
            rootParsed to playlistUrl
        }

        val segmentUrls = mediaParsed.mediaSegmentUrls.take(MAX_HLS_SEGMENTS)
        if (segmentUrls.isEmpty()) return null

        val isFmp4 = mediaParsed.initSegmentUrl != null ||
            segmentUrls.first().substringBefore('?').lowercase(Locale.ROOT).let {
                it.endsWith(".mp4") || it.endsWith(".m4s")
            }
        val suffix = if (isFmp4) ".mp4" else ".ts"
        val outFile = File.createTempFile("vers_rpc_hls_", suffix, cacheDir)

        var totalBytes = 0L
        val parts = listOfNotNull(mediaParsed.initSegmentUrl) + segmentUrls
        try {
            outFile.outputStream().use { output ->
                val buf = ByteArray(16 * 1024)
                for (partUrl in parts) {
                    val req = Request.Builder()
                        .url(partUrl)
                        .header("Referer", targetMediaUrl)
                        .get()
                        .build()
                    gifClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            outFile.delete()
                            return null
                        }
                        val stream = resp.body?.byteStream() ?: run {
                            outFile.delete()
                            return null
                        }
                        stream.use { input ->
                            while (true) {
                                val n = input.read(buf)
                                if (n <= 0) break
                                totalBytes += n
                                if (totalBytes > MAX_CLIP_BYTES) {
                                    outFile.delete()
                                    return null
                                }
                                output.write(buf, 0, n)
                            }
                        }
                    }
                }
            }
            return outFile
        } catch (t: Throwable) {
            outFile.delete()
            return null
        }
    }

    private fun extractSquareFrames(file: File): List<Bitmap> {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(file.absolutePath)
            val durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull()?.coerceAtLeast(500L) ?: 3_000L
            val spanUs = minOf(durationMs * 1000L, MAX_DURATION_US)
            val stepUs = spanUs / FRAME_COUNT

            val bitmaps = ArrayList<Bitmap>(FRAME_COUNT)
            for (i in 0 until FRAME_COUNT) {
                val timeUs = (i * stepUs).coerceAtLeast(0L)
                val raw = retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST)
                    ?: continue
                val squared = centerCropAndScale(raw, FRAME_SIZE)
                if (squared !== raw) raw.recycle()
                bitmaps.add(squared)
            }
            bitmaps
        } finally {
            runCatching { retriever.release() }
        }
    }

    private fun centerCropAndScale(src: Bitmap, size: Int): Bitmap {
        val soft = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && src.config == Bitmap.Config.HARDWARE) {
            src.copy(Bitmap.Config.ARGB_8888, false)
                ?: return Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        } else {
            src
        }
        var result: Bitmap? = null
        try {
            val w = soft.width.coerceAtLeast(1)
            val h = soft.height.coerceAtLeast(1)
            val side = minOf(w, h)
            val x = (w - side) / 2
            val y = (h - side) / 2
            val cropped = Bitmap.createBitmap(soft, x, y, side, side)
            result = if (cropped.width != size || cropped.height != size) {
                Bitmap.createScaledBitmap(cropped, size, size, true).also {
                    if (it !== cropped && cropped !== soft) cropped.recycle()
                }
            } else if (cropped === soft) {
                cropped.copy(Bitmap.Config.ARGB_8888, false)
                    ?: Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            } else {
                cropped
            }
            return result
        } finally {
            if (soft !== src && soft !== result && !soft.isRecycled) soft.recycle()
        }
    }

    private suspend fun loadCoverBitmapFast(context: Context, song: Song, fallbackUrl: String): Bitmap? {
        val loader = runCatching { SingletonImageLoader.get(context) }.getOrNull()
        if (loader != null) {
            val cachedCandidates = listOfNotNull(
                song.artworkAt(480),
                song.artworkAt(256),
                song.thumbnailUrl,
            ).distinct()
            for (candidate in cachedCandidates) {
                val req = ImageRequest.Builder(context)
                    .data(candidate)
                    .size(FRAME_SIZE * 2)
                    .allowHardware(false)
                    .networkCachePolicy(CachePolicy.DISABLED)
                    .build()
                val bmp = runCatching { (loader.execute(req) as? SuccessResult)?.image?.toBitmap() }.getOrNull()
                if (bmp != null && !bmp.isRecycled) {
                    return bmp.copy(Bitmap.Config.ARGB_8888, false)
                }
            }
        }
        return downloadCoverBitmap(fallbackUrl)
            ?: song.thumbnailUrl?.takeIf {
                it != fallbackUrl && (it.startsWith("https://") || it.startsWith("http://"))
            }?.let(::downloadCoverBitmap)
    }

    private fun downloadCoverBitmap(url: String): Bitmap? {
        val req = Request.Builder().url(url).get().build()
        gifClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            val body = resp.body ?: return null
            val len = body.contentLength()
            if (len > MAX_ART_BYTES) return null
            val rawBytes = body.bytes()
            if (rawBytes.size > MAX_ART_BYTES) return null

            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, bounds)
            val maxDim = maxOf(bounds.outWidth, bounds.outHeight)
            var sample = 1
            while (maxDim / sample > 512) sample *= 2

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sample
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            return BitmapFactory.decodeByteArray(rawBytes, 0, rawBytes.size, opts)
        }
    }

    /**
     * Turns a static album cover bitmap into a pure, clean animated GIF
     * with smooth breathing Ken Burns motion and no overlays or badges.
     */
    private fun animateCoverBitmap(raw: Bitmap): List<Bitmap> {
        val base = centerCropAndScale(raw, FRAME_SIZE)
        val half = FRAME_SIZE / 2f
        val drawPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        val matrix = Matrix()
        val frames = ArrayList<Bitmap>(FRAME_COUNT)

        try {
            for (i in 0 until FRAME_COUNT) {
                val frame = Bitmap.createBitmap(FRAME_SIZE, FRAME_SIZE, Bitmap.Config.ARGB_8888)
                val canvas = Canvas(frame)
                val phase = i.toFloat() / FRAME_COUNT
                val angle = 2.0 * PI * phase
                val breath = 0.5f * (1f - cos(angle).toFloat())
                val scale = 1.045f + 0.055f * breath
                val driftX = sin(angle).toFloat() * 1.4f
                val driftY = cos(angle).toFloat() * 1.1f

                matrix.reset()
                matrix.setScale(scale, scale, half, half)
                matrix.postTranslate(driftX, driftY)
                canvas.drawBitmap(base, matrix, drawPaint)

                frames.add(frame)
            }
        } catch (t: Throwable) {
            frames.forEach { if (!it.isRecycled) it.recycle() }
            throw t
        } finally {
            if (base !== raw && !base.isRecycled) base.recycle()
        }
        return frames
    }

    private fun uploadGif(bytes: ByteArray): String? {
        val now = System.currentTimeMillis()
        if (now < sxcuCooldownUntilMs) {
            Log.d(TAG, "Skipping sxcu.net upload during rate-limit cooldown")
            return null
        }

        // sxcu.net (Cloudflare CDN, direct https://sxcu.net/<id>.gif with image/gif MIME type).
        runCatching {
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart("noembed", "")
                .addFormDataPart("file", "vers_preview.gif", bytes.toRequestBody("image/gif".toMediaType()))
                .build()
            val req = Request.Builder()
                .url("https://sxcu.net/api/files/create")
                .header("User-Agent", BROWSER_USER_AGENT)
                .post(body)
                .build()
            gifClient.newCall(req).execute().use { resp ->
                val remaining = resp.header("X-RateLimit-Remaining")?.toIntOrNull()
                val resetAfterSec = resp.header("X-RateLimit-Reset-After")?.toLongOrNull() ?: 60L
                if (resp.code == 429 || (remaining != null && remaining <= 0)) {
                    sxcuCooldownUntilMs = System.currentTimeMillis() + (resetAfterSec.coerceIn(5L, 120L) * 1000L)
                }
                val raw = resp.body?.string()?.trim()
                if (resp.isSuccessful && !raw.isNullOrBlank()) {
                    val directUrl = JSONObject(raw).optString("url")
                    if (directUrl.startsWith("https://")) {
                        return directUrl
                    }
                }
                Log.d(TAG, "sxcu.net upload rejected (${resp.code}): $raw")
            }
        }.onFailure {
            Log.d(TAG, "sxcu.net upload failed: ${it.message}")
        }
        return null
    }

    /**
     * Fast pure-Kotlin GIF89a encoder using a per-cover adaptive 256-color
     * Median-Cut global color table + 4x4 Bayer ordered dithering for crisp,
     * true-to-cover artwork colors with minimal encoding overhead.
     */
    private fun encodeAnimatedGif(
        frames: List<Bitmap>,
        width: Int,
        height: Int,
        delayCs: Int,
    ): ByteArray {
        val validFrames = frames.filter { !it.isRecycled && it.width == width && it.height == height }
        if (validFrames.isEmpty()) error("No valid GIF frames to encode")

        val pixels = IntArray(width * height)
        validFrames.first().getPixels(pixels, 0, width, 0, 0, width, height)
        val palette = buildAdaptivePalette(pixels)
        val lut = IntArray(4096) { -1 }

        val out = ByteArrayOutputStream(validFrames.size * 18_000)

        // Header: GIF89a
        out.write("GIF89a".toByteArray(Charsets.US_ASCII))
        // Logical Screen Descriptor
        writeShort(out, width)
        writeShort(out, height)
        out.write(0xF7) // Global Color Table flag=1, color res=7 (8-bit), sort=0, size=7 (256 colors)
        out.write(0)    // Background color index
        out.write(0)    // Pixel aspect ratio

        // Global Color Table (256 RGB entries = 768 bytes)
        for (i in 0 until 256) {
            val rgb = palette[i]
            out.write((rgb shr 16) and 0xFF)
            out.write((rgb shr 8) and 0xFF)
            out.write(rgb and 0xFF)
        }

        // Netscape 2.0 Application Extension (infinite loop)
        out.write(0x21)
        out.write(0xFF)
        out.write(11)
        out.write("NETSCAPE2.0".toByteArray(Charsets.US_ASCII))
        out.write(3)
        out.write(1)
        writeShort(out, 0) // loop forever
        out.write(0)

        val indices = ByteArray(width * height)
        val lzw = LzwEncoder()

        for (bmp in validFrames) {
            bmp.getPixels(pixels, 0, width, 0, 0, width, height)
            var idx = 0
            for (y in 0 until height) {
                val bayerRow = (y and 3) shl 2
                for (x in 0 until width) {
                    val dither = BAYER_4X4[bayerRow or (x and 3)]
                    val c = pixels[idx]
                    val r = (((c shr 16) and 0xFF) + dither).coerceIn(0, 255)
                    val g = (((c shr 8) and 0xFF) + dither).coerceIn(0, 255)
                    val b = ((c and 0xFF) + dither).coerceIn(0, 255)
                    val cell = ((r and 0xF0) shl 4) or (g and 0xF0) or (b ushr 4)
                    var palIdx = lut[cell]
                    if (palIdx < 0) {
                        palIdx = nearestPaletteIndex(palette, r, g, b)
                        lut[cell] = palIdx
                    }
                    indices[idx++] = palIdx.toByte()
                }
            }

            // Graphic Control Extension
            out.write(0x21)
            out.write(0xF9)
            out.write(4)
            out.write(0x04) // disposal=1 (do not dispose)
            writeShort(out, delayCs)
            out.write(0) // transparent index unused
            out.write(0)

            // Image Descriptor
            out.write(0x2C)
            writeShort(out, 0)
            writeShort(out, 0)
            writeShort(out, width)
            writeShort(out, height)
            out.write(0) // no local color table

            // LZW Image Data (minimum code size = 8 for 256-color table)
            lzw.encode(indices, out)
        }

        out.write(0x3B) // GIF Trailer
        return out.toByteArray()
    }

    private fun buildAdaptivePalette(pixels: IntArray): IntArray {
        val sampleStep = (pixels.size / 1024).coerceAtLeast(1)
        val samples = ArrayList<Int>(1024)
        var i = 0
        while (i < pixels.size) {
            samples.add(pixels[i] and 0xFFFFFF)
            i += sampleStep
        }
        if (samples.isEmpty()) return IntArray(256)

        val buckets = ArrayList<IntArray>(256)
        buckets.add(samples.toIntArray())
        while (buckets.size < 256) {
            var bestIdx = -1
            var bestSpan = 0
            var bestChannel = 0
            for (bIdx in buckets.indices) {
                val arr = buckets[bIdx]
                if (arr.size < 2) continue
                var minR = 255; var maxR = 0
                var minG = 255; var maxG = 0
                var minB = 255; var maxB = 0
                for (c in arr) {
                    val r = (c shr 16) and 0xFF
                    val g = (c shr 8) and 0xFF
                    val b = c and 0xFF
                    if (r < minR) minR = r; if (r > maxR) maxR = r
                    if (g < minG) minG = g; if (g > maxG) maxG = g
                    if (b < minB) minB = b; if (b > maxB) maxB = b
                }
                val spanR = maxR - minR
                val spanG = maxG - minG
                val spanB = maxB - minB
                val span = maxOf(spanR, spanG, spanB)
                if (span > bestSpan) {
                    bestSpan = span
                    bestIdx = bIdx
                    bestChannel = when (span) {
                        spanG -> 8
                        spanR -> 16
                        else -> 0
                    }
                }
            }
            if (bestIdx < 0 || bestSpan == 0) break
            val target = buckets.removeAt(bestIdx)
            val counts = IntArray(256)
            for (c in target) counts[(c shr bestChannel) and 0xFF]++
            val offsets = IntArray(256)
            var sum = 0
            for (v in 0 until 256) {
                offsets[v] = sum
                sum += counts[v]
            }
            val sorted = IntArray(target.size)
            for (c in target) {
                val ch = (c shr bestChannel) and 0xFF
                sorted[offsets[ch]++] = c
            }
            val mid = sorted.size / 2
            buckets.add(sorted.copyOfRange(0, mid))
            buckets.add(sorted.copyOfRange(mid, sorted.size))
        }

        val palette = IntArray(256)
        for (bIdx in buckets.indices) {
            val arr = buckets[bIdx]
            var sumR = 0L; var sumG = 0L; var sumB = 0L
            for (c in arr) {
                sumR += (c shr 16) and 0xFF
                sumG += (c shr 8) and 0xFF
                sumB += c and 0xFF
            }
            val n = arr.size.coerceAtLeast(1)
            palette[bIdx] = (((sumR / n).toInt() and 0xFF) shl 16) or
                (((sumG / n).toInt() and 0xFF) shl 8) or
                ((sumB / n).toInt() and 0xFF)
        }
        return palette
    }

    private fun nearestPaletteIndex(palette: IntArray, r: Int, g: Int, b: Int): Int {
        var bestIdx = 0
        var bestDist = Int.MAX_VALUE
        for (i in palette.indices) {
            val p = palette[i]
            val dr = r - ((p shr 16) and 0xFF)
            val dg = g - ((p shr 8) and 0xFF)
            val db = b - (p and 0xFF)
            val dist = dr * dr + dg * dg + db * db
            if (dist < bestDist) {
                bestDist = dist
                bestIdx = i
                if (dist == 0) break
            }
        }
        return bestIdx
    }

    private val BAYER_4X4 = intArrayOf(
        -7, 1, -5, 3,
        5, -3, 7, -1,
        -4, 4, -6, 2,
        8, 0, 6, -2,
    )

    private fun writeShort(out: OutputStream, value: Int) {
        out.write(value and 0xFF)
        out.write((value shr 8) and 0xFF)
    }

    private class LzwEncoder {
        private val tableSize = 5003
        private val htab = IntArray(tableSize)
        private val codetab = IntArray(tableSize)
        private val packet = ByteArray(256)

        private var curAccum = 0
        private var curBits = 0
        private var aCount = 0
        private var nBits = 9
        private var maxCode = 511
        private var freeEnt = 0
        private var clearFlag = false

        fun encode(pixels: ByteArray, out: OutputStream) {
            out.write(8) // initial code size
            curAccum = 0
            curBits = 0
            aCount = 0
            compress(pixels, out)
            out.write(0) // block terminator
        }

        private fun compress(pixels: ByteArray, out: OutputStream) {
            val clearCode = 1 shl 8
            val eofCode = clearCode + 1
            freeEnt = clearCode + 2
            clearFlag = false
            nBits = 9
            maxCode = (1 shl nBits) - 1
            htab.fill(-1)

            output(clearCode, out)
            if (pixels.isEmpty()) {
                output(eofCode, out)
                flushChar(out)
                return
            }

            var ent = pixels[0].toInt() and 0xFF
            for (idx in 1 until pixels.size) {
                val c = pixels[idx].toInt() and 0xFF
                val fcode = (c shl 12) + ent
                var i = (c shl 4) xor ent

                if (htab[i] == fcode) {
                    ent = codetab[i]
                    continue
                } else if (htab[i] >= 0) {
                    var disp = tableSize - i
                    if (i == 0) disp = 1
                    var found = false
                    while (true) {
                        i -= disp
                        if (i < 0) i += tableSize
                        if (htab[i] == fcode) {
                            ent = codetab[i]
                            found = true
                            break
                        }
                        if (htab[i] < 0) break
                    }
                    if (found) continue
                }

                output(ent, out)
                ent = c
                if (freeEnt < 4096) {
                    codetab[i] = freeEnt++
                    htab[i] = fcode
                } else {
                    htab.fill(-1)
                    freeEnt = clearCode + 2
                    clearFlag = true
                    output(clearCode, out)
                }
            }

            output(ent, out)
            output(eofCode, out)
            flushChar(out)
        }

        private fun output(code: Int, out: OutputStream) {
            curAccum = curAccum and ((1 shl curBits) - 1)
            if (curBits > 0) curAccum = curAccum or (code shl curBits)
            else curAccum = code
            curBits += nBits

            while (curBits >= 8) {
                charOut((curAccum and 0xFF).toByte(), out)
                curAccum = curAccum shr 8
                curBits -= 8
            }

            if (freeEnt > maxCode || clearFlag) {
                if (clearFlag) {
                    nBits = 9
                    maxCode = (1 shl nBits) - 1
                    clearFlag = false
                } else {
                    nBits++
                    maxCode = if (nBits == 12) 4096 else (1 shl nBits) - 1
                }
            }

            if (code == 257) {
                while (curBits > 0) {
                    charOut((curAccum and 0xFF).toByte(), out)
                    curAccum = curAccum shr 8
                    curBits -= 8
                }
                flushChar(out)
            }
        }

        private fun charOut(c: Byte, out: OutputStream) {
            packet[aCount++] = c
            if (aCount >= 254) flushChar(out)
        }

        private fun flushChar(out: OutputStream) {
            if (aCount > 0) {
                out.write(aCount)
                out.write(packet, 0, aCount)
                aCount = 0
            }
        }
    }
}
