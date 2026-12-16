package io.github.nodyssey.ui.settings.theme

import android.os.Looper
import androidx.compose.runtime.getValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import io.github.nodyssey.data.settings.ColorSource
import io.github.nodyssey.data.settings.HomePostLayout
import io.github.nodyssey.data.settings.PaletteStyle
import io.github.nodyssey.data.settings.SavedTheme
import io.github.nodyssey.data.settings.SettingsGroupStyle
import io.github.nodyssey.data.settings.SettingsRepository
import io.github.nodyssey.data.settings.ThemePackId
import io.github.nodyssey.data.settings.UserSettings
import io.github.plaza.designsys.theme.PlazaTheme
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w360dp-h800dp")
class ThemeSettingsScreenTest {
    @get:Rule
    val composeRule = createComposeRule()

    @get:Rule
    val directory = TemporaryFolder()

    /**
     * 色彩风格 steers the generator, and a hand-written preset never reaches it.
     *
     * The five chips stay on screen — they are still the answer under 自定义 and 动态取色 — but they
     * stop being tappable, which is the only honest thing for a control that would do nothing.
     */
    @Test
    fun `色彩风格 goes flat under a hand-written preset`() {
        var style: PaletteStyle? = null
        setScreen(
            settings = UserSettings(colorSource = ColorSource.PRESET, presetId = "miku"),
            onPaletteStyleChange = { style = it },
        )

        // The row is inert, so the menu never opens and there is no 单色 to tap.
        composeRule.onNodeWithText("色彩风格").performScrollTo().performClick()
        composeRule.onNodeWithText("单色").assertDoesNotExist()
        assertNull(style)
    }

    /** 石墨青 is a seed like every other source, so its chips still work. */
    @Test
    fun `色彩风格 still works under 石墨青`() {
        var style: PaletteStyle? = null
        setScreen(
            settings = UserSettings(colorSource = ColorSource.PRESET, personalPalette = true),
            onPaletteStyleChange = { style = it },
        )

        composeRule.onNodeWithText("色彩风格").performScrollTo().performClick()
        composeRule.onNodeWithText("单色").performClick()
        assertEquals(PaletteStyle.MONOCHROME, style)
    }

    /**
     * 新建 starts a theme from nothing. It opened with the name of the theme in use, and saving a new
     * colour under it made a second theme of the same name.
     */
    @Test
    fun `新建 opens the colour sheet without the current theme's name`() {
        val sea = 0xFF2F6D8C.toInt()
        setScreen(
            settings =
            UserSettings(
                colorSource = ColorSource.CUSTOM,
                seedColor = sea,
                savedThemes = listOf(SavedTheme("海雾", sea)),
            ),
        )

        composeRule.onNodeWithText("新建").performScrollTo().performClick()

        composeRule.onAllNodes(hasSetTextAction() and hasText("海雾")).assertCountEquals(0)
    }

    @Test
    fun `a fixed character locks colour generation but still allows a compact feed`() {
        val selected = mutableListOf<HomePostLayout?>()
        setScreen(
            settings = UserSettings(colorSource = ColorSource.PRESET, presetId = "miku"),
            onHomePostLayoutChange = { selected += it },
            onPaletteStyleChange = { error("changing layout must not change the palette") },
        )
        composeRule.onNodeWithText("首页帖子布局").performScrollTo().performClick()
        composeRule.onNodeWithText("紧凑列表").performClick()
        assertEquals(listOf(HomePostLayout.COMPACT), selected)
    }

    @Test
    fun `the theme route keeps a palette during pack apply and restores independent defaults`() {
        val io = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val repository = SettingsRepository(
                PreferenceDataStoreFactory.create(scope = io) { directory.root.resolve("theme.preferences_pb") },
            )
            val initial = runBlocking {
                repository.selectPresetColor("miku")
                repository.setHomePostLayout(HomePostLayout.CARD)
                repository.settings.first()
            }
            val viewModel = ThemeSettingsViewModel(repository)
            composeRule.setContent {
                val settings by repository.settings.collectAsStateWithLifecycle(initialValue = initial)
                NodysseyTheme(rememberResolvedNodysseyTheme(settings), fontScale = 1f, oneHandMode = false) {
                    ThemeSettingsRoute(viewModel, onBack = {})
                }
            }
            composeRule.onNodeWithText("整套主题").performScrollTo().performClick()
            composeRule.onNodeWithText("夜航").performClick()
            composeRule.onNodeWithText("应用并保留自选配色").performClick()
            awaitSettings(repository) { it.themePack == ThemePackId.NIGHT_HARBOR }

            composeRule.onNodeWithText("设置分组").performScrollTo().performClick()
            composeRule.onNodeWithText("浮层卡片", substring = false).performClick()
            awaitSettings(repository) { it.settingsGroupStyle == SettingsGroupStyle.CARDS }

            val mixed = runBlocking { repository.settings.first() }
            assertEquals("miku", mixed.presetId)
            assertEquals(true, mixed.usesPersonalPalette)
            assertNull(mixed.homePostLayout)

            composeRule.onNodeWithText("恢复这套主题的默认样式").performScrollTo().performClick()
            composeRule.onNodeWithText("应用整套").performClick()
            awaitSettings(repository) { !it.usesPersonalPalette }
            val restored = runBlocking { repository.settings.first() }
            assertEquals(ThemePackId.NIGHT_HARBOR, restored.themePack)
            assertNull(restored.settingsGroupStyle)
            assertEquals("miku", restored.presetId)

            composeRule.onNodeWithText("使用自选配色").performScrollTo().performClick()
            awaitSettings(repository, UserSettings::usesPersonalPalette)
            val reenabled = runBlocking { repository.settings.first() }
            assertEquals(restored.copy(personalPalette = true), reenabled)
        } finally {
            io.cancel()
        }
    }

    private fun awaitSettings(repository: SettingsRepository, matches: (UserSettings) -> Boolean) {
        composeRule.waitUntil(5_000) {
            // The Compose test clock cannot advance Android's Main dispatcher, on which the
            // ViewModel resumes after the DataStore edit. Drain that looper as well.
            shadowOf(Looper.getMainLooper()).idle()
            runBlocking { matches(repository.settings.first()) }
        }
    }

    private fun setScreen(
        settings: UserSettings = UserSettings(seedColor = SettingsRepository.DEFAULT_SEED_COLOR),
        onPaletteStyleChange: (PaletteStyle) -> Unit = {},
        onHomePostLayoutChange: (HomePostLayout?) -> Unit = {},
    ) {
        composeRule.setContent {
            PlazaTheme {
                ThemeSettingsScreen(
                    settings = settings,
                    onBack = {},
                    onColorSourceChange = {},
                    onPresetSelected = {},
                    onCustomSeedSelected = {},
                    onPaletteStyleChange = onPaletteStyleChange,
                    onHomePostLayoutChange = onHomePostLayoutChange,
                    onSaveTheme = { _, _ -> },
                    onDeleteTheme = {},
                )
            }
        }
    }
}
