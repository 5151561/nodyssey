package io.github.nodyssey.ui.settings.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.nodyssey.data.settings.ColorSource
import io.github.nodyssey.data.settings.HomePostLayout
import io.github.nodyssey.data.settings.PaletteStyle
import io.github.nodyssey.data.settings.SettingsGroupStyle
import io.github.nodyssey.data.settings.SettingsRepository
import io.github.nodyssey.data.settings.ThemeAppearance
import io.github.nodyssey.data.settings.ThemeMode
import io.github.nodyssey.data.settings.ThemePackId
import io.github.nodyssey.data.settings.UserSettings
import io.github.nodyssey.ui.common.rememberReducedMotionEnabled
import io.github.nodyssey.ui.postlist.LocalHomePostLayout
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.theme_pack_night_harbor
import io.github.nodyssey.ui.resources.theme_pack_night_harbor_caption
import io.github.nodyssey.ui.resources.theme_pack_plaza
import io.github.nodyssey.ui.resources.theme_pack_plaza_caption
import io.github.nodyssey.ui.settings.LocalSettingsGroupStyle
import io.github.plaza.designsys.theme.PlazaCharacterPalette
import io.github.plaza.designsys.theme.PlazaTheme
import org.jetbrains.compose.resources.StringResource

internal data class ThemePack(
    val id: ThemePackId,
    val name: StringResource,
    val caption: StringResource,
    val palette: ResolvedPalette,
    val appearance: ThemeAppearance,
    val posts: HomePostLayout,
    val settingsGroups: SettingsGroupStyle,
)

internal object ThemePacks {
    val all: List<ThemePack> =
        listOf(
            ThemePack(
                id = ThemePackId.PLAZA,
                name = Res.string.theme_pack_plaza,
                caption = Res.string.theme_pack_plaza_caption,
                palette = ResolvedPalette(SettingsRepository.DEFAULT_SEED_COLOR, PaletteStyle.SOFT),
                appearance = ThemeAppearance.SOFT,
                posts = HomePostLayout.CARD,
                settingsGroups = SettingsGroupStyle.CARDS,
            ),
            ThemePack(
                id = ThemePackId.NIGHT_HARBOR,
                name = Res.string.theme_pack_night_harbor,
                caption = Res.string.theme_pack_night_harbor_caption,
                palette = ResolvedPalette(0xFF414F9E.toInt(), PaletteStyle.NEUTRAL),
                appearance = ThemeAppearance.EDITORIAL,
                posts = HomePostLayout.COMPACT,
                settingsGroups = SettingsGroupStyle.DIVIDED,
            ),
        )
    private val byId = all.associateBy(ThemePack::id)

    init {
        check(all.size == byId.size && ThemePackId.entries.all { it in byId })
    }

    operator fun get(id: ThemePackId): ThemePack = byId.getValue(id)
}

@Immutable
internal data class ResolvedPalette(
    val seed: Int,
    val style: PaletteStyle,
    val character: PlazaCharacterPalette? = null,
    val useSystemPalette: Boolean = false,
)

@Immutable
internal data class ResolvedNodysseyTheme(
    val dark: Boolean,
    val eink: Boolean,
    val reduceMotion: Boolean,
    val palette: ResolvedPalette,
    val appearance: ThemeAppearance,
    val posts: HomePostLayout,
    val settingsGroups: SettingsGroupStyle,
)

/** The only place where a pack, user overrides and platform policy are combined. No platform I/O. */
internal fun resolveNodysseyTheme(
    settings: UserSettings,
    systemDark: Boolean,
    systemReduceMotion: Boolean,
    wallpaperLead: Int? = null,
): ResolvedNodysseyTheme {
    val pack = ThemePacks[settings.themePack]
    val eink = settings.einkMode
    return ResolvedNodysseyTheme(
        dark = !eink && when (settings.themeMode) {
            ThemeMode.SYSTEM -> systemDark
            ThemeMode.LIGHT -> false
            ThemeMode.DARK -> true
        },
        eink = eink,
        reduceMotion = eink || systemReduceMotion,
        // PlazaTheme supplies the actual e-ink scheme. Don't pass dynamic/character inputs in this
        // branch; their settings remain available as soon as the reader leaves e-ink.
        palette = when {
            eink -> ThemePacks[ThemePackId.PLAZA].palette
            settings.usesPersonalPalette -> personalPalette(settings, wallpaperLead)
            else -> pack.palette
        },
        appearance = settings.themeAppearance ?: pack.appearance,
        posts = settings.homePostLayout ?: pack.posts,
        settingsGroups = settings.settingsGroupStyle ?: pack.settingsGroups,
    )
}

private fun personalPalette(settings: UserSettings, wallpaperLead: Int?): ResolvedPalette {
    val seed = when (settings.colorSource) {
        ColorSource.PRESET -> SettingsRepository.DEFAULT_SEED_COLOR

        ColorSource.CUSTOM -> settings.seedColor

        ColorSource.WALLPAPER ->
            if (settings.wallpaperAutoUpdate) {
                wallpaperLead ?: settings.wallpaperSeed
            } else {
                settings.wallpaperSeed ?: wallpaperLead
            } ?: SettingsRepository.DEFAULT_SEED_COLOR
    }
    return ResolvedPalette(
        seed = seed,
        style = settings.paletteStyle,
        character = activeCharacterPalette(settings),
        useSystemPalette = settings.colorSource == ColorSource.WALLPAPER && settings.wallpaperSystemPalette,
    )
}

/** The personal palette editor shows the stored source even when it isn't active. */
internal fun activeCharacterPalette(settings: UserSettings): PlazaCharacterPalette? =
    if (settings.colorSource == ColorSource.PRESET) presetById(settings.presetId).palette else null

@Composable
internal fun rememberResolvedNodysseyTheme(settings: UserSettings): ResolvedNodysseyTheme {
    val systemDark = !settings.einkMode && settings.themeMode == ThemeMode.SYSTEM && isSystemInDarkTheme()
    val systemReduceMotion = rememberReducedMotionEnabled()
    // Wallpaper extraction is the platform part of resolution. Never fetch it for an inactive
    // override or an e-ink session. PlazaTheme still makes the OS palette vs. seed-fallback choice.
    val wallpaper =
        if (!settings.einkMode && settings.usesPersonalPalette && settings.colorSource == ColorSource.WALLPAPER) {
            rememberWallpaperPalette(retryKey = 0).candidates.firstOrNull()?.toArgb()
        } else {
            null
        }
    return remember(settings, systemDark, systemReduceMotion, wallpaper) {
        resolveNodysseyTheme(settings, systemDark, systemReduceMotion, wallpaper)
    }
}

/** One stable theme boundary above navigation, also used by the host-render and integration tests. */
@Composable
internal fun NodysseyTheme(
    theme: ResolvedNodysseyTheme,
    fontScale: Float,
    oneHandMode: Boolean,
    content: @Composable () -> Unit,
) {
    PlazaTheme(
        darkTheme = theme.dark,
        seedColor = Color(theme.palette.seed),
        paletteStyle = theme.palette.style.toPlaza(),
        characterPalette = theme.palette.character,
        useSystemPalette = theme.palette.useSystemPalette,
        fontScale = fontScale,
        oneHandMode = oneHandMode,
        reducedMotion = theme.reduceMotion,
        einkMode = theme.eink,
        typography = theme.appearance.typography,
        shapes = theme.appearance.shapes,
    ) {
        CompositionLocalProvider(
            LocalHomePostLayout provides theme.posts,
            LocalSettingsGroupStyle provides theme.settingsGroups,
            content = content,
        )
    }
}
