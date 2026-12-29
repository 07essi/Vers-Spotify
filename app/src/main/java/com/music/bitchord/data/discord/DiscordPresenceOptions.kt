package com.music.bitchord.data.discord

/**
 * High-level Discord Rich Presence mode presets.
 *
 * [LISTENING_SPOTIFY] uses Discord's native Spotify listening activity header
 * with animated GIF support; console presets set the matching activity verb,
 * name, and Gateway `platform` with clean artwork (no corner icon).
 */
enum class DiscordPresencePreset(
    val value: String,
    val label: String,
    val detail: String,
    val presetType: String? = null,
    val presetName: String? = null,
    val defaultPlatform: String? = null,
) {
    VERS(
        value = "vers",
        label = "Vers (Default)",
        detail = "Listening to Vers ∞",
    ),
    LISTENING_SPOTIFY(
        value = "listening_spotify",
        label = "Listening to Spotify",
        detail = "Shows \"Listening to Spotify\" with the Spotify header logo & GIF",
        presetType = "listening",
        presetName = "Spotify",
    ),
    PLAYING_SPOTIFY(
        value = "playing_spotify",
        label = "Playing Spotify",
        detail = "Shows \"Playing Spotify\"",
        presetType = "playing",
        presetName = "Spotify",
    ),
    LISTENING_PLAYSTATION(
        value = "listening_playstation",
        label = "Listening to PlayStation",
        detail = "Shows \"Listening to PlayStation\" (PS5 platform)",
        presetType = "listening",
        presetName = "PlayStation",
        defaultPlatform = "ps5",
    ),
    PLAYING_PLAYSTATION(
        value = "playing_playstation",
        label = "Playing PlayStation",
        detail = "Shows \"Playing PlayStation\" (PS5 platform)",
        presetType = "playing",
        presetName = "PlayStation",
        defaultPlatform = "ps5",
    ),
    LISTENING_XBOX(
        value = "listening_xbox",
        label = "Listening to Xbox",
        detail = "Shows \"Listening to Xbox\" (Xbox platform)",
        presetType = "listening",
        presetName = "Xbox",
        defaultPlatform = "xbox",
    ),
    PLAYING_XBOX(
        value = "playing_xbox",
        label = "Playing Xbox",
        detail = "Shows \"Playing Xbox\" (Xbox platform)",
        presetType = "playing",
        presetName = "Xbox",
        defaultPlatform = "xbox",
    ),
    LISTENING_META_QUEST(
        value = "listening_meta_quest",
        label = "Listening to Meta Quest",
        detail = "Shows \"Listening to Meta Quest\" (Quest VR platform)",
        presetType = "listening",
        presetName = "Meta Quest",
        defaultPlatform = "meta_quest",
    ),
    PLAYING_META_QUEST(
        value = "playing_meta_quest",
        label = "Playing Meta Quest",
        detail = "Shows \"Playing Meta Quest\" (Quest VR platform)",
        presetType = "playing",
        presetName = "Meta Quest",
        defaultPlatform = "meta_quest",
    ),
    CUSTOM(
        value = "custom",
        label = "Custom (Verb & Name)",
        detail = "Use your own Activity verb and Name in Customize card",
    );

    companion object {
        fun of(value: String?): DiscordPresencePreset =
            entries.firstOrNull { it.value == value } ?: VERS
    }
}

/**
 * Discord Gateway `platform` identifier options.
 *
 * Corner `small_image` artwork overlays are intentionally omitted so the main
 * cover / GIF stays clean.
 */
enum class DiscordPlatformBadge(
    val value: String,
    val label: String,
    val detail: String,
    val gatewayPlatform: String?,
) {
    AUTO(
        value = "auto",
        label = "Auto",
        detail = "Matches the selected Presence mode automatically",
        gatewayPlatform = null,
    ),
    NONE(
        value = "none",
        label = "None",
        detail = "No platform tag",
        gatewayPlatform = null,
    ),
    SPOTIFY(
        value = "spotify",
        label = "Spotify",
        detail = "Spotify link/fallback identity with clean artwork",
        gatewayPlatform = null,
    ),
    PLAYSTATION(
        value = "playstation",
        label = "PlayStation (PS5)",
        detail = "Sets Discord activity platform to PS5",
        gatewayPlatform = "ps5",
    ),
    XBOX(
        value = "xbox",
        label = "Xbox",
        detail = "Sets Discord activity platform to Xbox",
        gatewayPlatform = "xbox",
    ),
    META_QUEST(
        value = "meta_quest",
        label = "Meta Quest VR",
        detail = "Sets Discord activity platform to Meta Quest",
        gatewayPlatform = "meta_quest",
    );

    companion object {
        fun of(value: String?): DiscordPlatformBadge =
            entries.firstOrNull { it.value == value } ?: AUTO
    }
}

