package io.github.nodyssey.ui.settings.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import io.github.nodyssey.data.settings.ColorSource
import io.github.nodyssey.data.settings.SettingsRepository
import io.github.nodyssey.data.settings.ThemeMode
import io.github.nodyssey.data.settings.ThemePackId
import io.github.nodyssey.data.settings.UserSettings
import io.github.nodyssey.ui.common.rememberReducedMotionEnabled
import io.github.nodyssey.ui.theme.LocalThemePack
import io.github.nodyssey.ui.theme.ResolvedPalette
import io.github.nodyssey.ui.theme.ThemePack
import io.github.nodyssey.ui.theme.pack
import io.github.plaza.designsys.theme.PlazaCharacterPalette
import io.github.plaza.designsys.theme.PlazaTheme

@Immutable
internal data class ResolvedNodysseyTheme(
    val dark: Boolean,
    val eink: Boolean,
    val reduceMotion: Boolean,
    val palette: ResolvedPalette,
    val pack: ThemePack,
)

/** The only place where a pack, personal colours and platform policy are combined. No platform I/O. */
internal fun resolveNodysseyTheme(
    settings: UserSettings,
    systemDark: Boolean,
    systemReduceMotion: Boolean,
    wallpaperLead: Int? = null,
): ResolvedNodysseyTheme {
    val pack = settings.themePack.pack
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
            eink -> ThemePackId.PLAZA.pack.palette
            settings.usesPersonalPalette -> personalPalette(settings, wallpaperLead)
            else -> pack.palette
        },
        pack = pack,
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
        typography = theme.pack.typography,
        shapes = theme.pack.shapes,
    ) {
        CompositionLocalProvider(
            LocalThemePack provides theme.pack,
            content = content,
        )
    }
}
