package io.github.nodyssey.ui.settings.theme

import io.github.nodyssey.data.settings.ColorSource
import io.github.nodyssey.data.settings.HomePostLayout
import io.github.nodyssey.data.settings.PaletteStyle
import io.github.nodyssey.data.settings.SettingsGroupStyle
import io.github.nodyssey.data.settings.ThemeAppearance
import io.github.nodyssey.data.settings.ThemeMode
import io.github.nodyssey.data.settings.ThemePackId
import io.github.nodyssey.data.settings.UserSettings
import io.github.plaza.designsys.theme.PlazaCharacterPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NodysseyThemeTest {
    @Test
    fun `the legacy default and night harbor pick different independently overrideable specs`() {
        val plaza = resolveNodysseyTheme(UserSettings(), systemDark = false, systemReduceMotion = false)
        val harborSettings = UserSettings(themePack = ThemePackId.NIGHT_HARBOR)
        val harbor = resolveNodysseyTheme(harborSettings, systemDark = false, systemReduceMotion = false)
        assertEquals(HomePostLayout.CARD, plaza.posts)
        assertEquals(ThemeAppearance.SOFT, plaza.appearance)
        assertEquals(SettingsGroupStyle.CARDS, plaza.settingsGroups)
        assertEquals(HomePostLayout.COMPACT, harbor.posts)
        assertEquals(ThemeAppearance.EDITORIAL, harbor.appearance)
        assertEquals(SettingsGroupStyle.DIVIDED, harbor.settingsGroups)

        val classicPostsOnly = resolveNodysseyTheme(
            harborSettings.copy(homePostLayout = HomePostLayout.CARD),
            systemDark = false,
            systemReduceMotion = false,
        )
        assertEquals(harbor.copy(posts = HomePostLayout.CARD), classicPostsOnly)
        val mixed = resolveNodysseyTheme(
            UserSettings(
                presetId = "miku",
                themeAppearance = ThemeAppearance.EDITORIAL,
                settingsGroupStyle = SettingsGroupStyle.DIVIDED,
            ),
            systemDark = false,
            systemReduceMotion = false,
        )
        assertEquals(plaza.posts, mixed.posts)
        assertEquals(harbor.appearance, mixed.appearance)
        assertEquals(harbor.settingsGroups, mixed.settingsGroups)
        assertEquals(PlazaCharacterPalette.MIKU, mixed.palette.character)
    }

    @Test
    fun `paper overrides colour and night without overwriting the selection and reduced motion also works alone`() {
        val reader = UserSettings(
            themePack = ThemePackId.NIGHT_HARBOR,
            themeMode = ThemeMode.DARK,
            colorSource = ColorSource.WALLPAPER,
            paletteStyle = PaletteStyle.VIBRANT,
            wallpaperSeed = 0xff244668.toInt(),
        )
        val paper = resolveNodysseyTheme(reader.copy(einkMode = true), systemDark = true, systemReduceMotion = false)
        assertFalse(paper.dark)
        assertTrue(paper.reduceMotion)
        assertFalse(paper.palette.useSystemPalette)

        val reduced = resolveNodysseyTheme(reader, systemDark = false, systemReduceMotion = true)
        assertTrue(reduced.dark)
        assertTrue(reduced.reduceMotion)
        assertTrue(reduced.palette.useSystemPalette)
        assertEquals(0xff244668.toInt(), reduced.palette.seed)
        assertEquals(HomePostLayout.COMPACT, reduced.posts)
        assertNull(reduced.palette.character)
        assertFalse(resolveNodysseyTheme(reader, systemDark = false, systemReduceMotion = false).reduceMotion)
    }

    @Test
    fun `wallpaper prioritizes a live or pinned candidate only when the reader uses that palette`() {
        val settings = UserSettings(
            themePack = ThemePackId.NIGHT_HARBOR,
            colorSource = ColorSource.WALLPAPER,
            wallpaperSeed = 0xff244668.toInt(),
            wallpaperSystemPalette = false,
        )
        val lead = 0xff50450e.toInt()
        val pinned = resolveNodysseyTheme(settings, false, false, wallpaperLead = lead)
        val live = resolveNodysseyTheme(settings.copy(wallpaperAutoUpdate = true), false, false, wallpaperLead = lead)
        val bundled = resolveNodysseyTheme(settings.copy(personalPalette = false), false, false, wallpaperLead = lead)
        assertEquals(0xff244668.toInt(), pinned.palette.seed)
        assertEquals(lead, live.palette.seed)
        assertEquals(0xff414f9e.toInt(), bundled.palette.seed)
        assertEquals(pinned.copy(palette = live.palette), live)
        assertEquals(pinned.copy(palette = bundled.palette), bundled)
    }
}
