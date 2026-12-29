# Changelog

## v1.10.1 — 2026-12-29
- Initial public **Vers-Spotify** (`com.music.vers`, `versionCode 43`) release maintained by Sanchit Sharma (@07essi), forked under **GPL-3.0** from [kushagrasinghx/BitChord](https://github.com/kushagrasinghx/BitChord).
- Published release-signed `Vers-Spotify-arm64.apk` and `Vers-Spotify-universal.apk` with `SHA256SUMS.txt`.
- Includes custom 3D icon assets, `native/spotify-rust/` core (`SpotifyRustBridge.kt`), Discord VR/presence extensions (`DiscordVrStatus.kt`, `DiscordPresenceOptions.kt`, `DiscordGifConverter.kt`, `SpotifyBroadcastBridge.kt`), and `SpotifyReplaySync.kt`.
- Excluded signing keystores, `local.properties`, and `.env` from source control.
