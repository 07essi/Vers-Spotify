package com.music.bitchord.ui.screens

import com.music.bitchord.ui.icons.SfIcons
import com.music.bitchord.auth.clearSpotifyWebSession
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.HorizontalDivider
import com.music.bitchord.sharedui.resources.Res
import com.music.bitchord.sharedui.resources.spotify_logo
import org.jetbrains.compose.resources.painterResource
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.rounded.Cloud
import androidx.compose.material.icons.rounded.GraphicEq
import androidx.compose.material.icons.rounded.History
import androidx.compose.material.icons.rounded.SwitchAccount
import androidx.compose.material.icons.rounded.Tune
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import com.music.bitchord.auth.clearAppleMusicWebSession
import com.music.bitchord.data.YtMusicRepository
import com.music.bitchord.data.sources.AppleMusicSource
import com.music.bitchord.data.sources.SourceKind
import com.music.bitchord.data.sources.SourceRegistry
import com.music.bitchord.data.spotify.SpotifyOAuthManager
import com.music.bitchord.data.stats.SpotifyReplaySync
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.material3.MaterialTheme
import com.music.bitchord.ui.components.IosSwitch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.music.bitchord.R
import com.music.bitchord.data.model.Account
import com.music.bitchord.data.settings.AppSettings
import kotlin.math.roundToInt

