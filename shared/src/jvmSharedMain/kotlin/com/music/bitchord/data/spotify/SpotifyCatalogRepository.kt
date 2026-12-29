package com.music.bitchord.data.spotify

import com.music.bitchord.data.DebugLog as Log
import com.music.bitchord.data.Http
import com.music.bitchord.data.LikeState
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.innertube.InnertubeParser
import com.music.bitchord.data.model.Account
import com.music.bitchord.data.model.ArtistPage
import com.music.bitchord.data.model.ArtistRef
import com.music.bitchord.data.model.BrowseItem
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.HomeFeed
import com.music.bitchord.data.model.HomeShelf
import com.music.bitchord.data.model.KeyedMix
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.LibraryState
import com.music.bitchord.data.model.LikeStatus
import com.music.bitchord.data.model.MoodGenre
import com.music.bitchord.data.model.MoodGenreSection
import com.music.bitchord.data.model.PlaylistPrivacy
import com.music.bitchord.data.model.SearchFilter
import com.music.bitchord.data.model.SearchResult
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.model.ShelfLayout
import com.music.bitchord.data.model.Song
import com.music.bitchord.data.model.SongMenu
import com.music.bitchord.data.model.SubscriptionState
import com.music.bitchord.data.model.UserPlaylist
import com.music.bitchord.data.model.WatchTarget
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URLEncoder
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.ConcurrentHashMap

/**
 * Spotify Web Player Pathfinder GraphQL repository backing BitChord's UI and features.
 *
 * Uses `https://api-partner.spotify.com/pathfinder/v2/query` authenticated with the
 * first-party WebPlayer bearer + `Client-Token` (no `api.spotify.com/v1` rate limits),
 * while `librespot` (Rust) handles 320 kbps Ogg Vorbis / FLAC audio streaming.
 *
 * Browse ID conventions match BitChord's existing router/navigator rules:
 * - Artists: `UCsp_<id>`
 * - Albums: `MPREbsp_<id>`
 * - Playlists: `VLsp_<id>` (and `VLLM` for Liked Songs)
 */
object SpotifyCatalogRepository {

