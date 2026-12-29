package com.music.bitchord.data.stats

import android.content.Context
import android.util.Log
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.spotify.SpotifyCatalogRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.YearMonth
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.Locale

/**
 * Mirrors the signed-in listener's real Spotify listening history, top tracks,
 * top artists (with Spotify genre taxonomy), and recently played timestamps into
 * read-only per-month Replay buckets alongside [ListeningStats] local plays.
 *
 * Stored separately under `files/listening_spotify/` so re-syncing replaces the
 * Spotify snapshot cleanly without inflating or duplicating device-local totals.
 */
object SpotifyReplaySync {

    private const val TAG = "SpotifyReplaySync"
    private const val DIRECTORY = "listening_spotify"
    private const val META_FILE = "sync_meta.txt"
    private const val AUTO_SYNC_INTERVAL_MS = 6L * 3_600_000L

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private lateinit var root: File
    private val lock = Any()
    private val syncMutex = Mutex()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private val _syncing = MutableStateFlow(false)
    val syncing: StateFlow<Boolean> = _syncing.asStateFlow()

    private val _lastSyncedMs = MutableStateFlow(0L)
    val lastSyncedMs: StateFlow<Long> = _lastSyncedMs.asStateFlow()

    private val _summaryText = MutableStateFlow<String?>(null)
    val summaryText: StateFlow<String?> = _summaryText.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    private val ready: Boolean get() = this::root.isInitialized

    fun init(context: Context) {
        root = File(context.filesDir, DIRECTORY)
        readMeta()
    }

    fun months(): Set<YearMonth> = synchronized(lock) {
        if (!ready || !root.exists()) return emptySet()
        root.listFiles().orEmpty()
            .mapNotNull { f ->
                f.name.removeSuffix(".json").takeIf { it != f.name }
                    ?.let { runCatching { YearMonth.parse(it) }.getOrNull() }
            }
            .toSet()
    }

    fun bucket(month: String): StoredBucket? = synchronized(lock) {
        if (!ready) return null
        val file = File(root, "$month.json")
        if (!file.exists()) return null
        runCatching { json.decodeFromString(StoredBucket.serializer(), file.readText()) }
            .onFailure { Log.w(TAG, "Discarding unreadable Spotify bucket $month", it) }
            .getOrNull()
    }

    fun syncIfNeeded(force: Boolean = false) {
        if (!ready) return
        val elapsed = System.currentTimeMillis() - _lastSyncedMs.value
        if (!force && _lastSyncedMs.value > 0L && elapsed < AUTO_SYNC_INTERVAL_MS && months().isNotEmpty()) {
            return
        }
        scope.launch {
            sync(force = force)
        }
    }