@Composable
fun AccountAndScrobblingScreen(
    signedIn: Boolean,
    account: Account?,
    channelName: String?,
    onSignIn: () -> Unit,
    onSwitchChannel: () -> Unit,
    onSignOut: () -> Unit,
    onOpenListenBrainzLogin: () -> Unit,
    onOpenLastfmLogin: () -> Unit,
    onOpenDiscord: () -> Unit,
    onOpenSpotify: () -> Unit,
    onOpenSpotifyCanvas: () -> Unit = onOpenSpotify,
    onOpenAppleMusicLogin: () -> Unit = {},
    contentPadding: PaddingValues,
    modifier: Modifier = Modifier,
) {
    val lastfmEnabled by AppSettings.lastfmEnabled.collectAsStateWithLifecycle()
    val lastfmUsername by AppSettings.lastfmUsername.collectAsStateWithLifecycle()
    val lastfmSessionKey by AppSettings.lastfmSessionKey.collectAsStateWithLifecycle()
    val lastfmScrobbleEnabled by AppSettings.lastfmScrobbleEnabled.collectAsStateWithLifecycle()
    val lastfmNowPlayingEnabled by AppSettings.lastfmNowPlaying.collectAsStateWithLifecycle()
    val lastfmPrimaryArtistOnly by AppSettings.lastfmPrimaryArtistOnly.collectAsStateWithLifecycle()
    val scrobbleMinDuration by AppSettings.scrobbleMinDuration.collectAsStateWithLifecycle()
    val scrobbleDelayPercent by AppSettings.scrobbleDelayPercent.collectAsStateWithLifecycle()
    val scrobbleDelaySeconds by AppSettings.scrobbleDelaySeconds.collectAsStateWithLifecycle()
    val listenBrainzEnabled by AppSettings.listenBrainzEnabled.collectAsStateWithLifecycle()
    val listenBrainzToken by AppSettings.listenBrainzToken.collectAsStateWithLifecycle()
    val listenBrainzPrimaryArtistOnly by AppSettings.listenBrainzPrimaryArtistOnly.collectAsStateWithLifecycle()
    val discordToken by AppSettings.discordToken.collectAsStateWithLifecycle()
    val discordUsername by AppSettings.discordUsername.collectAsStateWithLifecycle()
    val discordRpcEnabled by AppSettings.discordRpcEnabled.collectAsStateWithLifecycle()
    val spotifySpdcCookie by AppSettings.spotifySpdcToken.collectAsStateWithLifecycle()
    val spotifyOAuthLinked = SpotifyOAuthManager.hasTokens()
    val spotifyConnected = spotifyOAuthLinked || spotifySpdcCookie.isNotBlank()
    val appleMusicToken by AppSettings.appleMusicUserToken.collectAsStateWithLifecycle()
    val appleMusicStorefront by AppSettings.appleMusicStorefront.collectAsStateWithLifecycle()
    val appleMusicConnected = appleMusicToken.isNotBlank()
    var showAppleTokenDialog by remember { mutableStateOf(false) }
    val replaySyncing by SpotifyReplaySync.syncing.collectAsStateWithLifecycle()
    val replaySummary by SpotifyReplaySync.summaryText.collectAsStateWithLifecycle()
    val replayError by SpotifyReplaySync.lastError.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()
    val youtubePremiumAudio by AppSettings.youtubePremiumAudio.collectAsStateWithLifecycle()

    Column(
        modifier = modifier
            .fillMaxWidth()
            .verticalScroll(rememberScrollState())
            .padding(contentPadding),
    ) {
        SettingsPageTitle(stringResource(R.string.account_integrations))

        // One card: who is signed in, which profile is listening, and the way
        // out, with the explanation of profiles underneath.
        SettingsGroup(
            header = stringResource(R.string.spotify),
            footer = if (signedIn && !YtMusicRepository.useSpotifyBackend) {
                stringResource(R.string.account_profiles_help)
            } else {
                stringResource(R.string.spotify_connect_subtitle)
            },
            topSpacing = 0.dp,
        ) {
            AccountCard(
                signedIn = signedIn || spotifyConnected,
                account = account,
                onSignIn = onSignIn,
                onClick = if (YtMusicRepository.useSpotifyBackend) onOpenSpotify else onSwitchChannel,
                grouped = true,
            )
            if (signedIn && !YtMusicRepository.useSpotifyBackend) {
                FullWidthDivider()
                SettingsRow(
                    icon = SfIcons.SwitchAccount,
                    title = stringResource(R.string.listen_as),
                    subtitle = channelName ?: stringResource(R.string.default_youtube_profile),
                    onClick = onSwitchChannel,
                )
            }
            RowDivider()
            SettingsRow(
                iconPainter = painterResource(Res.drawable.spotify_logo),
                title = "Spotify Library & Playlists",
                subtitle = when {
                    spotifyOAuthLinked && spotifySpdcCookie.isNotBlank() ->
                        "Connected (OAuth PKCE & WebPlayer) · Browse your library"
                    spotifyOAuthLinked ->
                        "Connected (OAuth PKCE) · Browse your library"
                    spotifySpdcCookie.isNotBlank() ->
                        "Connected (WebPlayer sp_dc) · Browse your library"
                    else -> stringResource(R.string.tap_to_connect)
                },
                onClick = { if (spotifyConnected) onOpenSpotify() else onSignIn() },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.AutoAwesome,
                title = stringResource(R.string.youtube_premium_audio),
                subtitle = stringResource(R.string.youtube_premium_audio_subtitle),
                trailing = {
                    IosSwitch(
                        checked = youtubePremiumAudio,
                        onCheckedChange = AppSettings::setYoutubePremiumAudio,
                    )
                },
                onClick = { AppSettings.setYoutubePremiumAudio(!youtubePremiumAudio) },
            )
            RowDivider()
            SettingsRow(
                icon = androidx.compose.material.icons.Icons.Rounded.Sync,
                title = "Sync Spotify Listening to Replay & Re-Wrapped",
                subtitle = when {
                    replaySyncing -> "Syncing your Spotify top tracks, artists, genres & recent plays…"
                    replayError != null -> "Last sync failed: $replayError · Tap to retry"
                    replaySummary != null -> "Synced $replaySummary · Tap to refresh"
                    else -> "Import your Spotify Top Tracks, Artists, Genres & Recent History"
                },
                onClick = {
                    if (!replaySyncing) {
                        scope.launch { SpotifyReplaySync.sync(force = true) }
                    }
                },
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.Tune,
                title = "Spotify Canvas & sp_dc Cookie",
                subtitle = if (spotifySpdcCookie.isNotBlank()) {
                    "sp_dc active · Configure Canvas & WebPlayer session"
                } else {
                    "Set up sp_dc for Canvas looping covers & WebPlayer"
                },
                onClick = onOpenSpotifyCanvas,
            )
            RowDivider()
            SettingsRow(
                icon = androidx.compose.material.icons.Icons.Rounded.Refresh,
                title = if (spotifyConnected) "Reconnect / Switch Spotify Account" else stringResource(R.string.spotify_sign_in),
                subtitle = "Re-authorize Spotify OAuth + 320 kbps Rust playback session",
                onClick = onSignIn,
            )
            if (signedIn || spotifyConnected) {
                FullWidthDivider()
                DestructiveRow(
                    label = stringResource(R.string.spotify_disconnect),
                    onClick = {
                        clearSpotifyWebSession()
                        AppSettings.setSpotifySpdcToken("")
                        if (signedIn) onSignOut()
                    },
                )
            }
        }

        SettingsGroup(
            header = stringResource(R.string.rich_presence),
            footer = stringResource(R.string.rich_presence_footer),
        ) {
            SettingsRow(
                icon = ImageVector.vectorResource(R.drawable.ic_discord),
                title = "Discord",
                subtitle = when {
                    discordToken.isEmpty() -> stringResource(R.string.tap_to_connect)
                    !discordRpcEnabled -> stringResource(R.string.connected_presence_off)
                    discordUsername.isNotEmpty() -> stringResource(R.string.sharing_as, discordUsername)
                    else -> stringResource(R.string.sharing_listens)
                },
                onClick = onOpenDiscord,
            )
        }

        SettingsGroup(
            header = "Apple Music (Lossless ALAC)",
            footer = "Sign in with your Apple Music subscription to stream ALAC Lossless & Hi-Res tracks.",
        ) {
            SettingsRow(
                icon = SfIcons.MusicNote,
                title = if (appleMusicConnected) "Apple Music Connected" else "Sign in to Apple Music",
                subtitle = if (appleMusicConnected) {
                    val region = appleMusicStorefront.ifBlank { "auto" }.uppercase()
                    "Active ($region) · ALAC Lossless enabled in Sources"
                } else {
                    "Tap to sign in on music.apple.com"
                },
                onClick = onOpenAppleMusicLogin,
            )
            RowDivider()
            SettingsRow(
                icon = SfIcons.Key,
                title = "Paste media-user-token",
                subtitle = if (appleMusicConnected) {
                    "Token saved · Tap to replace"
                } else {
                    "Enter your Apple Music media-user-token cookie manually"
                },
                onClick = { showAppleTokenDialog = true },
            )
            if (appleMusicConnected) {
                FullWidthDivider()
                DestructiveRow(
                    label = "Disconnect Apple Music",
                    onClick = {
                        clearAppleMusicWebSession()
                        AppSettings.clearAppleMusicAccount()
                        SourceRegistry.setKindEnabled(SourceKind.APPLE_MUSIC, false)
                    },
                )
            }
        }

        if (AppSettings.scrobblingAvailable) {
            SettingsGroup(
                header = stringResource(R.string.scrobbling),
                footer = stringResource(R.string.scrobbling_footer),
            ) {
                SettingsRow(
                    icon = SfIcons.Cloud,
                    title = "ListenBrainz",
                    subtitle = if (listenBrainzEnabled && listenBrainzToken.isNotBlank()) {
                        stringResource(R.string.connected)
                    } else {
                        stringResource(R.string.enter_token_to_enable)
                    },
                    trailing = {
                        IosSwitch(
                            checked = listenBrainzEnabled,
                            onCheckedChange = { checked ->
                                if (checked && listenBrainzToken.isBlank()) {
                                    onOpenListenBrainzLogin()
                                } else {
                                    AppSettings.setListenBrainzEnabled(checked)
                                }
                            },
                        )
                    },
                    onClick = onOpenListenBrainzLogin,
                )
                if (listenBrainzEnabled && listenBrainzToken.isNotBlank()) {
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.scrobble_primary_artist_only),
                        subtitle = stringResource(R.string.scrobble_primary_artist_only_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = listenBrainzPrimaryArtistOnly,
                                onCheckedChange = AppSettings::setListenBrainzPrimaryArtistOnly,
                            )
                        },
                        onClick = { AppSettings.setListenBrainzPrimaryArtistOnly(!listenBrainzPrimaryArtistOnly) },
                    )
                }
                RowDivider()
                SettingsRow(
                    icon = SfIcons.History,
                    title = "Last.fm",
                    subtitle = if (lastfmSessionKey.isNotBlank()) {
                        stringResource(R.string.signed_in_as, lastfmUsername)
                    } else {
                        stringResource(R.string.tap_to_sign_in)
                    },
                    trailing = {
                        IosSwitch(
                            checked = lastfmEnabled,
                            onCheckedChange = { checked ->
                                if (checked && lastfmSessionKey.isBlank()) {
                                    onOpenLastfmLogin()
                                } else {
                                    AppSettings.setLastfmEnabled(checked)
                                }
                            },
                        )
                    },
                    onClick = {
                        if (lastfmSessionKey.isNotBlank()) {
                            AppSettings.setLastfmSessionKey("")
                            AppSettings.setLastfmUsername("")
                            AppSettings.setLastfmEnabled(false)
                            AppSettings.setLastfmScrobbleEnabled(false)
                            AppSettings.setLastfmNowPlaying(false)
                        } else {
                            onOpenLastfmLogin()
                        }
                    },
                )
                if (lastfmEnabled && lastfmSessionKey.isNotBlank()) {
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.scrobble_tracks),
                        subtitle = stringResource(R.string.scrobble_tracks_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = lastfmScrobbleEnabled,
                                onCheckedChange = AppSettings::setLastfmScrobbleEnabled,
                            )
                        },
                        onClick = { AppSettings.setLastfmScrobbleEnabled(!lastfmScrobbleEnabled) },
                    )
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.scrobble_primary_artist_only),
                        subtitle = stringResource(R.string.scrobble_primary_artist_only_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = lastfmPrimaryArtistOnly,
                                onCheckedChange = AppSettings::setLastfmPrimaryArtistOnly,
                            )
                        },
                        onClick = { AppSettings.setLastfmPrimaryArtistOnly(!lastfmPrimaryArtistOnly) },
                    )
                    RowDivider()
                    SettingsRow(
                        icon = SfIcons.GraphicEq,
                        title = stringResource(R.string.now_playing),
                        subtitle = stringResource(R.string.lastfm_now_playing_subtitle),
                        trailing = {
                            IosSwitch(
                                checked = lastfmNowPlayingEnabled,
                                onCheckedChange = AppSettings::setLastfmNowPlaying,
                            )
                        },
                        onClick = { AppSettings.setLastfmNowPlaying(!lastfmNowPlayingEnabled) },
                    )
                }
            }

            if (lastfmEnabled && lastfmSessionKey.isNotBlank()) {
                SettingsGroup(header = stringResource(R.string.scrobble_timing)) {
                    SliderRow(
                        icon = SfIcons.Tune,
                        title = stringResource(R.string.min_song_duration),
                        subtitle = stringResource(R.string.min_song_duration_subtitle),
                        value = "${scrobbleMinDuration}s",
                        sliderValue = scrobbleMinDuration.toFloat(),
                        onSliderValue = { AppSettings.setScrobbleMinDuration(it.roundToInt()) },
                        valueRange = 15f..120f,
                        steps = 20,
                    )
                    RowDivider()
                    SliderRow(
                        icon = SfIcons.Tune,
                        title = stringResource(R.string.scrobble_delay),
                        subtitle = stringResource(R.string.scrobble_delay_subtitle),
                        value = "${(scrobbleDelayPercent * 100).roundToInt()}%",
                        sliderValue = scrobbleDelayPercent,
                        onSliderValue = { AppSettings.setScrobbleDelayPercent(it) },
                        valueRange = 0.1f..1.0f,
                        steps = 8,
                    )
                    RowDivider()
                    SliderRow(
                        icon = SfIcons.Tune,
                        title = stringResource(R.string.max_delay),
                        subtitle = stringResource(R.string.max_delay_subtitle),
                        value = "${scrobbleDelaySeconds}s",
                        sliderValue = scrobbleDelaySeconds.toFloat(),
                        onSliderValue = { AppSettings.setScrobbleDelaySeconds(it.roundToInt()) },
                        valueRange = 30f..300f,
                        steps = 26,
                    )
                }
            }
        } else {
            // Left in place rather than dropped: a section that simply vanishes
            // reads as a feature that never existed, and this one is coming back.
            // The rows are dimmed and inert via `enabled = false`.
            SettingsGroup(
                header = stringResource(R.string.scrobbling),
                footer = stringResource(R.string.scrobbling_paused_footer),
            ) {
                SettingsRow(
                    icon = SfIcons.Cloud,
                    title = "ListenBrainz",
                    subtitle = stringResource(R.string.back_in_future_version),
                    enabled = false,
                )
                RowDivider()
                SettingsRow(
                    icon = SfIcons.History,
                    title = "Last.fm",
                    subtitle = stringResource(R.string.back_in_future_version),
                    enabled = false,
                )
            }
        }

        Spacer(Modifier.height(24.dp))
    }

    if (showAppleTokenDialog) {
        var tokenInput by remember { mutableStateOf(appleMusicToken) }
        AlertDialog(
            onDismissRequest = { showAppleTokenDialog = false },
            title = { Text("Apple Music Token") },
            text = {
                OutlinedTextField(
                    value = tokenInput,
                    onValueChange = { tokenInput = it },
                    label = { Text("media-user-token") },
                    singleLine = false,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth(),
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        val cleaned = tokenInput.trim()
                        showAppleTokenDialog = false
                        if (cleaned.isNotEmpty()) {
                            AppSettings.setAppleMusicAccount(cleaned)
                            SourceRegistry.setKindEnabled(SourceKind.APPLE_MUSIC, true)
                            scope.launch {
                                val sf = withContext(Dispatchers.IO) {
                                    AppleMusicSource.fetchStorefront(cleaned)
                                }
                                if (!sf.isNullOrBlank()) {
                                    AppSettings.setAppleMusicAccount(cleaned, sf)
                                }
                            }
                        } else {
                            AppSettings.clearAppleMusicAccount()
                            SourceRegistry.setKindEnabled(SourceKind.APPLE_MUSIC, false)
                        }
                    },
                ) {
                    Text(stringResource(R.string.save))
                }
            },
            dismissButton = {
                TextButton(onClick = { showAppleTokenDialog = false }) {
                    Text(stringResource(R.string.cancel))
                }
            },
        )
    }
}

/** A hairline across the whole card, for setting a destructive row apart from the rows above it. */
@Composable
private fun FullWidthDivider() {
    HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outline)
}
