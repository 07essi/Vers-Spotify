package com.music.bitchord.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import coil3.compose.AsyncImage
import com.music.bitchord.R
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.model.BrowseType
import com.music.bitchord.data.model.LibraryPage
import com.music.bitchord.data.model.ShelfItem
import com.music.bitchord.data.settings.AppSettings
import com.music.bitchord.data.spotify.SpotifyCatalogRepository
import com.music.bitchord.data.spotify.SpotifyOAuthManager
import com.music.bitchord.data.stats.SpotifyReplaySync
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.spotify_logo
import kotlinx.coroutines.launch
import org.jetbrains.compose.resources.painterResource

private enum class SpotifyLibTab(val label: String) {
    ALL("All"),
    PLAYLISTS("Playlists"),
    ALBUMS("Albums"),
    ARTISTS("Artists"),
}

/**
 * The signed-in Spotify account's full library powered by [SpotifyCatalogRepository]
 * (playlists, mixes, saved albums, followed artists, and liked/recent library access).
 */
@Composable
fun SpotifyLibraryScreen(
    onOpenBrowse: (browseId: String, title: String, subtitle: String?, thumbnailUrl: String?, type: BrowseType) -> Unit,
    onOpenLogin: () -> Unit,
    onOpenTokenSetup: () -> Unit,
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val cookie by AppSettings.spotifySpdcToken.collectAsStateWithLifecycle()
    val hasOAuth = SpotifyOAuthManager.hasTokens()
    val connected = hasOAuth || cookie.isNotBlank()
    val syncing by SpotifyReplaySync.syncing.collectAsStateWithLifecycle()
    val syncSummary by SpotifyReplaySync.summaryText.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    var libraryPage by remember { mutableStateOf<LibraryPage?>(null) }
    var selectedTab by remember { mutableStateOf(SpotifyLibTab.ALL) }
    var loading by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(cookie, hasOAuth) {
        if (!connected) {
            libraryPage = null
            error = null
            return@LaunchedEffect
        }
        loading = true
        error = null
        SpotifyCatalogRepository.library()
            .onSuccess { libraryPage = it }
            .onFailure { error = it.message }
        loading = false
    }

    val rows: List<Pair<ShelfItem, BrowseType>> = remember(libraryPage, selectedTab) {
        val page = libraryPage ?: return@remember emptyList()
        val out = mutableListOf<Pair<ShelfItem, BrowseType>>()
        val likedItem = ShelfItem(
            title = "Liked Songs",
            subtitle = "${page.likedSongs.size}+ saved tracks",
            thumbnailUrl = "https://misc.scdn.co/liked-songs/liked-songs-640.png",
            videoId = null,
            browseId = YtMusicRepository.LIKED_MUSIC,
        )
        if (selectedTab == SpotifyLibTab.ALL || selectedTab == SpotifyLibTab.PLAYLISTS) {
            out += likedItem to BrowseType.PLAYLIST
        }
        page.shelves.forEach { shelf ->
            val lower = shelf.title.lowercase()
            val include = when (selectedTab) {
                SpotifyLibTab.ALL -> true
                SpotifyLibTab.PLAYLISTS -> "playlist" in lower || "mix" in lower || "made for" in lower
                SpotifyLibTab.ALBUMS -> "album" in lower
                SpotifyLibTab.ARTISTS -> "artist" in lower
            }
            if (include) {
                val type = when {
                    "artist" in lower -> BrowseType.ARTIST
                    "album" in lower -> BrowseType.ALBUM
                    else -> BrowseType.PLAYLIST
                }
                shelf.items.forEach { item ->
                    if (item.browseId != null) out += item to type
                }
            }
        }
        out.distinctBy { it.first.browseId }
    }

    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding = contentPadding,
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 8.dp, bottom = 10.dp),
            ) {
                Icon(
                    painter = painterResource(Res.drawable.spotify_logo),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onBackground,
                    modifier = Modifier.size(38.dp),
                )
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text(
                        text = stringResource(R.string.spotify),
                        style = MaterialTheme.typography.displayLarge,
                        color = MaterialTheme.colorScheme.onBackground,
                    )
                    if (connected) {
                        val subtitle = syncSummary?.let { "Synced Replay: $it" }
                            ?: if (SpotifyOAuthManager.isPremium) "Spotify Premium · 320 kbps" else "Connected to Spotify"
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
        if (!connected) {
            item {
                Column(Modifier.padding(horizontal = 20.dp)) {
                    Text(
                        text = stringResource(R.string.spotify_connect_subtitle),
                        style = MaterialTheme.typography.bodyLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    Spacer(Modifier.height(16.dp))
                    Button(onClick = onOpenLogin) {
                        Text(stringResource(R.string.spotify_sign_in))
                    }
                    Spacer(Modifier.height(8.dp))
                    OutlinedButton(onClick = onOpenTokenSetup) {
                        Text(stringResource(R.string.spotify_use_spdc_token))
                    }
                }
            }
        } else {
            item {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SpotifyLibTab.entries.forEach { tab ->
                        FilterChip(
                            selected = selectedTab == tab,
                            onClick = { selectedTab = tab },
                            label = { Text(tab.label, maxLines = 1) },
                        )
                    }
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        enabled = !syncing,
                        onClick = { scope.launch { SpotifyReplaySync.sync(force = true) } },
                    ) {
                        Text(if (syncing) "Syncing Replay…" else "Sync Spotify Replay Data")
                    }
                }
            }
            if (loading) {
                item {
                    Box(Modifier.fillMaxWidth().padding(32.dp), contentAlignment = Alignment.Center) {
                        CircularProgressIndicator()
                    }
                }
            }
            error?.let { message ->
                item {
                    Text(
                        text = message,
                        color = MaterialTheme.colorScheme.error,
                        modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                    )
                }
            }
            items(rows, key = { it.first.browseId ?: it.first.title }) { (item, type) ->
                val browseId = item.browseId ?: return@items
                LibraryRow(
                    title = item.title,
                    subtitle = item.subtitle,
                    imageUrl = item.thumbnailUrl,
                    onClick = {
                        onOpenBrowse(browseId, item.title, item.subtitle, item.thumbnailUrl, type)
                    },
                )
            }
        }
    }
}

@Composable
private fun LibraryRow(
    title: String,
    subtitle: String,
    imageUrl: String?,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        AsyncImage(
            model = imageUrl,
            contentDescription = null,
            contentScale = ContentScale.Crop,
            modifier = Modifier.size(52.dp).clip(RoundedCornerShape(8.dp)),
        )
        Column(Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
                color = MaterialTheme.colorScheme.onBackground,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (subtitle.isNotBlank()) {
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