    suspend fun sync(force: Boolean = false): Result<Unit> = withContext(Dispatchers.IO) {
        if (!ready) return@withContext Result.failure(IllegalStateException("SpotifyReplaySync not initialized"))
        syncMutex.withLock {
            val elapsed = System.currentTimeMillis() - _lastSyncedMs.value
            if (!force && _lastSyncedMs.value > 0L && elapsed < AUTO_SYNC_INTERVAL_MS && months().isNotEmpty()) {
                return@withLock Result.success(Unit)
            }
            _syncing.value = true
            _lastError.value = null
            try {
                val snap = SpotifyCatalogRepository.listeningSnapshot().getOrThrow()

                // Seed artist portraits, Spotify Artist browseIds, and real Spotify genre tags.
                val seenArtistSeed = HashSet<String>()
                (snap.shortArtists + snap.mediumArtists + snap.longArtists).forEach { artist ->
                    if (seenArtistSeed.add(artist.name.lowercase(Locale.ROOT))) {
                        ArtistFacts.seedSpotify(
                            artist = artist.name,
                            browseId = SpotifyCatalogRepository.artistBrowseId(artist.id),
                            imageUrl = artist.thumbnailUrl,
                            rawGenres = artist.genres,
                        )
                    }
                }
                snap.fallbackArtists.forEach { card ->
                    if (seenArtistSeed.add(card.title.lowercase(Locale.ROOT))) {
                        ArtistFacts.seedSpotify(
                            artist = card.title,
                            browseId = card.browseId,
                            imageUrl = card.thumbnailUrl,
                            rawGenres = emptyList(),
                        )
                    }
                }

                val zone = ZoneId.systemDefault()
                val now = YearMonth.now(zone)
                val today = LocalDate.now(zone)
                val midMonth = if (now.monthValue >= 2) now.minusMonths(1) else now.minusYears(1)
                val longMonth = if (now.monthValue >= 4) now.minusMonths(3) else now.minusYears(1)

                val buckets = LinkedHashMap<YearMonth, StoredBucket>()

                val currentBucket = buildMonthBucket(
                    month = now,
                    rankedTracks = snap.shortTracks,
                    rankedArtists = snap.shortArtists,
                    fallbackArtists = snap.fallbackArtists,
                    recentPlays = snap.recentPlays,
                    zone = zone,
                    today = today,
                    baseWeightPlays = 24,
                )
                if (currentBucket.tracks.isNotEmpty() || currentBucket.artists.isNotEmpty()) {
                    buckets[now] = currentBucket
                }

                val midTracks = snap.mediumTracks.takeIf { it.isNotEmpty() }
                if (midMonth != now && (!midTracks.isNullOrEmpty() || snap.mediumArtists.isNotEmpty())) {
                    buckets[midMonth] = buildMonthBucket(
                        month = midMonth,
                        rankedTracks = midTracks.orEmpty(),
                        rankedArtists = snap.mediumArtists,
                        fallbackArtists = emptyList(),
                        recentPlays = emptyList(),
                        zone = zone,
                        today = midMonth.atDay(15),
                        baseWeightPlays = 38,
                    )
                }

                val longTracks = snap.longTracks.takeIf { it.isNotEmpty() }
                if (longMonth != now && longMonth != midMonth && (!longTracks.isNullOrEmpty() || snap.longArtists.isNotEmpty())) {
                    buckets[longMonth] = buildMonthBucket(
                        month = longMonth,
                        rankedTracks = longTracks.orEmpty(),
                        rankedArtists = snap.longArtists,
                        fallbackArtists = emptyList(),
                        recentPlays = emptyList(),
                        zone = zone,
                        today = longMonth.atDay(15),
                        baseWeightPlays = 56,
                    )
                }

                writeBuckets(buckets)
                val syncedAt = System.currentTimeMillis()
                val trackCount = (snap.shortTracks + snap.mediumTracks + snap.longTracks + snap.recentPlays.map { it.song })
                    .distinctBy { it.videoId }.size
                val artistCount = (snap.shortArtists + snap.mediumArtists + snap.longArtists)
                    .distinctBy { it.id }.size.coerceAtLeast(snap.fallbackArtists.size)
                val summary = "$trackCount tracks · $artistCount artists"
                writeMeta(syncedAt, summary)
                ListeningStats.peersChanged()
                Log.d(TAG, "Synced Spotify listening buckets (${buckets.keys.joinToString()}): $summary")
                Result.success(Unit)
            } catch (t: Throwable) {
                Log.w(TAG, "Spotify Replay sync failed: ${t.message}")
                _lastError.value = t.message ?: "Sync failed"
                Result.failure(t)
            } finally {
                _syncing.value = false
            }
        }
    }

