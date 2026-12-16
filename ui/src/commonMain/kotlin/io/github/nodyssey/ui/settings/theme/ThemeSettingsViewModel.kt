package io.github.nodyssey.ui.settings.theme

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import io.github.nodyssey.data.settings.ColorSource
import io.github.nodyssey.data.settings.HomePostLayout
import io.github.nodyssey.data.settings.PaletteStyle
import io.github.nodyssey.data.settings.SettingsGroupStyle
import io.github.nodyssey.data.settings.SettingsRepository
import io.github.nodyssey.data.settings.ThemeAppearance
import io.github.nodyssey.data.settings.ThemePackId
import io.github.nodyssey.data.settings.UserSettings
import io.github.nodyssey.di.AppContainer
import io.github.plaza.designsys.theme.PlazaPaletteStyle
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/**
 * 主题 and its 动态取色 child, off one view model.
 *
 * Both screens work from the same persisted settings; splitting
 * them would have meant two collectors on the same store and two chances for the seed the reader is
 * looking at to disagree with the one the app is drawing.
 */
class ThemeSettingsViewModel(
    private val settings: SettingsRepository,
) : ViewModel() {
    val uiState: StateFlow<ThemeSettingsUiState> =
        settings.settings
            .map(::ThemeSettingsUiState)
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = ThemeSettingsUiState(),
            )

    fun setColorSource(value: ColorSource) {
        viewModelScope.launch { settings.setColorSource(value) }
    }

    fun selectPreset(id: String) {
        viewModelScope.launch { settings.selectPresetColor(id) }
    }

    fun selectCustomSeed(argb: Int) {
        viewModelScope.launch { settings.selectCustomSeed(argb) }
    }

    fun selectWallpaperSeed(argb: Int) {
        viewModelScope.launch { settings.selectWallpaperSeed(argb) }
    }

    fun setWallpaperSystemPalette(value: Boolean) {
        viewModelScope.launch { settings.setWallpaperSystemPalette(value) }
    }

    fun setWallpaperAutoUpdate(value: Boolean) {
        viewModelScope.launch { settings.setWallpaperAutoUpdate(value) }
    }

    fun applyThemePack(pack: ThemePackId, keepPersonalPalette: Boolean) {
        viewModelScope.launch { settings.applyThemePack(pack, keepPersonalPalette) }
    }

    fun setPersonalPalette(enabled: Boolean) {
        viewModelScope.launch { settings.setPersonalPalette(enabled) }
    }

    fun setThemeAppearance(value: ThemeAppearance?) {
        viewModelScope.launch { settings.setThemeAppearance(value) }
    }

    fun setSettingsGroupStyle(value: SettingsGroupStyle?) {
        viewModelScope.launch { settings.setSettingsGroupStyle(value) }
    }

    fun setHomePostLayout(value: HomePostLayout?) {
        viewModelScope.launch { settings.setHomePostLayout(value) }
    }

    fun setPaletteStyle(value: PaletteStyle) {
        viewModelScope.launch { settings.setPaletteStyle(value) }
    }

    /** 保存为我的主题, and the rename that reuses it — see `SettingsRepository.saveTheme`. */
    fun saveTheme(name: String, argb: Int) {
        viewModelScope.launch { settings.saveTheme(name, argb) }
    }

    fun deleteTheme(argb: Int) {
        viewModelScope.launch { settings.deleteSavedTheme(argb) }
    }

    companion object {
        fun factory(container: AppContainer): ViewModelProvider.Factory =
            viewModelFactory {
                initializer { ThemeSettingsViewModel(settings = container.settingsRepository) }
            }
    }
}

data class ThemeSettingsUiState(val settings: UserSettings = UserSettings())

/** `:designsys` cannot see this module's enum, so the two meet here. */
internal fun PaletteStyle.toPlaza(): PlazaPaletteStyle =
    when (this) {
        PaletteStyle.SOFT -> PlazaPaletteStyle.SOFT
        PaletteStyle.VIBRANT -> PlazaPaletteStyle.VIBRANT
        PaletteStyle.EXPRESSIVE -> PlazaPaletteStyle.EXPRESSIVE
        PaletteStyle.NEUTRAL -> PlazaPaletteStyle.NEUTRAL
        PaletteStyle.MONOCHROME -> PlazaPaletteStyle.MONOCHROME
    }
