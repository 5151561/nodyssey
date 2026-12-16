package io.github.nodyssey.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class HomePostLayoutTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun `old and unknown layouts fall back without losing the selected character`() =
        runTest {
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
                directory.root.resolve("settings.preferences_pb")
            }
            val repository = SettingsRepository(store)
            store.edit { it[stringPreferencesKey("preset_id")] = "miku" }
            val old = repository.settings.first()
            assertNull(old.homePostLayout)
            assertTrue(old.usesPersonalPalette)
            assertEquals("miku", old.presetId)

            repository.setHomePostLayout(HomePostLayout.COMPACT)
            val key = stringPreferencesKey("home_post_layout")
            assertEquals("compact", store.data.first()[key])
            store.edit { it[key] = "future-layout" }
            assertEquals(old, repository.settings.first())
        }

    @Test
    fun `apply and individual reset leave old colour candidates and accessibility choices intact`() =
        runTest {
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
                directory.root.resolve("settings.preferences_pb")
            }
            val repository = SettingsRepository(store)
            repository.setThemeMode(ThemeMode.DARK)
            repository.selectCustomSeed(0xff536a8b.toInt())
            repository.saveTheme("Slate", 0xff536a8b.toInt())
            repository.setWallpaperSeed(0xff8b6853.toInt())
            repository.setThemeAppearance(ThemeAppearance.SOFT)
            repository.setHomePostLayout(HomePostLayout.CARD)
            repository.setSettingsGroupStyle(SettingsGroupStyle.CARDS)

            repository.setSettingsGroupStyle(null)
            val partlyReset = repository.settings.first()
            assertEquals(HomePostLayout.CARD, partlyReset.homePostLayout)
            assertEquals(ThemeAppearance.SOFT, partlyReset.themeAppearance)
            assertNull(partlyReset.settingsGroupStyle)
            assertTrue(partlyReset.usesPersonalPalette)

            repository.applyThemePack(ThemePackId.NIGHT_HARBOR, keepPersonalPalette = true)
            val kept = SettingsRepository(store).settings.first()
            assertEquals(partlyReset.copy(themePack = ThemePackId.NIGHT_HARBOR, themeAppearance = null, homePostLayout = null), kept)

            repository.applyThemePack(ThemePackId.PLAZA, keepPersonalPalette = false)
            val applied = repository.settings.first()
            assertFalse(applied.usesPersonalPalette)
            assertEquals(kept.copy(themePack = ThemePackId.PLAZA, personalPalette = false), applied)
            repository.setPersonalPalette(true)
            assertEquals(kept.copy(themePack = ThemePackId.PLAZA), repository.settings.first())
        }

    @Test
    fun `removed packs and unknown slot values fall back without erasing choices from another version`() =
        runTest {
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
                directory.root.resolve("settings.preferences_pb")
            }
            val key = stringPreferencesKey("theme_pack")
            store.edit {
                it[key] = "future"
                it[stringPreferencesKey("theme_settings_group")] = "future"
                it[stringPreferencesKey("theme_appearance")] = "future"
                it[stringPreferencesKey("home_post_layout")] = "compact"
            }

            val settings = SettingsRepository(store).settings.first()
            assertEquals(ThemePackId.PLAZA, settings.themePack)
            assertNull(settings.themeAppearance)
            assertNull(settings.settingsGroupStyle)
            assertEquals(HomePostLayout.COMPACT, settings.homePostLayout)
            assertEquals("future", store.data.first()[key])
        }

    @Test
    fun `a palette switch preserves the component and a layout switch preserves both colour sources`() =
        runTest {
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
                directory.root.resolve("settings.preferences_pb")
            }
            val repository = SettingsRepository(store)
            repository.setPresetId("miku")
            repository.setWallpaperSeed(0xff536a8b.toInt())
            repository.setColorSource(ColorSource.WALLPAPER)
            val wallpaper = repository.settings.first()
            repository.setHomePostLayout(HomePostLayout.COMPACT)
            assertEquals(wallpaper.copy(homePostLayout = HomePostLayout.COMPACT), repository.settings.first())

            repository.setColorSource(ColorSource.PRESET)
            val character = wallpaper.copy(colorSource = ColorSource.PRESET)
            assertEquals(character.copy(homePostLayout = HomePostLayout.COMPACT), SettingsRepository(store).settings.first())
            repository.setHomePostLayout(null)
            assertEquals(character, repository.settings.first())
        }
}