    private fun buildMonthBucket(
        month: YearMonth,
        rankedTracks: List<Song>,
        rankedArtists: List<SpotifyCatalogRepository.SpotifyTopArtist>,
        fallbackArtists: List<com.music.bitchord.data.model.ShelfItem>,
        recentPlays: List<SpotifyCatalogRepository.SpotifyRecentPlay>,
        zone: ZoneId,
        today: LocalDate,
        baseWeightPlays: Int,
    ): StoredBucket {
        val trackMap = LinkedHashMap<String, TrackEntry>()
        val artistMap = LinkedHashMap<String, NameEntry>()
        val albumMap = LinkedHashMap<String, NameEntry>()
        val hours = LongArray(24)
        val daysMs = HashMap<Int, Long>()
        val trackDays = HashMap<String, DayStats>()
        val artistDays = HashMap<String, DayStats>()
        val albumDays = HashMap<String, DayStats>()

        fun addDay(date: LocalDate, playedMs: Long, countsAsPlay: Boolean) {
            if (YearMonth.from(date) != month) return
            val dateStr = date.toString()
            daysMs[date.dayOfMonth] = (daysMs[date.dayOfMonth] ?: 0L) + playedMs
            trackDays.computeIfAbsent(dateStr) { DayStats() }.also {
                it.ms += playedMs
                if (countsAsPlay) it.plays++
            }
            artistDays.computeIfAbsent(dateStr) { DayStats() }.also {
                it.ms += playedMs
                if (countsAsPlay) it.plays++
            }
            albumDays.computeIfAbsent(dateStr) { DayStats() }.also {
                it.ms += playedMs
                if (countsAsPlay) it.plays++
            }
        }

        fun upsertTrack(song: Song, plays: Int, ms: Long, day: LocalDate?, playedAtMs: Long) {
            val existing = trackMap.getOrPut(song.videoId) {
                TrackEntry(
                    id = song.videoId,
                    title = song.title,
                    artist = song.artist,
                    album = song.albumName,
                    albumId = song.albumId,
                    artistId = song.artistId,
                    art = song.thumbnailUrl,
                )
            }
            existing.ms += ms
            existing.plays += plays
            if (playedAtMs > existing.last) existing.last = playedAtMs
            if (day != null && YearMonth.from(day) == month) {
                existing.days.computeIfAbsent(day.toString()) { DayStats() }.also {
                    it.ms += ms
                    it.plays += plays
                }
            }

            val leadArtist = ListeningStats.primaryArtist(song.artist) ?: song.artist
            if (leadArtist.isNotBlank()) {
                val ak = leadArtist.lowercase(Locale.ROOT)
                val ae = artistMap.getOrPut(ak) {
                    NameEntry(
                        name = leadArtist,
                        art = ArtistFacts.imageFor(leadArtist) ?: song.thumbnailUrl,
                        id = song.artistId ?: ArtistFacts.browseIdFor(leadArtist),
                    )
                }
                ae.ms += ms
                ae.plays += plays
                if (day != null && YearMonth.from(day) == month) {
                    ae.days.computeIfAbsent(day.toString()) { DayStats() }.also {
                        it.ms += ms
                        it.plays += plays
                    }
                }
            }

            val albumTitle = song.albumName?.trim()?.takeIf { it.isNotEmpty() }
            if (albumTitle != null) {
                val alk = "${albumTitle.lowercase(Locale.ROOT)}|${song.artist.lowercase(Locale.ROOT)}"
                val al = albumMap.getOrPut(alk) {
                    NameEntry(
                        name = albumTitle,
                        sub = song.artist,
                        art = song.thumbnailUrl,
                        id = song.albumId,
                    )
                }
                al.ms += ms
                al.plays += plays
                if (day != null && YearMonth.from(day) == month) {
                    al.days.computeIfAbsent(day.toString()) { DayStats() }.also {
                        it.ms += ms
                        it.plays += plays
                    }
                }
            }
        }

        // 1) Ranked top tracks (rank #1 highest plays/minutes -> preserves exact Spotify order).
        val defaultDay = if (YearMonth.from(today) == month) today else month.atDay(1)
        rankedTracks.forEachIndexed { idx, song ->
            val plays = (baseWeightPlays - (idx / 2)).coerceAtLeast(2)
            val durMs = durationMsOf(song.durationText).coerceAtLeast(180_000L)
            val totalMs = plays * durMs
            // Distribute day hits smoothly within the active month for weekly/monthly alignment.
            val dayOffset = if (YearMonth.from(today) == month) (idx % 6).toLong() else 0L
            val targetDay = defaultDay.minusDays(dayOffset).let { candidate ->
                if (YearMonth.from(candidate) == month) candidate else month.atDay(1)
            }
            upsertTrack(song, plays, totalMs, targetDay, System.currentTimeMillis() - idx * 60_000L)
            if (recentPlays.isEmpty()) {
                hours[(10 + idx) % 24] += totalMs / 4
                addDay(targetDay, totalMs, countsAsPlay = true)
            }
        }

        // 2) Timestamped recently played tracks give true hour-of-day and calendar day shape.
        recentPlays.forEachIndexed { idx, rp ->
            val zoned: ZonedDateTime? = rp.playedAtIso.takeIf { it.isNotBlank() }?.let { iso ->
                runCatching { Instant.parse(iso).atZone(zone) }.getOrNull()
            }
            val durMs = durationMsOf(rp.song.durationText).coerceAtLeast(180_000L)
            val playDay = zoned?.toLocalDate()?.takeIf { YearMonth.from(it) == month } ?: defaultDay
            val epochMs = zoned?.toInstant()?.toEpochMilli() ?: (System.currentTimeMillis() - idx * 120_000L)
            upsertTrack(rp.song, plays = 1, ms = durMs, day = playDay, playedAtMs = epochMs)
            val hour = zoned?.hour ?: ((20 - (idx % 6) + 24) % 24)
            hours[hour] += durMs
            addDay(playDay, durMs, countsAsPlay = true)
        }

        // 3) Ensure user's Spotify Top Artists (even if their tracks weren't all in top tracks) rank prominently.
        rankedArtists.forEachIndexed { idx, artist ->
            val ak = artist.name.lowercase(Locale.ROOT)
            val weightPlays = (baseWeightPlays + 8 - (idx / 2)).coerceAtLeast(3)
            val weightMs = weightPlays * 210_000L
            val existing = artistMap[ak]
            if (existing == null) {
                artistMap[ak] = NameEntry(
                    name = artist.name,
                    art = artist.thumbnailUrl,
                    id = SpotifyCatalogRepository.artistBrowseId(artist.id),
                    ms = weightMs,
                    plays = weightPlays,
                )
            } else {
                existing.art = artist.thumbnailUrl ?: existing.art
                existing.id = SpotifyCatalogRepository.artistBrowseId(artist.id)
                if (existing.ms < weightMs) existing.ms = weightMs
                if (existing.plays < weightPlays) existing.plays = weightPlays
            }
        }
        if (rankedArtists.isEmpty()) {
            fallbackArtists.forEachIndexed { idx, card ->
                val ak = card.title.lowercase(Locale.ROOT)
                val weightPlays = (baseWeightPlays - idx).coerceAtLeast(2)
                val weightMs = weightPlays * 195_000L
                val existing = artistMap[ak]
                if (existing == null) {
                    artistMap[ak] = NameEntry(
                        name = card.title,
                        art = card.thumbnailUrl,
                        id = card.browseId,
                        ms = weightMs,
                        plays = weightPlays,
                    )
                }
            }
        }

        return StoredBucket(
            version = 1,
            month = month.toString(),
            tracks = trackMap.values.toList(),
            artists = artistMap.values.toList(),
            albums = albumMap.values.toList(),
            hours = hours.toList(),
            days = daysMs,
            trackDays = trackDays.takeIf { it.isNotEmpty() },
            artistDays = artistDays.takeIf { it.isNotEmpty() },
            albumDays = albumDays.takeIf { it.isNotEmpty() },
        )
    }