    private const val TAG = "SpotifyCatalog"
    private const val GQL = "https://api-partner.spotify.com/pathfinder/v2/query"
    private const val SPCLIENT = "https://spclient.wg.spotify.com"
    private const val USER_AGENT =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) " +
            "Chrome/122.0.0.0 Safari/537.36"

    private const val HASH_PROFILE_ATTRS = "08ffb4730af3746e04a8301396f20875dbbce10c75243803091a9274eacc8ac0"
    private const val HASH_HOME = "e8cedfc1aa7cc8bad7a83a3f39456164fbca7eb92dd626640a5910991ec898c0"
    private const val HASH_RECENTS = "94be830be40f0f3759ef83a4ea6e4dd1bef1f6108f7502c11ee1fa7fb1bb1658"
    private const val HASH_LIBRARY_V3 = "973e511ca44261fda7eebac8b653155e7caee3675abb4fb110cc1b8c78b091c3"
    private const val HASH_LIKED_TRACKS = "087278b20b743578a6262c2b0b4bcd20d879c503cc359a2285baf083ef944240"
    private const val HASH_FETCH_PLAYLIST = "346811f856fb0b7e4f6c59f8ebea78dd081c6e2fb01b77c954b26259d5fc6763"
    private const val HASH_GET_ALBUM = "0b6ce3511e1b02e4a40fa95440f992acbe85080eb308af9194322d708fc1914f"
    private const val HASH_ARTIST_OVERVIEW = "eafb1620d783ece118e72fbfede2b0064483e029d3c1aafafa1c2de0e25a89e7"
    private const val HASH_GET_TRACK = "e7b1bf4e95cb3d733d48b442f93006e9712fd504e8b88d7a82e6e3bac9306a6b"
    private const val HASH_SEARCH_DESKTOP = "dd4baf2c2759133c5422531bda654eadd8363589991778e0496abb8b9d9a40bc"
    private const val HASH_SEARCH_TRACKS = "b02683192a98dde7966b5e6655a79eeb62713eab703eda9902c932818dd52751"
    private const val HASH_SEARCH_ALBUMS = "202cb3305e31e5a0767ba7925f28bd728cf8f8b0217e6da43909056071cd70e9"
    private const val HASH_SEARCH_ARTISTS = "7bf95d754fdbe32c8b161fbbe54d1ae50974900df4dce4c8f1afcbcad153224d"
    private const val HASH_SEARCH_PLAYLISTS = "d520014e748f9ea44f7707d8df1819867ac1205e8b7f3e28f22fe5fc858921b1"
    private const val HASH_BROWSE_ALL = "dbd8b55e09a58afc52eab438bc228ba28fd72ac2f2148c6c26354980e4579001"
    private const val HASH_BROWSE_PAGE = "f5c4e6d668f5716464a231c1cc8b22c1cbf6ad68b09929fd7de813a30581298b"
    private const val HASH_ADD_TO_LIBRARY = "896ebcb47815681340860d121cb5d494e157e2a78d3950385cd54e0393c67148"
    private const val HASH_REMOVE_FROM_LIBRARY = "896ebcb47815681340860d121cb5d494e157e2a78d3950385cd54e0393c67148"
    private const val HASH_IN_LIBRARY = "134337999233cc6fdd6b1e6dbf94841409f04a946c5c7b744b09ba0dfe5a85ed"
    private const val HASH_ADD_TO_PLAYLIST = "b907ad6b088d5bf7680fa81198996d58398c2d55dfcdf59fcc959e0be98a418a"

    private const val LIKED_COVER = "https://misc.scdn.co/liked-songs/liked-songs-640.png"

    const val ARTIST_PREFIX = "UCsp_"
    const val ALBUM_PREFIX = "MPREbsp_"
    const val PLAYLIST_PREFIX = "VLsp_"
    const val SHOW_PREFIX = "VLsp_show_"
    const val CATEGORY_PREFIX = "FEmusic_sp_cat_"
    const val RADIO_ARTIST_PREFIX = "RDsp_artist_"
    const val RADIO_MIX_PREFIX = "RDsp_mix_"

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jsonMedia = "application/json; charset=utf-8".toMediaType()
    private val moodCache = ConcurrentHashMap<String, List<HomeShelf>>()
    private val historyLock = Mutex()

    @Volatile
    private var cachedUsername: String? = null

    @Volatile
    private var historyMemo: Pair<Long, List<Song>>? = null

    @Volatile
    private var homeMemo: Pair<Long, List<HomeShelf>>? = null

    fun artistBrowseId(id: String): String =
        if (id.startsWith(ARTIST_PREFIX)) id else "$ARTIST_PREFIX${id.removePrefix("spotify:artist:")}"

    fun albumBrowseId(id: String): String =
        if (id.startsWith(ALBUM_PREFIX)) id else "$ALBUM_PREFIX${id.removePrefix("spotify:album:")}"

    fun playlistBrowseId(id: String): String = when {
        id == YtMusicRepository.LIKED_MUSIC || id == "liked" -> YtMusicRepository.LIKED_MUSIC
        id.startsWith(PLAYLIST_PREFIX) -> id
        else -> "$PLAYLIST_PREFIX${id.removePrefix("VL").removePrefix("spotify:playlist:")}"
    }

    fun showBrowseId(id: String): String =
        if (id.startsWith(SHOW_PREFIX)) id else "$SHOW_PREFIX${id.removePrefix("spotify:show:")}"

    fun rawTrackId(videoId: String): String =
        videoId.removePrefix("spotify:track:").substringBefore('?')

    fun rawArtistId(browseId: String): String =
        browseId.removePrefix(ARTIST_PREFIX).removePrefix("spotify:artist:")

    fun rawAlbumId(browseId: String): String =
        browseId.removePrefix(ALBUM_PREFIX).removePrefix("spotify:album:")

    fun rawPlaylistId(browseId: String): String =
        browseId.removePrefix(PLAYLIST_PREFIX).removePrefix("VL").removePrefix("spotify:playlist:")

    // ---- Home & Feed --------------------------------------------------------

    suspend fun home(): Result<HomeFeed> = call("home") {
        val shelves = mutableListOf<HomeShelf>()
        val homeRes = runCatching {
            val vars = buildJsonObject {
                put("homeEndUserIntegration", "INTEGRATION_WEB_PLAYER")
                put("timeZone", TimeZone.getDefault().id)
                put("sp_t", "")
                put("facet", "")
                put("sectionItemsLimit", 15)
                put("includeHomeChapterVideoCards", false)
                put("includeEpisodeContentRatingsV2", true)
            }
            gql("home", HASH_HOME, vars)
        }.onFailure { Log.w(TAG, "pathfinder home failed: ${it.message}") }.getOrNull()

        val parsedShelves = mutableListOf<HomeShelf>()
        homeRes?.obj("data")?.obj("home")?.obj("sectionContainer")?.obj("sections")?.arr("items")
            ?.forEach { sectionEl ->
                parseHomeSection(sectionEl.asObj())?.let { parsedShelves += it }
            }

        if (parsedShelves.isNotEmpty()) {
            // Deduplicate repeated titles (e.g. shortcuts "Jump back in" vs shelf) and
            // fold 1-item spotlight cards ("For fans of...", "More like...") into one shelf.
            val groupedSpotlights = mutableListOf<ShelfItem>()
            val seenTitles = HashSet<String>()
            for (shelf in parsedShelves) {
                val lower = shelf.title.lowercase(Locale.ROOT)
                if (lower == "recently played") continue
                val isSingleSpotlight = shelf.items.size == 1 && (
                    lower.startsWith("more like ") ||
                        lower.startsWith("for fans of ") ||
                        lower == "based on your recent listening" ||
                        lower == "made for you" ||
                        lower.startsWith("new release from ")
                    )
                if (isSingleSpotlight) {
                    val item = shelf.items.first()
                    groupedSpotlights += item.copy(
                        subtitle = if (item.subtitle.isBlank()) shelf.title else "${shelf.title} · ${item.subtitle}",
                    )
                } else if (seenTitles.add(lower)) {
                    shelves += shelf
                }
            }
            if (groupedSpotlights.isNotEmpty()) {
                val unique = groupedSpotlights.distinctBy { it.browseId ?: it.videoId ?: it.title }
                shelves += HomeShelf("Recommended for you", unique, layout = ShelfLayout.CARDS)
            }
        }

        if (shelves.isEmpty()) {
            // Populate clean shelves from user library + popular picks so Home is never blank.
            coroutineScope {
                val playlistsDef = async { runCatching { libraryCards("Playlists", 20) }.getOrDefault(emptyList()) }
                val albumsDef = async { runCatching { libraryCards("Albums", 20) }.getOrDefault(emptyList()) }
                val artistsDef = async { runCatching { libraryCards("Artists", 20) }.getOrDefault(emptyList()) }
                val likedDef = async { runCatching { likedTracksPage(0, 20).first }.getOrDefault(emptyList()) }

                val liked = likedDef.await()
                if (liked.isNotEmpty()) {
                    shelves += HomeShelf("Liked Songs", liked.map { it.toShelfItem() }, layout = ShelfLayout.LIST)
                }
                val pl = playlistsDef.await()
                if (pl.isNotEmpty()) shelves += HomeShelf("Your Playlists", pl, layout = ShelfLayout.CARDS)
                val al = albumsDef.await()
                if (al.isNotEmpty()) shelves += HomeShelf("Saved Albums", al, layout = ShelfLayout.CARDS)
                val ar = artistsDef.await()
                if (ar.isNotEmpty()) shelves += HomeShelf("Your Artists", ar, layout = ShelfLayout.CARDS)
            }
        } else {
            homeMemo = System.currentTimeMillis() to shelves.toList()
            Log.d(TAG, "home shelves: ${shelves.joinToString { "${it.title}(${it.items.size})" }}")
        }
        HomeFeed(shelves = shelves, continuation = null)
    }

    suspend fun homeRecentlyPlayed(): Result<HomeShelf?> = call("home:recent") {
        val songs = fetchHistory().take(20)
        if (songs.isEmpty()) return@call null
        HomeShelf(
            title = YtMusicRepository.RECENT_TITLE,
            items = songs.map { it.toShelfItem() },
            layout = ShelfLayout.LIST,
        )
    }

    suspend fun homeSupplement(browseId: String): Result<List<HomeShelf>> = call("home:$browseId") {
        if (browseId == "FEmusic_new_releases") {
            val res = runCatching {
                searchQuery("searchAlbums", HASH_SEARCH_ALBUMS, "year:2025 OR new", 0, 15)
            }.getOrNull() ?: return@call emptyList()
            val items = res.obj("data")?.obj("searchV2")?.obj("albumsV2")?.arr("items")
                ?.mapNotNull { parseSearchItem(it.asObj())?.asShelfItem() }
                .orEmpty()
            if (items.isEmpty()) emptyList()
            else listOf(HomeShelf("New albums & singles", items, layout = ShelfLayout.CARDS))
        } else {
            emptyList()
        }
    }

    suspend fun moreHome(token: String): Result<HomeFeed> = Result.success(HomeFeed(emptyList(), null))

    suspend fun history(): Result<List<Song>> = call("history") { fetchHistory() }

    suspend fun recents(): Result<List<Song>> = call("recents") { fetchHistory() }

    fun invalidateHistoryCache() {
        historyMemo = null
    }

    suspend fun recentHistory(): Result<List<Song>> = call("history:recent") {
        val memo = historyMemo
        if (memo != null && System.currentTimeMillis() - memo.first < 120_000L) memo.second
        else fetchHistory()
    }

    private suspend fun fetchHistory(): List<Song> = historyLock.withLock {
        historyMemo?.takeIf { System.currentTimeMillis() - it.first < 5_000L }?.let { return@withLock it.second }
        val songs = mutableListOf<Song>()
        val recentsRoot = runCatching {
            val vars = buildJsonObject {
                putJsonArray("uris") { add("spotify:list:recents:page") }
                put("offset", 0)
                put("limit", 30)
            }
            gql("recents", HASH_RECENTS, vars)
        }.getOrNull()

        val listItems = recentsRoot?.obj("data")?.arr("lists")?.firstOrNull()?.asObj()
            ?.obj("items")?.arr("items")
            ?: recentsRoot?.obj("data")?.arr("lists")?.firstOrNull()?.asObj()?.arr("items")
        listItems?.forEach { el ->
            val obj = el.asObj() ?: return@forEach
            val trackObj = obj.obj("entity")?.obj("data") ?: obj.obj("track")?.obj("data") ?: obj.obj("data") ?: obj
            parseGqlTrack(trackObj)?.let { songs += it }
        }

        if (songs.isEmpty()) {
            runCatching { likedTracksPage(0, 20).first }.getOrNull()?.let { songs += it }
        }
        val distinct = songs.distinctBy { it.videoId }
        historyMemo = System.currentTimeMillis() to distinct
        distinct
    }

    suspend fun quickPicks(excludeSongIds: Set<String> = emptySet()): Result<List<Song>> = call("quickPicks") {
        coroutineScope {
            val recentDef = async { runCatching { fetchHistory().take(10) }.getOrDefault(emptyList()) }
            val homeShelvesDef = async { cachedOrFreshHomeShelves() }
            val likedDef = async { runCatching { likedTracksPage(0, 30).first }.getOrDefault(emptyList()) }

            val recent = recentDef.await()
            val homeShelves = homeShelvesDef.await()

            val pool = LinkedHashMap<String, Song>()

            // 1) Personalized mix playlist from Spotify Home (e.g. Daily Mix / Made for You / Discover).
            val mixCard = homeShelves
                .filter { s ->
                    val t = s.title.lowercase(Locale.ROOT)
                    "made for" in t || "mix" in t || "pick" in t || "discover" in t || "recommend" in t || "radio" in t
                }
                .flatMap { it.items }
                .firstOrNull { it.browseId?.startsWith(PLAYLIST_PREFIX) == true }
                ?: homeShelves.flatMap { it.items }.firstOrNull { it.browseId?.startsWith(PLAYLIST_PREFIX) == true }

            val mixDef = async {
                mixCard?.browseId?.let { bid ->
                    runCatching { browseSongs(bid).getOrNull()?.songs.orEmpty() }.getOrDefault(emptyList())
                }.orEmpty()
            }

            // 2) Spotify Song Radio seeded from user's most recent track.
            val seedTrack = recent.firstOrNull { it.videoId !in excludeSongIds } ?: recent.firstOrNull()
            val radioDef = async {
                seedTrack?.let { runCatching { seedRadioSongs("spotify:track:${rawTrackId(it.videoId)}") }.getOrDefault(emptyList()) }
                    .orEmpty()
            }

            radioDef.await().forEach { if (it.videoId !in excludeSongIds) pool.putIfAbsent(it.videoId, it) }
            mixDef.await().forEach { if (it.videoId !in excludeSongIds) pool.putIfAbsent(it.videoId, it) }
            recent.forEach { if (it.videoId !in excludeSongIds) pool.putIfAbsent(it.videoId, it) }
            likedDef.await().forEach { if (it.videoId !in excludeSongIds) pool.putIfAbsent(it.videoId, it) }

            if (pool.isNotEmpty()) return@coroutineScope pool.values.take(30)

            searchTracksInternal("top hits", 0, 25)
                .filterNot { it.videoId in excludeSongIds }
        }
    }

    // ---- Explore / Moods & Genres ------------------------------------------

    suspend fun moodAndGenres(): Result<List<MoodGenreSection>> = call("moods-and-genres") {
        val root = runCatching {
            val vars = buildJsonObject {
                putJsonObject("pagePagination") { put("offset", 0); put("limit", 10) }
                putJsonObject("sectionPagination") { put("offset", 0); put("limit", 99) }
            }
            gql("browseAll", HASH_BROWSE_ALL, vars)
        }.getOrNull()

        val sections = root?.obj("data")?.obj("browseStart")?.obj("sections")?.arr("items")
        val items = mutableListOf<MoodGenre>()
        sections?.forEach { secEl ->
            val sec = secEl.asObj() ?: return@forEach
            sec.obj("sectionItems")?.arr("items")?.forEach { itemEl ->
                val item = itemEl.asObj() ?: return@forEach
                val uri = item.str("uri") ?: return@forEach
                val card = item.obj("content")?.obj("data")?.obj("data")?.obj("cardRepresentation")
                    ?: item.obj("content")?.obj("data")
                    ?: return@forEach
                val title = card.obj("title")?.str("transformedLabel")
                    ?: card.str("title")
                    ?: card.str("name")
                    ?: return@forEach
                val thumb = card.obj("artwork")?.arr("sources")?.lastUrl()
                    ?: card.obj("images")?.arr("items")?.firstOrNull()?.asObj()?.arr("sources")?.lastUrl()
                items += MoodGenre(
                    title = title,
                    browseId = "$CATEGORY_PREFIX$uri",
                    params = title,
                    thumbnailUrl = thumb,
                )
            }
        }

        val finalItems = items.ifEmpty {
            listOf(
                "Pop", "Hip-Hop", "Rock", "Electronic", "Indie", "R&B",
                "Chill", "Focus", "Workout", "Party", "Sleep", "Jazz",
                "Classical", "Metal", "Lo-Fi", "Bollywood",
            ).map { name ->
                MoodGenre(
                    title = name,
                    browseId = "$CATEGORY_PREFIX${name.lowercase(Locale.ROOT)}",
                    params = name,
                )
            }
        }
        listOf(MoodGenreSection("Browse Categories", finalItems))
    }

    suspend fun moodGenreShelves(browseId: String, params: String?): Result<List<HomeShelf>> {
        val key = "$browseId:${params.orEmpty()}"
        moodCache[key]?.let { return Result.success(it) }
        return call("mood-genre:$browseId") {
            val rawId = browseId.removePrefix(CATEGORY_PREFIX)
            val shelves = mutableListOf<HomeShelf>()
            if (rawId.startsWith("spotify:")) {
                val pageRoot = runCatching {
                    val vars = buildJsonObject {
                        put("uri", rawId)
                        putJsonObject("pagePagination") { put("offset", 0); put("limit", 10) }
                        putJsonObject("sectionPagination") { put("offset", 0); put("limit", 12) }
                        put("includeEpisodeContentRatingsV2", true)
                    }
                    gql("browsePage", HASH_BROWSE_PAGE, vars)
                }.getOrNull()
                pageRoot?.obj("data")?.obj("browse")?.obj("sections")?.arr("items")?.forEach { el ->
                    parseHomeSection(el.asObj())?.let { shelves += it }
                }
            }
            if (shelves.isEmpty()) {
                val mappedMood = com.music.bitchord.data.model.TopPickMood.entries
                    .firstOrNull { it.params == params }
                    ?.name?.lowercase(Locale.ROOT)?.replace('_', ' ')
                val queryName = mappedMood
                    ?: params?.takeIf { it.isNotBlank() }
                    ?: rawId.substringAfterLast(":")
                val pls = searchPlaylistsInternal(queryName, 0, 20).map { it.asShelfItem() }
                if (pls.isNotEmpty()) {
                    shelves += HomeShelf("$queryName Playlists", pls, layout = ShelfLayout.CARDS)
                }
            }
            shelves
        }.also { res -> res.getOrNull()?.let { moodCache.putIfAbsent(key, it) } }
    }

    suspend fun moodGenreArtwork(browseId: String, params: String?): Result<String?> =
        moodGenreShelves(browseId, params).map { shelves ->
            shelves.asSequence().flatMap { it.items.asSequence() }.mapNotNull { it.thumbnailUrl }.firstOrNull()
        }

    // ---- Search ------------------------------------------------------------

    suspend fun searchPage(query: String, filter: SearchFilter): Result<YtMusicRepository.SearchPage> =
        call("search:${filter.name}") {
            if (filter == SearchFilter.LIBRARY) {
                val liked = likedTracksPage(0, 50).first
                    .filter {
                        it.title.contains(query, ignoreCase = true) ||
                            it.artist.contains(query, ignoreCase = true)
                    }
                    .map { SearchResult.Track(it) }
                return@call YtMusicRepository.SearchPage(liked, null)
            }

            when (filter) {
                SearchFilter.ALL -> {
                    val root = searchQuery("searchDesktop", HASH_SEARCH_DESKTOP, query, 0, 10)
                    val s2 = root.obj("data")?.obj("searchV2") ?: return@call YtMusicRepository.SearchPage(emptyList(), null)
                    val rows = mutableListOf<SearchResult>()
                    s2.obj("topResultsV2")?.arr("itemsV2")?.firstOrNull()?.asObj()?.let { top ->
                        parseSearchItem(top)?.let { parsed ->
                            when (parsed) {
                                is SearchResult.Track -> rows += SearchResult.TopTrack(parsed.song)
                                else -> rows += parsed
                            }
                        }
                    }
                    s2.obj("tracksV2")?.arr("items")?.mapNotNull { parseSearchItem(it.asObj()) }?.forEach { rows += it }
                    s2.obj("artists")?.arr("items")?.mapNotNull { parseSearchItem(it.asObj()) }?.forEach { rows += it }
                    s2.obj("albumsV2")?.arr("items")?.mapNotNull { parseSearchItem(it.asObj()) }?.forEach { rows += it }
                    s2.obj("playlists")?.arr("items")?.mapNotNull { parseSearchItem(it.asObj()) }?.forEach { rows += it }
                    YtMusicRepository.SearchPage(rows.dedupeSearch(), null)
                }

                SearchFilter.SONGS, SearchFilter.VIDEOS -> {
                    val songs = searchTracksInternal(query, 0, 25)
                    YtMusicRepository.SearchPage(
                        rows = songs.map { SearchResult.Track(it) },
                        continuation = if (songs.size >= 25) "sp_search:tracks:25:$query" else null,
                    )
                }

                SearchFilter.ALBUMS -> {
                    val root = searchQuery("searchAlbums", HASH_SEARCH_ALBUMS, query, 0, 25)
                    val items = root.obj("data")?.obj("searchV2")?.obj("albumsV2")?.arr("items")
                        ?.mapNotNull { parseSearchItem(it.asObj()) }.orEmpty()
                    YtMusicRepository.SearchPage(
                        rows = items.dedupeSearch(),
                        continuation = if (items.size >= 25) "sp_search:albums:25:$query" else null,
                    )
                }

                SearchFilter.ARTISTS -> {
                    val root = searchQuery("searchArtists", HASH_SEARCH_ARTISTS, query, 0, 25)
                    val items = root.obj("data")?.obj("searchV2")?.obj("artists")?.arr("items")
                        ?.mapNotNull { parseSearchItem(it.asObj()) }.orEmpty()
                    YtMusicRepository.SearchPage(
                        rows = items.dedupeSearch(),
                        continuation = if (items.size >= 25) "sp_search:artists:25:$query" else null,
                    )
                }

                SearchFilter.PLAYLISTS -> {
                    val items = searchPlaylistsInternal(query, 0, 25)
                    YtMusicRepository.SearchPage(
                        rows = items.dedupeSearch(),
                        continuation = if (items.size >= 25) "sp_search:playlists:25:$query" else null,
                    )
                }

                SearchFilter.LIBRARY -> YtMusicRepository.SearchPage(emptyList(), null)
            }
        }

    suspend fun searchContinuation(token: String, filter: SearchFilter): Result<YtMusicRepository.SearchPage> =
        call("search:continuation") {
            val payload = token.removePrefix("sp_search:")
            val parts = payload.split(':', limit = 3)
            val kind = parts.getOrElse(0) { "tracks" }
            val offset = parts.getOrElse(1) { "0" }.toIntOrNull() ?: 0
            val query = parts.getOrElse(2) { "" }
            val rows: List<SearchResult> = when (kind) {
                "tracks" -> searchTracksInternal(query, offset, 25).map { SearchResult.Track(it) }
                "albums" -> searchQuery("searchAlbums", HASH_SEARCH_ALBUMS, query, offset, 25)
                    .obj("data")?.obj("searchV2")?.obj("albumsV2")?.arr("items")
                    ?.mapNotNull { parseSearchItem(it.asObj()) }.orEmpty()
                "artists" -> searchQuery("searchArtists", HASH_SEARCH_ARTISTS, query, offset, 25)
                    .obj("data")?.obj("searchV2")?.obj("artists")?.arr("items")
                    ?.mapNotNull { parseSearchItem(it.asObj()) }.orEmpty()
                "playlists" -> searchPlaylistsInternal(query, offset, 25)
                else -> emptyList()
            }
            YtMusicRepository.SearchPage(
                rows = rows.dedupeSearch(),
                continuation = if (rows.size >= 25) "sp_search:$kind:${offset + 25}:$query" else null,
            )
        }

    suspend fun searchSuggestions(input: String): Result<List<String>> = call("suggest") {
        val root = searchQuery("searchDesktop", HASH_SEARCH_DESKTOP, input, 0, 5)
        val s2 = root.obj("data")?.obj("searchV2") ?: return@call emptyList()
        val artistNames = s2.obj("artists")?.arr("items")?.mapNotNull {
            it.asObj()?.obj("data")?.obj("profile")?.str("name")
        }.orEmpty()
        val trackNames = s2.obj("tracksV2")?.arr("items")?.mapNotNull {
            it.asObj()?.obj("item")?.obj("data")?.str("name")
        }.orEmpty()
        (artistNames + trackNames).distinct().take(6)
    }

    suspend fun searchTypeahead(input: String): Result<YtMusicRepository.SearchPage> = call("typeahead:$input") {
        val root = searchQuery("searchDesktop", HASH_SEARCH_DESKTOP, input, 0, 5)
        val s2 = root.obj("data")?.obj("searchV2") ?: return@call YtMusicRepository.SearchPage(emptyList(), null)
        val rows = mutableListOf<SearchResult>()
        s2.obj("tracksV2")?.arr("items")?.take(3)?.mapNotNull { parseSearchItem(it.asObj()) }?.forEach { rows += it }
        s2.obj("artists")?.arr("items")?.take(2)?.mapNotNull { parseSearchItem(it.asObj()) }?.forEach { rows += it }
        s2.obj("albumsV2")?.arr("items")?.take(2)?.mapNotNull { parseSearchItem(it.asObj()) }?.forEach { rows += it }
        YtMusicRepository.SearchPage(rows.dedupeSearch(), null)
    }

    private suspend fun searchTracksInternal(query: String, offset: Int, limit: Int): List<Song> {
        val root = searchQuery("searchTracks", HASH_SEARCH_TRACKS, query, offset, limit)
        return root.obj("data")?.obj("searchV2")?.obj("tracksV2")?.arr("items")
            ?.mapNotNull { (parseSearchItem(it.asObj()) as? SearchResult.Track)?.song }
            .orEmpty()
    }

    private suspend fun searchPlaylistsInternal(query: String, offset: Int, limit: Int): List<SearchResult.Browse> {
        val root = searchQuery("searchPlaylists", HASH_SEARCH_PLAYLISTS, query, offset, limit)
        return root.obj("data")?.obj("searchV2")?.obj("playlists")?.arr("items")
            ?.mapNotNull { parseSearchItem(it.asObj()) as? SearchResult.Browse }
            .orEmpty()
    }

    private suspend fun searchQuery(
        op: String,
        hash: String,
        query: String,
        offset: Int,
        limit: Int,
    ): JsonObject {
        val vars = buildJsonObject {
            put("searchTerm", query)
            put("offset", offset)
            put("limit", limit)
            put("numberOfTopResults", 5)
            put("includeAudiobooks", false)
            put("includePreReleases", true)
            put("includeAlbumPreReleases", false)
            put("includeAuthors", false)
            put("includeEpisodeContentRatingsV2", true)
            put("includeArtistHasConcertsField", false)
            put("includeLocalConcertsField", false)
        }
        return gql(op, hash, vars)
    }

    // ---- Account & Library -------------------------------------------------

    suspend fun account(): Result<Account> = call("account") {
        val root = gql("profileAttributes", HASH_PROFILE_ATTRS, buildJsonObject {})
        val profile = root.obj("data")?.obj("me")?.obj("profile")
            ?: error("Spotify profile unavailable")
        val username = profile.str("username")
        if (!username.isNullOrBlank()) cachedUsername = username
        val name = profile.str("name")?.takeIf { it.isNotBlank() } ?: username ?: "Spotify Listener"
        val avatar = profile.obj("avatar")?.arr("sources")?.lastUrl()
        val subtitle = if (SpotifyOAuthManager.isPremium) "Spotify Premium · 320 kbps" else "Spotify · 320 kbps"
        Account(name = name, email = subtitle, thumbnailUrl = avatar)
    }

    suspend fun library(): Result<LibraryPage> = call("library") {
        coroutineScope {
            val likedDef = async { runCatching { likedTracksPage(0, 50) }.getOrNull() }
            val recentDef = async { runCatching { fetchHistory().take(25) }.getOrDefault(emptyList()) }
            val playlistsDef = async { runCatching { libraryCards("Playlists", 50) }.getOrDefault(emptyList()) }
            val albumsDef = async { runCatching { libraryCards("Albums", 50) }.getOrDefault(emptyList()) }
            val artistsDef = async { runCatching { libraryCards("Artists", 50) }.getOrDefault(emptyList()) }
            val showsDef = async { runCatching { libraryCards("Podcasts & Shows", 30) }.getOrDefault(emptyList()) }
            val homeMixesDef = async {
                runCatching {
                    homeMemo?.second.orEmpty()
                        .filter { s ->
                            val t = s.title.lowercase(Locale.ROOT)
                            "made for" in t || "recommend" in t || "station" in t || "jump back" in t
                        }
                        .flatMap { it.items }
                        .filter { it.browseId != null }
                        .distinctBy { it.browseId }
                        .take(15)
                }.getOrDefault(emptyList())
            }

            val likedPair = likedDef.await()
            val likedSongs = likedPair?.first.orEmpty()
            val recentSongs = recentDef.await()
            LikeState.seedLiked(likedSongs.mapTo(HashSet()) { it.videoId })

            val shelves = buildList {
                val mixes = homeMixesDef.await()
                if (mixes.isNotEmpty()) add(HomeShelf("Made for you & mixes", mixes))
                val pl = playlistsDef.await()
                if (pl.isNotEmpty()) add(HomeShelf(YtMusicRepository.PLAYLISTS_SHELF, pl))
                val al = albumsDef.await()
                if (al.isNotEmpty()) add(HomeShelf("Albums", al))
                val ar = artistsDef.await()
                if (ar.isNotEmpty()) add(HomeShelf("Artists", ar))
                val sh = showsDef.await()
                if (sh.isNotEmpty()) add(HomeShelf("Podcasts", sh))
            }

            val combinedLibrarySongs = (recentSongs + likedSongs).distinctBy { it.videoId }
            LibraryPage(
                likedSongs = likedSongs,
                librarySongs = combinedLibrarySongs,
                shelves = shelves,
                likedContinuation = likedPair?.second,
            )
        }
    }

    private suspend fun libraryCards(filter: String, limit: Int): List<ShelfItem> {
        val vars = buildJsonObject {
            putJsonArray("filters") { add(filter) }
            put("order", null as String?)
            put("textFilter", "")
            putJsonArray("features") {
                add("LIKED_SONGS")
                add("YOUR_EPISODES_V2")
                add("PRERELEASES")
                add("EVENTS")
            }
            put("limit", limit)
            put("offset", 0)
            put("flatten", true)
            putJsonArray("expandedFolders") {}
            put("folderUri", null as String?)
            put("includeFoldersWhenFlattening", false)
        }
        val root = gql("libraryV3", HASH_LIBRARY_V3, vars)
        val rawItems = root.obj("data")?.obj("me")?.obj("libraryV3")?.arr("items").orEmpty()
        return rawItems.mapNotNull { elem ->
            val wrapper = elem.asObj()?.obj("item") ?: return@mapNotNull null
            val uri = wrapper.str("_uri") ?: wrapper.obj("data")?.str("uri") ?: return@mapNotNull null
            val data = wrapper.obj("data") ?: return@mapNotNull null
            val typename = data.str("__typename") ?: wrapper.str("__typename").orEmpty()
            when {
                typename.contains("Playlist", ignoreCase = true) -> {
                    val id = uri.substringAfterLast(":")
                    val name = data.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val owner = data.obj("ownerV2")?.obj("data")?.str("name")
                    val thumb = largestSource(data.obj("images"))
                    ShelfItem(name, owner?.let { "By $it" } ?: "Playlist", thumb, null, playlistBrowseId(id))
                }
                typename.contains("Album", ignoreCase = true) -> {
                    val id = uri.substringAfterLast(":")
                    val name = data.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val artists = data.obj("artists")?.arr("items")?.mapNotNull {
                        it.asObj()?.obj("profile")?.str("name")
                    }?.joinToString(", ").orEmpty()
                    val thumb = data.obj("coverArt")?.arr("sources")?.lastUrl() ?: largestSource(data.obj("images"))
                    ShelfItem(name, artists.ifBlank { "Album" }, thumb, null, albumBrowseId(id))
                }
                typename.contains("Artist", ignoreCase = true) -> {
                    val id = uri.substringAfterLast(":")
                    val name = data.obj("profile")?.str("name") ?: data.str("name") ?: return@mapNotNull null
                    val thumb = data.obj("visuals")?.obj("avatarImage")?.arr("sources")?.lastUrl()
                    ShelfItem(name, "Artist", thumb, null, artistBrowseId(id))
                }
                typename.contains("Show", ignoreCase = true) -> {
                    val id = uri.substringAfterLast(":")
                    val name = data.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val pub = data.obj("publisher")?.str("name").orEmpty()
                    val thumb = data.obj("coverArt")?.arr("sources")?.lastUrl()
                    ShelfItem(name, pub.ifBlank { "Podcast" }, thumb, null, showBrowseId(id))
                }
                else -> null
            }
        }
    }

    private suspend fun likedTracksPage(offset: Int, limit: Int): Pair<List<Song>, String?> {
        val vars = buildJsonObject {
            put("offset", offset)
            put("limit", limit)
        }
        val root = gql("fetchLibraryTracks", HASH_LIKED_TRACKS, vars)
        val tracks = root.obj("data")?.obj("me")?.obj("library")?.obj("tracks")
            ?: return emptyList<Song>() to null
        val raw = tracks.arr("items").orEmpty()
        val songs = raw.mapNotNull { elem ->
            val wrapper = elem.asObj()?.obj("track") ?: return@mapNotNull null
            val data = wrapper.obj("data") ?: return@mapNotNull null
            val uri = wrapper.str("_uri") ?: data.str("uri")
            parseGqlTrack(data, overrideUri = uri)
        }
        val total = tracks.int("totalCount") ?: (offset + songs.size)
        val nextOffset = offset + raw.size
        val next = if (raw.isNotEmpty() && nextOffset < total) "sp_liked:$nextOffset" else null
        return songs to next
    }

    // ---- Browse (Albums, Playlists, Artists) -------------------------------

    suspend fun browseSongs(browseId: String): Result<YtMusicRepository.SongPage> = call("browse:$browseId") {
        when {
            browseId == YtMusicRepository.LIKED_MUSIC -> {
                val (songs, next) = likedTracksPage(0, 50)
                YtMusicRepository.SongPage(
                    songs = songs,
                    continuation = next,
                    library = LibraryState(playlistId = YtMusicRepository.LIKED_MUSIC, saved = true),
                    owned = false,
                    header = InnertubeParser.BrowseHeader(
                        title = "Liked Songs",
                        subtitle = "${songs.size}+ tracks · Spotify",
                        thumbnailUrl = LIKED_COVER,
                    ),
                )
            }

            browseId.startsWith(ALBUM_PREFIX) -> {
                val id = rawAlbumId(browseId)
                val vars = buildJsonObject {
                    put("uri", "spotify:album:$id")
                    put("locale", "")
                    put("offset", 0)
                    put("limit", 50)
                }
                coroutineScope {
                    val albumDef = async { gql("getAlbum", HASH_GET_ALBUM, vars) }
                    val savedDef = async { runCatching { isEntityInLibrary("spotify:album:$id") }.getOrNull() }
                    val album = albumDef.await().obj("data")?.obj("albumUnion")
                        ?: error("Album not found")
                    val name = album.str("name").orEmpty()
                    val thumb = album.obj("coverArt")?.arr("sources")?.lastUrl()
                    val artists = album.obj("artists")?.arr("items")?.mapNotNull { it.asObj()?.toGqlArtistRef() }.orEmpty()
                    val year = album.obj("date")?.int("year")?.toString()
                    val tracksObj = album.obj("tracksV2") ?: album.obj("tracks")
                    val raw = tracksObj?.arr("items").orEmpty()
                    val songs = raw.mapNotNull { el ->
                        val t = el.asObj()?.obj("track") ?: return@mapNotNull null
                        parseGqlTrack(t, overrideAlbumId = browseId, overrideAlbumName = name, overrideThumb = thumb)
                    }
                    val total = tracksObj?.int("totalCount") ?: songs.size
                    val next = if (raw.isNotEmpty() && songs.size < total) {
                        "sp_album_tracks:$id|${raw.size}|$name|${thumb.orEmpty()}"
                    } else null
                    val subtitle = buildList {
                        add(album.str("type")?.lowercase()?.replaceFirstChar { it.uppercase() } ?: "Album")
                        if (artists.isNotEmpty()) add(artists.joinToString(", ") { it.name })
                        if (!year.isNullOrBlank()) add(year)
                    }.joinToString(" · ")

                    YtMusicRepository.SongPage(
                        songs = songs,
                        continuation = next,
                        library = savedDef.await()?.let { LibraryState(browseId, it) },
                        owned = false,
                        header = InnertubeParser.BrowseHeader(name, subtitle, thumb),
                        description = album.str("label"),
                    )
                }
            }

            else -> {
                val id = rawPlaylistId(browseId)
                val vars = buildJsonObject {
                    put("uri", "spotify:playlist:$id")
                    put("offset", 0)
                    put("limit", 100)
                    put("enableWatchFeedEntrypoint", false)
                }
                val root = gql("fetchPlaylist", HASH_FETCH_PLAYLIST, vars)
                val pl = root.obj("data")?.obj("playlistV2") ?: error("Playlist not found")
                val name = pl.str("name").orEmpty()
                val ownerData = pl.obj("ownerV2")?.obj("data")
                val ownerName = ownerData?.str("name").orEmpty()
                val ownerUsername = ownerData?.str("username")
                val isOwned = ownerUsername != null && cachedUsername != null && ownerUsername == cachedUsername
                val thumb = largestSource(pl.obj("images"))
                val content = pl.obj("content")
                val raw = content?.arr("items").orEmpty()
                val songs = raw.mapIndexedNotNull { idx, elem ->
                    val elObj = elem.asObj() ?: return@mapIndexedNotNull null
                    val data = elObj.obj("itemV2")?.obj("data") ?: return@mapIndexedNotNull null
                    val uid = elObj.str("uid")?.takeIf { it.isNotBlank() }
                        ?: "$idx:${data.str("uri")?.substringAfterLast(":").orEmpty()}"
                    parseGqlTrack(data)?.copy(setVideoId = uid)
                }
                val total = content?.int("totalCount") ?: songs.size
                val next = if (raw.isNotEmpty() && raw.size < total) "sp_pl_tracks:$id|${raw.size}" else null
                val subtitle = buildList {
                    if (ownerName.isNotBlank()) add("By $ownerName")
                    add("$total tracks")
                }.joinToString(" · ")
                YtMusicRepository.SongPage(
                    songs = songs,
                    continuation = next,
                    library = LibraryState(browseId, saved = true),
                    owned = isOwned,
                    header = InnertubeParser.BrowseHeader(name, subtitle, thumb),
                    description = pl.str("description")?.takeIf { it.isNotBlank() },
                )
            }
        }
    }

    suspend fun moreSongs(token: String): Result<YtMusicRepository.SongPage> = call("browse:more") {
        when {
            token.startsWith("sp_liked:") -> {
                val offset = token.removePrefix("sp_liked:").toIntOrNull() ?: 0
                val (songs, next) = likedTracksPage(offset, 50)
                YtMusicRepository.SongPage(songs, next)
            }

            token.startsWith("sp_album_tracks:") -> {
                val parts = token.removePrefix("sp_album_tracks:").split('|', limit = 4)
                val id = parts.getOrElse(0) { "" }
                val offset = parts.getOrElse(1) { "0" }.toIntOrNull() ?: 0
                val name = parts.getOrElse(2) { "" }
                val thumb = parts.getOrElse(3) { "" }.ifBlank { null }
                val vars = buildJsonObject {
                    put("uri", "spotify:album:$id")
                    put("locale", "")
                    put("offset", offset)
                    put("limit", 50)
                }
                val album = gql("getAlbum", HASH_GET_ALBUM, vars).obj("data")?.obj("albumUnion")
                val tracksObj = album?.obj("tracksV2") ?: album?.obj("tracks")
                val raw = tracksObj?.arr("items").orEmpty()
                val songs = raw.mapNotNull { el ->
                    val t = el.asObj()?.obj("track") ?: return@mapNotNull null
                    parseGqlTrack(t, overrideAlbumId = albumBrowseId(id), overrideAlbumName = name, overrideThumb = thumb)
                }
                val total = tracksObj?.int("totalCount") ?: (offset + songs.size)
                val nextOffset = offset + raw.size
                val next = if (raw.isNotEmpty() && nextOffset < total) {
                    "sp_album_tracks:$id|$nextOffset|$name|${thumb.orEmpty()}"
                } else null
                YtMusicRepository.SongPage(songs, next)
            }

            token.startsWith("sp_pl_tracks:") -> {
                val parts = token.removePrefix("sp_pl_tracks:").split('|', limit = 2)
                val id = parts.getOrElse(0) { "" }
                val offset = parts.getOrElse(1) { "0" }.toIntOrNull() ?: 0
                val vars = buildJsonObject {
                    put("uri", "spotify:playlist:$id")
                    put("offset", offset)
                    put("limit", 100)
                    put("enableWatchFeedEntrypoint", false)
                }
                val content = gql("fetchPlaylist", HASH_FETCH_PLAYLIST, vars)
                    .obj("data")?.obj("playlistV2")?.obj("content")
                val raw = content?.arr("items").orEmpty()
                val songs = raw.mapIndexedNotNull { idx, elem ->
                    val elObj = elem.asObj() ?: return@mapIndexedNotNull null
                    val data = elObj.obj("itemV2")?.obj("data") ?: return@mapIndexedNotNull null
                    val uid = elObj.str("uid")?.takeIf { it.isNotBlank() }
                        ?: "${offset + idx}:${data.str("uri")?.substringAfterLast(":").orEmpty()}"
                    parseGqlTrack(data)?.copy(setVideoId = uid)
                }
                val total = content?.int("totalCount") ?: (offset + songs.size)
                val nextOffset = offset + raw.size
                val next = if (raw.isNotEmpty() && nextOffset < total) "sp_pl_tracks:$id|$nextOffset" else null
                YtMusicRepository.SongPage(songs, next)
            }

            else -> YtMusicRepository.SongPage(emptyList(), null)
        }
    }

    suspend fun allSongs(browseId: String): Result<List<Song>> = call("all:$browseId") {
        val out = LinkedHashMap<String, Song>()
        var page = browseSongs(browseId).getOrThrow()
        page.songs.forEach { out[it.videoId] = it }
        var pages = 1
        var next = page.continuation
        while (next != null && pages++ < 15) {
            page = moreSongs(next).getOrNull() ?: break
            page.songs.forEach { out[it.videoId] = it }
            next = page.continuation
        }
        out.values.toList().ifEmpty { error("No tracks here") }
    }

    suspend fun playlistOwned(browseId: String): Result<Boolean?> = call("owner:$browseId") {
        if (browseId == YtMusicRepository.LIKED_MUSIC || browseId.startsWith(ALBUM_PREFIX)) return@call false
        val id = rawPlaylistId(browseId)
        val vars = buildJsonObject {
            put("uri", "spotify:playlist:$id")
            put("offset", 0)
            put("limit", 1)
            put("enableWatchFeedEntrypoint", false)
        }
        val owner = gql("fetchPlaylist", HASH_FETCH_PLAYLIST, vars)
            .obj("data")?.obj("playlistV2")?.obj("ownerV2")?.obj("data")?.str("username")
        owner != null && cachedUsername != null && owner == cachedUsername
    }

    // ---- Artist Page -------------------------------------------------------

    suspend fun artistPage(browseId: String): Result<ArtistPage> = call("artist:$browseId") {
        val id = rawArtistId(browseId)
        val vars = buildJsonObject {
            put("uri", "spotify:artist:$id")
            put("locale", "")
            put("preReleaseV2", false)
            put("includeMusicVideoPreviews", false)
        }
        coroutineScope {
            val overviewDef = async { gql("queryArtistOverview", HASH_ARTIST_OVERVIEW, vars) }
            val subDef = async { runCatching { isEntityInLibrary("spotify:artist:$id") }.getOrNull() }
            val artist = overviewDef.await().obj("data")?.obj("artistUnion") ?: error("Artist not found")
            val name = artist.obj("profile")?.str("name").orEmpty()
            val thumb = artist.obj("visuals")?.obj("avatarImage")?.arr("sources")?.lastUrl()
            val bio = artist.obj("profile")?.obj("biography")?.str("text")
            val stats = artist.obj("stats")
            val monthly = stats?.int("monthlyListeners")?.let { "${formatCount(it)} monthly listeners" }
            val followers = stats?.int("followers")?.let { "${formatCount(it)} followers" }

            val disco = artist.obj("discography")
            val topTracks = disco?.obj("topTracks")?.arr("items").orEmpty().mapNotNull {
                val t = it.asObj()?.obj("track") ?: return@mapNotNull null
                parseGqlTrack(t)
            }
            val albums = disco?.obj("albums")?.arr("items").orEmpty().mapNotNull {
                parseAlbumReleaseItem(it.asObj()?.obj("releases")?.arr("items")?.firstOrNull()?.asObj() ?: it.asObj())
            }
            val singles = disco?.obj("singles")?.arr("items").orEmpty().mapNotNull {
                parseAlbumReleaseItem(it.asObj()?.obj("releases")?.arr("items")?.firstOrNull()?.asObj() ?: it.asObj())
            }

            val relatedArtists = artist.obj("relatedContent")?.obj("relatedArtists")?.arr("items").orEmpty()
                .mapNotNull { el ->
                    val a = el.asObj() ?: return@mapNotNull null
                    val uri = a.str("uri") ?: return@mapNotNull null
                    val aid = uri.substringAfterLast(":")
                    val aname = a.obj("profile")?.str("name") ?: return@mapNotNull null
                    val athumb = a.obj("visuals")?.obj("avatarImage")?.arr("sources")?.lastUrl()
                    ShelfItem(aname, "Artist", athumb, null, artistBrowseId(aid))
                }

            val sections = buildList {
                if (albums.isNotEmpty()) add(HomeShelf("Albums", albums, layout = ShelfLayout.CARDS))
                if (singles.isNotEmpty()) add(HomeShelf("Singles & EPs", singles, layout = ShelfLayout.CARDS))
                if (relatedArtists.isNotEmpty()) add(HomeShelf("Fans also like", relatedArtists, layout = ShelfLayout.CARDS))
            }

            val firstId = topTracks.firstOrNull()?.videoId
            ArtistPage(
                songs = topTracks,
                moreSongsBrowseId = null,
                sections = sections,
                thumbnailUrl = thumb,
                name = name,
                description = bio,
                subscriberCountText = followers,
                monthlyListenerCount = monthly,
                subscription = subDef.await()?.let { SubscriptionState(artistBrowseId(id), it) },
                radio = firstId?.let { WatchTarget("$RADIO_ARTIST_PREFIX$id", it) },
                shuffle = firstId?.let { WatchTarget("$RADIO_ARTIST_PREFIX$id", it, params = "shuffle") },
            )
        }
    }

    suspend fun artistLanding(browseId: String): Result<ArtistPage> = artistPage(browseId)

    suspend fun findArtistPageId(name: String): Result<String?> = call("artistByName:$name") {
        val clean = name.trim()
        if (clean.isEmpty()) return@call null
        val root = searchQuery("searchArtists", HASH_SEARCH_ARTISTS, clean, 0, 5)
        val items = root.obj("data")?.obj("searchV2")?.obj("artists")?.arr("items")
            ?.mapNotNull { parseSearchItem(it.asObj()) as? SearchResult.Browse }.orEmpty()
        (items.firstOrNull { it.item.title.equals(clean, ignoreCase = true) } ?: items.firstOrNull())
            ?.item?.browseId
    }

    // ---- Track Links, Radio, Mixes -----------------------------------------

    suspend fun trackLinks(videoId: String): Result<Song> = call("links:$videoId") {
        val id = rawTrackId(videoId)
        val root = gql("getTrack", HASH_GET_TRACK, buildJsonObject { put("uri", "spotify:track:$id") })
        val track = root.obj("data")?.obj("trackUnion") ?: error("Track $id not found")
        parseGqlTrack(track, overrideUri = "spotify:track:$id") ?: error("Track $id parse failed")
    }

    suspend fun songMenu(videoId: String): Result<SongMenu> = call("menu:$videoId") {
        val id = rawTrackId(videoId)
        val liked = runCatching { isEntityInLibrary("spotify:track:$id") }.getOrNull()
            ?: (LikeState.overrides.value[id] == LikeStatus.LIKE)
        SongMenu(
            likeStatus = if (liked) LikeStatus.LIKE else LikeStatus.INDIFFERENT,
            inLibrary = liked,
            addToLibraryToken = null,
            removeFromLibraryToken = null,
        )
    }

    suspend fun radio(videoId: String): Result<List<Song>> = call("radio:$videoId") {
        val rawId = rawTrackId(videoId)
        coroutineScope {
            val seedDef = async { runCatching { trackLinks(rawId).getOrThrow() }.getOrNull() }
            val mixDef = async { runCatching { seedRadioSongs("spotify:track:$rawId") }.getOrDefault(emptyList()) }

            val seed = seedDef.await()
            val pool = LinkedHashMap<String, Song>()
            if (seed != null) pool[seed.videoId] = seed
            mixDef.await().forEach { pool.putIfAbsent(it.videoId, it) }

            if (pool.size <= 2) {
                val artistId = seed?.artists?.firstOrNull()?.browseId ?: seed?.artistId
                if (artistId != null) {
                    runCatching { artistPage(artistId).getOrNull() }.getOrNull()?.songs?.forEach {
                        pool.putIfAbsent(it.videoId, it)
                    }
                }
                val query = seed?.let { "${it.artist} ${it.title}".trim() } ?: rawId
                runCatching { searchTracksInternal(query, 0, 15) }.getOrDefault(emptyList()).forEach {
                    pool.putIfAbsent(it.videoId, it)
                }
            }
            pool.values.toList()
        }
    }

    suspend fun watchQueue(target: WatchTarget): Result<List<Song>> = call("watch:${target.playlistId}") {
        when {
            target.playlistId.startsWith(RADIO_ARTIST_PREFIX) -> {
                val id = target.playlistId.removePrefix(RADIO_ARTIST_PREFIX)
                val radioSongs = runCatching { seedRadioSongs("spotify:artist:$id") }.getOrDefault(emptyList())
                val songs = radioSongs.ifEmpty { artistPage(artistBrowseId(id)).getOrThrow().songs }
                if (target.params == "shuffle") songs.shuffled() else songs
            }
            target.playlistId.startsWith(RADIO_MIX_PREFIX) -> {
                val seed = target.videoId ?: return@call emptyList()
                radio(seed).getOrThrow()
            }
            target.playlistId.startsWith("RDAMVM") -> {
                val seed = target.videoId ?: target.playlistId.removePrefix("RDAMVM")
                radio(seed).getOrThrow()
            }
            else -> {
                val songs = allSongs(playlistBrowseId(target.playlistId)).getOrElse { emptyList() }
                if (target.params == "shuffle") songs.shuffled() else songs
            }
        }
    }

    suspend fun playlistAsAudio(playlistId: String): Result<List<Song>> =
        allSongs(playlistBrowseId(playlistId))

    suspend fun mixedForYou(): Result<List<ShelfItem>> = call("mixedForYou") {
        val homeCards = cachedOrFreshHomeShelves()
            .filterNot { it.title == YtMusicRepository.RECENT_TITLE }
            .flatMap { it.items }
            .filter { it.browseId != null }
            .distinctBy { it.browseId }
        if (homeCards.isNotEmpty()) {
            val prioritized = homeCards.filter {
                it.browseId?.startsWith(PLAYLIST_PREFIX) == true || it.browseId?.startsWith(ALBUM_PREFIX) == true
            }
            return@call (prioritized + homeCards).distinctBy { it.browseId }.take(24)
        }
        val playlists = runCatching { libraryCards("Playlists", 15) }.getOrDefault(emptyList())
        val artists = runCatching { libraryCards("Artists", 6) }.getOrDefault(emptyList())
        (playlists + artists)
    }

    suspend fun mixedForYouKeyed(): Result<List<KeyedMix>> =
        mixedForYou().map { items -> items.map { KeyedMix(it, it.title) } }

    suspend fun librarySectionCards(filter: String, limit: Int = 50): Result<List<ShelfItem>> =
        call("librarySection:$filter") { libraryCards(filter, limit) }

    suspend fun findTrackId(title: String, artist: String): String? =
        withContext(Dispatchers.IO) {
            val query = listOf(title.trim(), artist.trim()).filter { it.isNotBlank() }.joinToString(" ")
            if (query.isBlank()) return@withContext null
            runCatching {
                val hits = searchTracksInternal(query, 0, 5)
                val exact = hits.firstOrNull {
                    it.title.equals(title.trim(), ignoreCase = true) &&
                        (artist.isBlank() || it.artist.contains(artist.trim(), ignoreCase = true))
                }
                (exact ?: hits.firstOrNull())?.videoId
            }.getOrNull()
        }

    suspend fun trackLyrics(trackId: String): Pair<Boolean, List<Pair<Long, String>>>? =
        withContext(Dispatchers.IO) {
            runCatching {
                val rawId = rawTrackId(trackId)
                val meta = runCatching { trackLinks(rawId).getOrNull() }.getOrNull()
                val imageHex = meta?.thumbnailUrl
                    ?.substringAfterLast('/')
                    ?.substringBefore('?')
                    ?.takeIf { it.isNotBlank() }
                val path = if (imageHex != null) {
                    val encoded = URLEncoder.encode("spotify:image:$imageHex", "UTF-8")
                    "$SPCLIENT/color-lyrics/v2/track/$rawId/image/$encoded?format=json&vocalRemoval=false&market=from_token"
                } else {
                    "$SPCLIENT/color-lyrics/v2/track/$rawId?format=json&vocalRemoval=false&market=from_token"
                }
                val root = authedGetJson("colorLyrics", path)
                val lyricsObj = root.obj("lyrics") ?: return@runCatching null
                val synced = lyricsObj.str("syncType").equals("LINE_SYNCED", ignoreCase = true)
                val parsed = lyricsObj.arr("lines").orEmpty().mapNotNull { el ->
                    val line = el.asObj() ?: return@mapNotNull null
                    val words = line.str("words")?.trim().orEmpty()
                    if (words.isEmpty()) return@mapNotNull null
                    val startMs = line.str("startTimeMs")?.toLongOrNull() ?: 0L
                    startMs to words
                }
                if (parsed.isEmpty()) null else (synced to parsed)
            }.getOrNull()
        }

    data class SpotifyTopArtist(
        val id: String,
        val name: String,
        val thumbnailUrl: String?,
        val genres: List<String>,
    )

    data class SpotifyRecentPlay(
        val song: Song,
        val playedAtIso: String,
    )

    data class SpotifyListeningSnapshot(
        val shortTracks: List<Song>,
        val mediumTracks: List<Song>,
        val longTracks: List<Song>,
        val shortArtists: List<SpotifyTopArtist>,
        val mediumArtists: List<SpotifyTopArtist>,
        val longArtists: List<SpotifyTopArtist>,
        val recentPlays: List<SpotifyRecentPlay>,
        val fallbackArtists: List<ShelfItem>,
    )

    suspend fun listeningSnapshot(): Result<SpotifyListeningSnapshot> = call("listeningSnapshot") {
        coroutineScope {
            val oauthToken = runCatching { SpotifyOAuthManager.validAccessToken() }.getOrNull()

            suspend fun v1GetJson(url: String): JsonObject? {
                val tok = oauthToken ?: return null
                return withContext(Dispatchers.IO) {
                    runCatching {
                        val req = Request.Builder()
                            .url(url)
                            .get()
                            .header("Authorization", "Bearer $tok")
                            .header("Accept", "application/json")
                            .build()
                        Http.client.newCall(req).execute().use { resp ->
                            if (!resp.isSuccessful) return@runCatching null
                            json.parseToJsonElement(resp.body.string()).jsonObject
                        }
                    }.getOrNull()
                }
            }

            fun parseRestTrack(obj: JsonObject?): Song? {
                obj ?: return null
                val id = obj.str("id") ?: return null
                val title = obj.str("name")?.takeIf { it.isNotBlank() } ?: return null
                val artistRefs = obj.arr("artists").orEmpty().mapNotNull { aEl ->
                    val a = aEl.asObj() ?: return@mapNotNull null
                    val aname = a.str("name")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                    val aid = a.str("id")?.let { artistBrowseId(it) }
                    ArtistRef(name = aname, browseId = aid)
                }
                val albumObj = obj.obj("album")
                val albumId = albumObj?.str("id")?.let { albumBrowseId(it) }
                val albumName = albumObj?.str("name")
                val thumb = albumObj?.arr("images")?.lastUrl()
                val durationMs = obj.int("duration_ms") ?: 0
                return Song(
                    videoId = id,
                    title = title,
                    artist = artistRefs.joinToString(", ") { it.name }.ifBlank { "Unknown Artist" },
                    thumbnailUrl = thumb,
                    durationText = if (durationMs > 0) formatDuration(durationMs) else null,
                    artistId = artistRefs.firstOrNull()?.browseId,
                    artists = artistRefs,
                    albumId = albumId,
                    albumName = albumName,
                    trackNumber = obj.int("track_number"),
                    isExplicit = obj.bool("explicit"),
                )
            }

            fun parseRestArtist(obj: JsonObject?): SpotifyTopArtist? {
                obj ?: return null
                val id = obj.str("id") ?: return null
                val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: return null
                val thumb = obj.arr("images")?.lastUrl()
                val genres = obj.arr("genres").orEmpty().mapNotNull { it.jsonPrimitive.contentOrNull }
                return SpotifyTopArtist(id = id, name = name, thumbnailUrl = thumb, genres = genres)
            }

            val shortTracksDef = async {
                v1GetJson("https://api.spotify.com/v1/me/top/tracks?time_range=short_term&limit=50")
                    ?.arr("items").orEmpty().mapNotNull { parseRestTrack(it.asObj()) }
            }
            val mediumTracksDef = async {
                v1GetJson("https://api.spotify.com/v1/me/top/tracks?time_range=medium_term&limit=50")
                    ?.arr("items").orEmpty().mapNotNull { parseRestTrack(it.asObj()) }
            }
            val longTracksDef = async {
                v1GetJson("https://api.spotify.com/v1/me/top/tracks?time_range=long_term&limit=50")
                    ?.arr("items").orEmpty().mapNotNull { parseRestTrack(it.asObj()) }
            }
            val shortArtistsDef = async {
                v1GetJson("https://api.spotify.com/v1/me/top/artists?time_range=short_term&limit=50")
                    ?.arr("items").orEmpty().mapNotNull { parseRestArtist(it.asObj()) }
            }
            val mediumArtistsDef = async {
                v1GetJson("https://api.spotify.com/v1/me/top/artists?time_range=medium_term&limit=50")
                    ?.arr("items").orEmpty().mapNotNull { parseRestArtist(it.asObj()) }
            }
            val longArtistsDef = async {
                v1GetJson("https://api.spotify.com/v1/me/top/artists?time_range=long_term&limit=50")
                    ?.arr("items").orEmpty().mapNotNull { parseRestArtist(it.asObj()) }
            }
            val recentV1Def = async {
                v1GetJson("https://api.spotify.com/v1/me/player/recently-played?limit=50")
                    ?.arr("items").orEmpty().mapNotNull { el ->
                        val o = el.asObj() ?: return@mapNotNull null
                        val song = parseRestTrack(o.obj("track")) ?: return@mapNotNull null
                        val playedAt = o.str("played_at") ?: return@mapNotNull null
                        SpotifyRecentPlay(song, playedAt)
                    }
            }
            val gqlHistoryDef = async { runCatching { fetchHistory().take(30) }.getOrDefault(emptyList()) }
            val likedDef = async { runCatching { likedTracksPage(0, 50).first }.getOrDefault(emptyList()) }
            val libArtistsDef = async { runCatching { libraryCards("Artists", 30) }.getOrDefault(emptyList()) }

            // Also grab Spotify's own On Repeat / Repeat Rewind / Top Songs playlists from Home as Pathfinder seed.
            val homeMixTracksDef = async {
                val shelves = cachedOrFreshHomeShelves()
                val mixCard = shelves.flatMap { it.items }.firstOrNull { item ->
                    val t = item.title.lowercase(Locale.ROOT)
                    item.browseId?.startsWith(PLAYLIST_PREFIX) == true &&
                        ("on repeat" in t || "repeat rewind" in t || "your top songs" in t || "daily mix" in t)
                }
                mixCard?.browseId?.let { bid ->
                    runCatching { browseSongs(bid).getOrNull()?.songs.orEmpty() }.getOrDefault(emptyList())
                }.orEmpty()
            }

            val gqlHistory = gqlHistoryDef.await()
            val liked = likedDef.await()
            val mixTracks = homeMixTracksDef.await()

            val shortT = shortTracksDef.await().ifEmpty { (mixTracks + gqlHistory).distinctBy { it.videoId }.take(40) }
            val mediumT = mediumTracksDef.await().ifEmpty { (mixTracks + liked + gqlHistory).distinctBy { it.videoId }.take(45) }
            val longT = longTracksDef.await().ifEmpty { (liked + mixTracks).distinctBy { it.videoId }.take(50) }

            SpotifyListeningSnapshot(
                shortTracks = shortT,
                mediumTracks = mediumT,
                longTracks = longT,
                shortArtists = shortArtistsDef.await(),
                mediumArtists = mediumArtistsDef.await(),
                longArtists = longArtistsDef.await(),
                recentPlays = recentV1Def.await().ifEmpty {
                    gqlHistory.map { SpotifyRecentPlay(it, "") }
                },
                fallbackArtists = libArtistsDef.await(),
            )
        }
    }

    // ---- Writes ------------------------------------------------------------

    suspend fun rate(videoId: String, status: LikeStatus): Result<Unit> = call("rate:$videoId") {
        val uri = "spotify:track:${rawTrackId(videoId)}"
        val vars = buildJsonObject { putJsonArray("uris") { add(uri) } }
        if (status == LikeStatus.LIKE) gql("addToLibrary", HASH_ADD_TO_LIBRARY, vars)
        else gql("removeFromLibrary", HASH_REMOVE_FROM_LIBRARY, vars)
    }

    suspend fun releaseLibraryState(browseId: String): Result<LibraryState?> = call("library-state:$browseId") {
        when {
            browseId == YtMusicRepository.LIKED_MUSIC -> LibraryState(browseId, true)
            browseId.startsWith(ALBUM_PREFIX) -> {
                val id = rawAlbumId(browseId)
                isEntityInLibrary("spotify:album:$id")?.let { LibraryState(browseId, it) }
            }
            browseId.startsWith(PLAYLIST_PREFIX) -> LibraryState(browseId, true)
            else -> null
        }
    }

    suspend fun setSaved(browseId: String, saved: Boolean): Result<Unit> = call("library:$browseId") {
        val uri = when {
            browseId.startsWith(ALBUM_PREFIX) -> "spotify:album:${rawAlbumId(browseId)}"
            browseId.startsWith(PLAYLIST_PREFIX) || browseId.startsWith("VL") -> "spotify:playlist:${rawPlaylistId(browseId)}"
            else -> return@call
        }
        val vars = buildJsonObject { putJsonArray("uris") { add(uri) } }
        if (saved) gql("addToLibrary", HASH_ADD_TO_LIBRARY, vars)
        else gql("removeFromLibrary", HASH_REMOVE_FROM_LIBRARY, vars)
    }

    suspend fun setSubscribed(channelId: String, subscribed: Boolean): Result<Unit> = call("subscription:$channelId") {
        val uri = "spotify:artist:${rawArtistId(channelId)}"
        val vars = buildJsonObject { putJsonArray("uris") { add(uri) } }
        if (subscribed) gql("addToLibrary", HASH_ADD_TO_LIBRARY, vars)
        else gql("removeFromLibrary", HASH_REMOVE_FROM_LIBRARY, vars)
    }

    suspend fun userPlaylists(): Result<List<UserPlaylist>> = call("playlists") {
        libraryCards("Playlists", 50).mapNotNull { item ->
            val bid = item.browseId ?: return@mapNotNull null
            UserPlaylist(
                playlistId = bid.removePrefix("VL"),
                title = item.title,
                subtitle = item.subtitle,
                thumbnailUrl = item.thumbnailUrl,
            )
        }
    }

    suspend fun libraryPlaylists(): Result<List<ShelfItem>> = call("libraryPlaylists") {
        libraryCards("Playlists", 50)
    }

    suspend fun createPlaylist(
        title: String,
        privacy: PlaylistPrivacy,
        videoIds: List<String> = emptyList(),
    ): Result<String> = call("playlist:create") {
        val tok = SpotifyOAuthManager.validAccessToken()
            ?: error("Sign in with Spotify OAuth to create playlists")
        val body = buildJsonObject {
            put("name", title.trim().ifEmpty { "My Playlist" })
            put("public", privacy == PlaylistPrivacy.PUBLIC)
        }.toString()
        val req = Request.Builder()
            .url("https://api.spotify.com/v1/me/playlists")
            .post(body.toRequestBody(jsonMedia))
            .header("Authorization", "Bearer $tok")
            .header("Accept", "application/json")
            .build()
        val created = withContext(Dispatchers.IO) {
            Http.client.newCall(req).execute().use { resp ->
                val raw = resp.body.string()
                if (!resp.isSuccessful) error("Spotify createPlaylist failed (${resp.code}): $raw")
                json.parseToJsonElement(raw).jsonObject
            }
        }
        val newId = created.str("id")?.takeIf { it.isNotBlank() }
            ?: error("Spotify did not return playlist id")
        if (videoIds.isNotEmpty()) {
            addToPlaylist(newId, videoIds)
        }
        playlistBrowseId(newId)
    }

    suspend fun addToPlaylist(
        playlistId: String,
        videoIds: List<String>,
    ): Result<Map<String, String>> = call("playlist:add") {
        val pid = rawPlaylistId(playlistId)
        val vars = buildJsonObject {
            putJsonArray("playlistItemUris") {
                videoIds.forEach { add("spotify:track:${rawTrackId(it)}") }
            }
            put("playlistUri", "spotify:playlist:$pid")
            putJsonObject("newPosition") {
                put("moveType", "BOTTOM_OF_PLAYLIST")
                put("fromUid", null as String?)
            }
        }
        gql("addToPlaylist", HASH_ADD_TO_PLAYLIST, vars)
        videoIds.associateWith { rawTrackId(it) }
    }

    suspend fun removeFromPlaylist(
        playlistId: String,
        entries: List<Pair<String, String>>,
    ): Result<Unit> = call("playlist:remove") {
        val pid = rawPlaylistId(playlistId)
        val uids = entries.mapNotNull { (_, setId) ->
            setId.takeIf { it.isNotBlank() && !it.contains(':') }
        }
        if (uids.isNotEmpty()) {
            val vars = buildJsonObject {
                put("playlistUri", "spotify:playlist:$pid")
                putJsonArray("uids") { uids.forEach { add(it) } }
            }
            gql("removeFromPlaylist", HASH_ADD_TO_PLAYLIST, vars)
        } else {
            val tok = SpotifyOAuthManager.validAccessToken()
                ?: error("Missing Spotify item UID and OAuth token")
            val body = buildJsonObject {
                putJsonArray("tracks") {
                    entries.forEach { (vid, _) ->
                        addJsonObject { put("uri", "spotify:track:${rawTrackId(vid)}") }
                    }
                }
            }.toString()
            val req = Request.Builder()
                .url("https://api.spotify.com/v1/playlists/$pid/tracks")
                .delete(body.toRequestBody(jsonMedia))
                .header("Authorization", "Bearer $tok")
                .build()
            withContext(Dispatchers.IO) {
                Http.client.newCall(req).execute().use { resp ->
                    if (!resp.isSuccessful) error("Spotify removeFromPlaylist failed (${resp.code})")
                }
            }
        }
    }

    suspend fun playlistEntries(browseId: String): Result<List<Song>> = allSongs(browseId)

    suspend fun reorderPlaylist(
        playlistId: String,
        current: List<String>,
        target: List<String>,
    ): Result<Unit> = call("playlist:reorder") {
        val pid = rawPlaylistId(playlistId)
        if (current.size != target.size) error("Playlist reorder size mismatch")
        val movedIndex = target.indices.firstOrNull { target[it] != current[it] } ?: return@call
        // Find the moved UID that landed at a different slot cleanly via moveItemsInPlaylist.
        val movedUid = target.firstOrNull { id ->
            val oldIdx = current.indexOf(id)
            val newIdx = target.indexOf(id)
            oldIdx >= 0 && newIdx >= 0 && oldIdx != newIdx
        }?.takeIf { !it.contains(':') } ?: target[movedIndex].takeIf { !it.contains(':') }
            ?: error("Spotify item UID unavailable for reorder")
        val newIdx = target.indexOf(movedUid)
        val afterUid = target.getOrNull(newIdx + 1)?.takeIf { !it.contains(':') }
        val vars = buildJsonObject {
            put("playlistUri", "spotify:playlist:$pid")
            putJsonArray("uids") { add(movedUid) }
            putJsonObject("newPosition") {
                if (afterUid != null) {
                    put("moveType", "BEFORE_UID")
                    put("fromUid", afterUid)
                } else {
                    put("moveType", "BOTTOM_OF_PLAYLIST")
                    put("fromUid", null as String?)
                }
            }
        }
        gql("moveItemsInPlaylist", HASH_ADD_TO_PLAYLIST, vars)
    }

    suspend fun renamePlaylist(playlistId: String, title: String): Result<Unit> = call("playlist:rename") {
        val pid = rawPlaylistId(playlistId)
        val tok = SpotifyOAuthManager.validAccessToken()
            ?: error("Sign in with Spotify OAuth to rename playlists")
        val body = buildJsonObject { put("name", title.trim()) }.toString()
        val req = Request.Builder()
            .url("https://api.spotify.com/v1/playlists/$pid")
            .put(body.toRequestBody(jsonMedia))
            .header("Authorization", "Bearer $tok")
            .build()
        withContext(Dispatchers.IO) {
            Http.client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Spotify renamePlaylist failed (${resp.code})")
            }
        }
    }

    suspend fun deletePlaylist(playlistId: String): Result<Unit> = setSaved(playlistId, saved = false)

    // ---- Pathfinder Transport ----------------------------------------------

    private suspend fun isEntityInLibrary(uri: String): Boolean? {
        val root = gql("areEntitiesInLibrary", HASH_IN_LIBRARY, buildJsonObject {
            putJsonArray("uris") { add(uri) }
        })
        return root.obj("data")?.arr("lookup")?.firstOrNull()?.asObj()
            ?.obj("data")?.bool("saved")
    }

    private suspend fun cachedOrFreshHomeShelves(): List<HomeShelf> {
        val memo = homeMemo
        if (memo != null && System.currentTimeMillis() - memo.first < 300_000L && memo.second.isNotEmpty()) {
            return memo.second
        }
        return runCatching { home().getOrNull()?.shelves.orEmpty() }.getOrDefault(emptyList())
    }

    private suspend fun seedRadioSongs(seedUri: String): List<Song> {
        val url = "$SPCLIENT/inspiredby-mix/v2/seed_to_playlist/$seedUri?response-format=json"
        val mixJson = authedGetJson("seed_to_playlist", url)
        val mixUri = mixJson.arr("mediaItems")?.firstOrNull()?.asObj()?.str("uri")
            ?: return emptyList()
        if (!mixUri.startsWith("spotify:playlist:")) return emptyList()
        return browseSongs(playlistBrowseId(mixUri)).getOrNull()?.songs.orEmpty()
    }

    private suspend fun authedGetJson(operation: String, url: String): JsonObject =
        executeWebAuthedJson(operation) { auth ->
            Request.Builder()
                .url(url)
                .get()
                .header("Authorization", "Bearer ${auth.bearer}")
                .header("Accept", "application/json")
                .header("app-platform", "WebPlayer")
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
                .header("User-Agent", USER_AGENT)
                .apply { auth.clientToken?.let { header("Client-Token", it) } }
                .build()
        }

    private suspend fun gql(operation: String, hash: String, variables: JsonObject): JsonObject {
        val body = buildJsonObject {
            put("variables", variables)
            put("operationName", operation)
            putJsonObject("extensions") {
                putJsonObject("persistedQuery") {
                    put("version", 1)
                    put("sha256Hash", hash)
                }
            }
        }.toString()
        val root = executeWebAuthedJson(operation) { auth ->
            Request.Builder()
                .url(GQL)
                .post(body.toRequestBody(jsonMedia))
                .header("Authorization", "Bearer ${auth.bearer}")
                .header("Accept", "application/json")
                .header("app-platform", "WebPlayer")
                .header("Origin", "https://open.spotify.com")
                .header("Referer", "https://open.spotify.com/")
                .header("User-Agent", USER_AGENT)
                .apply { auth.clientToken?.let { header("Client-Token", it) } }
                .build()
        }
        val err = root.arr("errors")?.firstOrNull()?.asObj()?.str("message")
        if (!err.isNullOrBlank()) error("Spotify $operation error: $err")
        return root
    }

    private suspend fun executeWebAuthedJson(
        operation: String,
        buildRequest: (SpotifyWebPlayerAuth) -> Request,
    ): JsonObject = withContext(Dispatchers.IO) {
        var auth: SpotifyWebPlayerAuth? = SpotifyOAuthManager.webPlayerAuthProvider?.invoke(false)
        if (auth == null) {
            for (i in 0 until 15) {
                delay(350)
                auth = SpotifyOAuthManager.webPlayerAuthProvider?.invoke(false)
                if (auth != null) break
            }
        }
        var currentAuth = auth ?: error("Spotify WebPlayer session not ready")

        repeat(2) { attempt ->
            Http.client.newCall(buildRequest(currentAuth)).execute().use { resp ->
                val raw = resp.body.string()
                if (resp.code == 401 && attempt == 0) {
                    currentAuth = SpotifyOAuthManager.webPlayerAuthProvider?.invoke(true)
                        ?: error("Spotify sign-in expired")
                    return@use
                }
                if (!resp.isSuccessful) {
                    error("Spotify $operation failed (${resp.code}): $raw")
                }
                return@withContext json.parseToJsonElement(raw).jsonObject
            }
        }
        error("Spotify $operation failed after retry")
    }

    // ---- GraphQL Parsers ---------------------------------------------------

    private fun parseHomeSection(section: JsonObject?): HomeShelf? {
        section ?: return null
        val dataObj = section.obj("data")
        val items = section.obj("sectionItems")?.arr("items").orEmpty().mapNotNull { el ->
            val obj = el.asObj() ?: return@mapNotNull null
            val uri = obj.str("uri")
            val contentData = obj.obj("content")?.obj("data") ?: return@mapNotNull null
            parseGenericContentItem(contentData, uri)
        }
        if (items.isEmpty()) return null
        val sectionType = dataObj?.str("__typename").orEmpty()
        val title = dataObj?.obj("title")?.str("transformedLabel")
            ?: dataObj?.obj("title")?.str("text")
            ?: section.str("title")
            ?: if (sectionType == "HomeShortsSectionData") "Jump back in" else return null
        val layout = if (items.all { it.videoId != null }) ShelfLayout.LIST else ShelfLayout.CARDS
        return HomeShelf(title = title, items = items, layout = layout)
    }

    private fun parseGenericContentItem(data: JsonObject, fallbackUri: String?): ShelfItem? {
        val unwrapped = data.obj("data") ?: data
        val type = unwrapped.str("__typename") ?: data.str("__typename").orEmpty()
        val uri = unwrapped.str("uri") ?: unwrapped.str("_uri") ?: data.str("uri") ?: fallbackUri ?: return null
        val id = uri.substringAfterLast(":")
        return when {
            type == "Track" || uri.startsWith("spotify:track:") -> {
                val track = parseGqlTrack(unwrapped, overrideUri = uri) ?: return null
                track.toShelfItem()
            }
            type == "Album" || uri.startsWith("spotify:album:") -> {
                val name = unwrapped.str("name")?.takeIf { it.isNotBlank() } ?: return null
                val artists = unwrapped.obj("artists")?.arr("items")?.mapNotNull {
                    it.asObj()?.obj("profile")?.str("name")
                }?.joinToString(", ").orEmpty()
                val thumb = unwrapped.obj("coverArt")?.arr("sources")?.lastUrl() ?: largestSource(unwrapped.obj("images"))
                ShelfItem(name, artists.ifBlank { "Album" }, thumb, null, albumBrowseId(id))
            }
            type == "Playlist" || uri.startsWith("spotify:playlist:") -> {
                val name = unwrapped.str("name")?.takeIf { it.isNotBlank() } ?: return null
                val owner = unwrapped.obj("ownerV2")?.obj("data")?.str("name")
                val desc = unwrapped.str("description")?.takeIf { it.isNotBlank() }
                val thumb = largestSource(unwrapped.obj("images")) ?: unwrapped.obj("coverArt")?.arr("sources")?.lastUrl()
                ShelfItem(name, desc ?: owner?.let { "By $it" } ?: "Playlist", thumb, null, playlistBrowseId(id))
            }
            type == "Artist" || uri.startsWith("spotify:artist:") -> {
                val name = unwrapped.obj("profile")?.str("name") ?: unwrapped.str("name") ?: return null
                val thumb = unwrapped.obj("visuals")?.obj("avatarImage")?.arr("sources")?.lastUrl()
                ShelfItem(name, "Artist", thumb, null, artistBrowseId(id))
            }
            else -> {
                val card = unwrapped.obj("cardRepresentation") ?: return null
                val name = card.obj("title")?.str("transformedLabel") ?: card.str("title") ?: return null
                val thumb = card.obj("artwork")?.arr("sources")?.lastUrl()
                when {
                    uri.startsWith("spotify:playlist:") -> ShelfItem(name, "Playlist", thumb, null, playlistBrowseId(id))
                    uri.startsWith("spotify:album:") -> ShelfItem(name, "Album", thumb, null, albumBrowseId(id))
                    uri.startsWith("spotify:artist:") -> ShelfItem(name, "Artist", thumb, null, artistBrowseId(id))
                    else -> null
                }
            }
        }
    }

    private fun parseSearchItem(wrapper: JsonObject?): SearchResult? {
        wrapper ?: return null
        val data = wrapper.obj("item")?.obj("data") ?: wrapper.obj("data") ?: wrapper
        val type = data.str("__typename").orEmpty()
        val uri = data.str("uri") ?: data.str("_uri") ?: wrapper.str("_uri") ?: return null
        val id = uri.substringAfterLast(":")
        return when {
            type == "Track" || uri.startsWith("spotify:track:") -> {
                parseGqlTrack(data, overrideUri = uri)?.let { SearchResult.Track(it) }
            }
            type == "Album" || uri.startsWith("spotify:album:") -> {
                val name = data.str("name")?.takeIf { it.isNotBlank() } ?: return null
                val artists = data.obj("artists")?.arr("items")?.mapNotNull {
                    it.asObj()?.obj("profile")?.str("name")
                }?.joinToString(", ").orEmpty()
                val thumb = data.obj("coverArt")?.arr("sources")?.lastUrl()
                SearchResult.Browse(BrowseItem(albumBrowseId(id), name, artists.ifBlank { "Album" }, thumb, BrowseType.ALBUM))
            }
            type == "Artist" || uri.startsWith("spotify:artist:") -> {
                val name = data.obj("profile")?.str("name") ?: data.str("name") ?: return null
                val thumb = data.obj("visuals")?.obj("avatarImage")?.arr("sources")?.lastUrl()
                SearchResult.Browse(BrowseItem(artistBrowseId(id), name, "Artist", thumb, BrowseType.ARTIST))
            }
            type == "Playlist" || uri.startsWith("spotify:playlist:") -> {
                val name = data.str("name")?.takeIf { it.isNotBlank() } ?: return null
                val owner = data.obj("ownerV2")?.obj("data")?.str("name")
                val thumb = largestSource(data.obj("images"))
                SearchResult.Browse(BrowseItem(playlistBrowseId(id), name, owner?.let { "By $it" } ?: "Playlist", thumb, BrowseType.PLAYLIST))
            }
            else -> null
        }
    }

    private fun parseGqlTrack(
        data: JsonObject,
        overrideUri: String? = null,
        overrideAlbumId: String? = null,
        overrideAlbumName: String? = null,
        overrideThumb: String? = null,
    ): Song? {
        val uri = overrideUri ?: data.str("uri") ?: data.str("_uri") ?: return null
        if (!uri.startsWith("spotify:track:")) return null
        val id = uri.substringAfterLast(":")
        val title = data.str("name")?.takeIf { it.isNotBlank() } ?: return null
        val artistRefs = data.obj("artists")?.arr("items")?.mapNotNull { it.asObj()?.toGqlArtistRef() }.orEmpty()
        val artistName = artistRefs.joinToString(", ") { it.name }.ifBlank { "Unknown Artist" }
        val albumObj = data.obj("albumOfTrack")
        val albumUri = albumObj?.str("uri")
        val albumId = overrideAlbumId ?: albumUri?.substringAfterLast(":")?.let { albumBrowseId(it) }
        val albumName = overrideAlbumName ?: albumObj?.str("name")
        val thumb = overrideThumb ?: albumObj?.obj("coverArt")?.arr("sources")?.lastUrl()
        val durationMs = (data.obj("duration") ?: data.obj("trackDuration"))?.int("totalMilliseconds") ?: 0
        val trackNum = data.int("trackNumber")
        val explicit = data.obj("contentRating")?.str("label")?.equals("EXPLICIT", ignoreCase = true)
        return Song(
            videoId = id,
            title = title,
            artist = artistName,
            thumbnailUrl = thumb,
            durationText = if (durationMs > 0) formatDuration(durationMs) else null,
            artistId = artistRefs.firstOrNull()?.browseId,
            artists = artistRefs,
            albumId = albumId,
            albumName = albumName,
            trackNumber = trackNum,
            isExplicit = explicit,
        )
    }

    private fun parseAlbumReleaseItem(obj: JsonObject?): ShelfItem? {
        obj ?: return null
        val uri = obj.str("uri") ?: return null
        val id = uri.substringAfterLast(":")
        val name = obj.str("name")?.takeIf { it.isNotBlank() } ?: return null
        val year = obj.obj("date")?.int("year")?.toString()
        val type = obj.str("type")?.lowercase()?.replaceFirstChar { it.uppercase() }
        val thumb = obj.obj("coverArt")?.arr("sources")?.lastUrl()
        val sub = listOfNotNull(type, year).joinToString(" · ").ifBlank { "Album" }
        return ShelfItem(name, sub, thumb, null, albumBrowseId(id))
    }

    private fun JsonObject.toGqlArtistRef(): ArtistRef? {
        val name = obj("profile")?.str("name") ?: str("name") ?: return null
        val id = str("uri")?.substringAfterLast(":")?.let { artistBrowseId(it) }
        return ArtistRef(name = name, browseId = id)
    }

    private fun Song.toShelfItem(): ShelfItem = ShelfItem(
        title = title,
        subtitle = artist,
        thumbnailUrl = thumbnailUrl,
        videoId = videoId,
        browseId = null,
    )

    private fun SearchResult.asShelfItem(): ShelfItem = when (this) {
        is SearchResult.TopTrack -> song.toShelfItem()
        is SearchResult.Track -> song.toShelfItem()
        is SearchResult.Browse -> ShelfItem(item.title, item.subtitle, item.thumbnailUrl, null, item.browseId)
    }

    private fun List<SearchResult>.dedupeSearch(): List<SearchResult> = distinctBy {
        when (it) {
            is SearchResult.TopTrack -> "t:${it.song.videoId}"
            is SearchResult.Track -> "t:${it.song.videoId}"
            is SearchResult.Browse -> "b:${it.item.browseId}"
        }
    }

    private fun largestSource(images: JsonObject?): String? =
        images?.arr("items")?.firstOrNull()?.asObj()?.arr("sources")
            ?.mapNotNull { src ->
                val u = src.asObj()?.str("url") ?: return@mapNotNull null
                u to (src.asObj()?.int("width") ?: 0)
            }
            ?.maxByOrNull { it.second }
            ?.first

    private fun JsonArray.lastUrl(): String? =
        mapNotNull { src ->
            val o = src.asObj() ?: return@mapNotNull null
            val u = o.str("url") ?: return@mapNotNull null
            u to (o.int("width") ?: 0)
        }.maxByOrNull { it.second }?.first ?: mapNotNull { it.asObj()?.str("url") }.lastOrNull()

    private fun formatDuration(ms: Int): String {
        val totalSec = (ms / 1000).coerceAtLeast(0)
        val hours = totalSec / 3600
        val mins = (totalSec % 3600) / 60
        val secs = totalSec % 60
        return if (hours > 0) String.format(Locale.ROOT, "%d:%02d:%02d", hours, mins, secs)
        else String.format(Locale.ROOT, "%d:%02d", mins, secs)
    }

    private fun formatCount(count: Int): String = when {
        count >= 1_000_000 -> String.format(Locale.ROOT, "%.1fM", count / 1_000_000.0)
        count >= 1_000 -> String.format(Locale.ROOT, "%.1fK", count / 1_000.0)
        else -> count.toString()
    }

    private fun JsonElement.asObj(): JsonObject? = this as? JsonObject
    private fun JsonObject.obj(k: String): JsonObject? = this[k] as? JsonObject
    private fun JsonObject.arr(k: String): JsonArray? = this[k] as? JsonArray
    private fun JsonObject.str(k: String): String? =
        this[k]?.takeUnless { it is JsonNull }?.jsonPrimitive?.contentOrNull
    private fun JsonObject.int(k: String): Int? =
        this[k]?.takeUnless { it is JsonNull }?.jsonPrimitive?.intOrNull
    private fun JsonObject.bool(k: String): Boolean? =
        this[k]?.takeUnless { it is JsonNull }?.jsonPrimitive?.booleanOrNull

    private suspend fun <T> call(label: String, block: suspend () -> T): Result<T> =
        withContext(Dispatchers.IO) {
            runCatching { block() }
                .onFailure { if (it is CancellationException) throw it }
                .onSuccess { Log.d(TAG, "$label ok") }
                .onFailure { Log.w(TAG, "$label failed: ${it.message}") }
        }
}
