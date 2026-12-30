package io.github.nodyssey.data.settings

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ThemePackTest {
    @get:Rule
    val directory = TemporaryFolder()

    @Test
    fun `legacy character selection survives switching packs without an explicit palette flag`() =
        runTest {
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
                directory.root.resolve("settings.preferences_pb")
            }
            store.edit {
                it[stringPreferencesKey("preset_id")] = "miku"
                it[stringPreferencesKey("home_post_layout")] = "card"
            }
            val repository = SettingsRepository(store)
            repository.setThemePack(ThemePackId.NIGHT_HARBOR)
            val settings = SettingsRepository(store).settings.first()
            assertEquals(ThemePackId.NIGHT_HARBOR, settings.themePack)
            assertTrue(settings.usesPersonalPalette)
            assertEquals("miku", settings.presetId)
        }

    @Test
    fun `switching packs preserves enabled and disabled colour choices and dark mode`() =
        runTest {
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
                directory.root.resolve("settings.preferences_pb")
            }
            val repository = SettingsRepository(store)
            repository.setThemeMode(ThemeMode.DARK)
            repository.selectCustomSeed(0xff536a8b.toInt())
            repository.saveTheme("Slate", 0xff536a8b.toInt())
            repository.setWallpaperSeed(0xff8b6853.toInt())
            val original = repository.settings.first()
            repository.setThemePack(ThemePackId.NIGHT_HARBOR)
            assertEquals(original.copy(themePack = ThemePackId.NIGHT_HARBOR), SettingsRepository(store).settings.first())

            repository.setPersonalPalette(false)
            repository.setThemePack(ThemePackId.PLAZA)
            assertEquals(original.copy(personalPalette = false), repository.settings.first())
            repository.setPersonalPalette(true)
            assertEquals(original, repository.settings.first())
        }

    @Test
    fun `unknown packs fall back without erasing choices from another version`() =
        runTest {
            val store = PreferenceDataStoreFactory.create(scope = backgroundScope) {
                directory.root.resolve("settings.preferences_pb")
            }
            val key = stringPreferencesKey("theme_pack")
            store.edit {
                it[key] = "future"
                it[stringPreferencesKey("home_post_layout")] = "compact"
            }

            val settings = SettingsRepository(store).settings.first()
            assertEquals(ThemePackId.PLAZA, settings.themePack)
            assertEquals("future", store.data.first()[key])
        }
}