    private fun durationMsOf(text: String?): Long {
        if (text.isNullOrBlank()) return 0L
        val parts = text.split(':').mapNotNull { it.trim().toLongOrNull() }
        return when (parts.size) {
            2 -> (parts[0] * 60 + parts[1]) * 1000L
            3 -> (parts[0] * 3600 + parts[1] * 60 + parts[2]) * 1000L
            else -> 0L
        }
    }

    private fun writeBuckets(buckets: Map<YearMonth, StoredBucket>) {
        synchronized(lock) {
            root.mkdirs()
            val expectedNames = buckets.keys.mapTo(HashSet()) { "$it.json" }
            root.listFiles().orEmpty()
                .filter { it.name.endsWith(".json") && it.name !in expectedNames }
                .forEach { it.delete() }
            buckets.forEach { (month, bucket) ->
                val file = File(root, "$month.json")
                val tmp = File(root, "$month.json.tmp")
                tmp.writeText(json.encodeToString(StoredBucket.serializer(), bucket))
                if (!tmp.renameTo(file)) {
                    if (file.delete() && tmp.renameTo(file)) Unit else tmp.delete()
                }
            }
        }
    }

    private fun writeMeta(syncedAtMs: Long, summary: String) {
        synchronized(lock) {
            root.mkdirs()
            File(root, META_FILE).writeText("$syncedAtMs\n$summary")
            _lastSyncedMs.value = syncedAtMs
            _summaryText.value = summary
        }
    }

    private fun readMeta() {
        synchronized(lock) {
            if (!ready) return
            val f = File(root, META_FILE)
            if (!f.exists()) return
            val lines = runCatching { f.readLines() }.getOrNull().orEmpty()
            _lastSyncedMs.value = lines.getOrNull(0)?.toLongOrNull() ?: 0L
            _summaryText.value = lines.getOrNull(1)?.takeIf { it.isNotBlank() }
        }
    }
}