/** Verified public PNG brand icons used only as large fallback artwork if no cover is present. */
object DiscordBrandAssets {
    const val SPOTIFY_LOGO_URL =
        "https://storage.googleapis.com/pr-newsroom-wp/1/2023/05/Spotify_Primary_Logo_RGB_Green.png"
    const val PLAYSTATION_LOGO_URL =
        "https://img.icons8.com/color/512/play-station.png"
    const val XBOX_LOGO_URL =
        "https://img.icons8.com/color/512/xbox.png"
    const val META_QUEST_LOGO_URL =
        "https://cdn.discordapp.com/app-icons/1417273808645259344/5634f1e553d95897d930575b5501920d.png?size=512"
}

/** Resolved Gateway activity fields derived from user preset and platform selections. */
data class ResolvedDiscordPresenceConfig(
    val activityType: String,
    val activityName: String,
    val effectiveBadge: DiscordPlatformBadge,
    val platform: String?,
    val smallImageUrls: List<String> = emptyList(),
    val smallText: String? = null,
    val useNativeSpotifyHeader: Boolean = false,
)

object DiscordPresenceResolver {
    fun effectiveBadge(
        badge: DiscordPlatformBadge,
        preset: DiscordPresencePreset,
    ): DiscordPlatformBadge = when (badge) {
        DiscordPlatformBadge.AUTO -> when (preset) {
            DiscordPresencePreset.PLAYING_SPOTIFY,
            DiscordPresencePreset.LISTENING_SPOTIFY -> DiscordPlatformBadge.SPOTIFY
            DiscordPresencePreset.LISTENING_PLAYSTATION,
            DiscordPresencePreset.PLAYING_PLAYSTATION -> DiscordPlatformBadge.PLAYSTATION
            DiscordPresencePreset.LISTENING_XBOX,
            DiscordPresencePreset.PLAYING_XBOX -> DiscordPlatformBadge.XBOX
            DiscordPresencePreset.LISTENING_META_QUEST,
            DiscordPresencePreset.PLAYING_META_QUEST -> DiscordPlatformBadge.META_QUEST
            DiscordPresencePreset.VERS,
            DiscordPresencePreset.CUSTOM -> DiscordPlatformBadge.NONE
        }
        else -> badge
    }

    fun resolve(
        presetValue: String?,
        badgeValue: String?,
        customActivityType: String,
        customActivityName: String,
        defaultAppName: String,
    ): ResolvedDiscordPresenceConfig {
        val preset = DiscordPresencePreset.of(presetValue)
        val requestedBadge = DiscordPlatformBadge.of(badgeValue)
        val badge = effectiveBadge(requestedBadge, preset)
        val useNativeSpotifyHeader = preset == DiscordPresencePreset.LISTENING_SPOTIFY && (
            requestedBadge == DiscordPlatformBadge.AUTO ||
                requestedBadge == DiscordPlatformBadge.SPOTIFY ||
                requestedBadge == DiscordPlatformBadge.NONE
            )

        val (resolvedType, resolvedName) = if (preset.presetType != null && preset.presetName != null) {
            preset.presetType to preset.presetName
        } else {
            val rawName = customActivityName.trim().ifEmpty { defaultAppName }
            val cleanName = if (rawName.equals("Vers", ignoreCase = true)) defaultAppName else rawName
            customActivityType to cleanName
        }

        val resolvedPlatform = when {
            useNativeSpotifyHeader -> null
            requestedBadge == DiscordPlatformBadge.AUTO -> preset.defaultPlatform ?: badge.gatewayPlatform
            else -> badge.gatewayPlatform
        }

        return ResolvedDiscordPresenceConfig(
            activityType = resolvedType,
            activityName = resolvedName,
            effectiveBadge = badge,
            platform = resolvedPlatform,
            smallImageUrls = emptyList(),
            smallText = null,
            useNativeSpotifyHeader = useNativeSpotifyHeader,
        )
    }
}
