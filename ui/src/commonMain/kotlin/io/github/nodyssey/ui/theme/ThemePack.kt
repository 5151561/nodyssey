package io.github.nodyssey.ui.theme

import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import io.github.nodyssey.data.settings.PaletteStyle
import io.github.nodyssey.data.settings.SettingsRepository
import io.github.nodyssey.data.settings.ThemePackId
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.theme_pack_night_harbor
import io.github.nodyssey.ui.resources.theme_pack_night_harbor_caption
import io.github.nodyssey.ui.resources.theme_pack_plaza
import io.github.nodyssey.ui.resources.theme_pack_plaza_caption
import io.github.plaza.designsys.theme.PlazaCharacterPalette
import io.github.plaza.designsys.theme.PlazaShapes
import io.github.plaza.designsys.theme.PlazaTypography
import org.jetbrains.compose.resources.StringResource

@Immutable
internal class ThemePack(
    val name: StringResource,
    val caption: StringResource,
    val palette: ResolvedPalette,
    val typography: Typography,
    val shapes: Shapes,
    val feedFrame: PostFrame,
    val dividedSettings: Boolean,
)

private val Plaza = ThemePack(
    name = Res.string.theme_pack_plaza,
    caption = Res.string.theme_pack_plaza_caption,
    palette = ResolvedPalette(SettingsRepository.DEFAULT_SEED_COLOR, PaletteStyle.SOFT),
    typography = PlazaTypography,
    shapes = PlazaShapes,
    feedFrame = CardPostFrame,
    dividedSettings = false,
)

private val NightHarbor = ThemePack(
    name = Res.string.theme_pack_night_harbor,
    caption = Res.string.theme_pack_night_harbor_caption,
    palette = ResolvedPalette(0xFF414F9E.toInt(), PaletteStyle.NEUTRAL),
    typography = NightHarborTypography,
    shapes = NightHarborShapes,
    feedFrame = CompactPostFrame,
    dividedSettings = true,
)

internal val ThemePackId.pack: ThemePack
    get() = when (this) {
        ThemePackId.PLAZA -> Plaza
        ThemePackId.NIGHT_HARBOR -> NightHarbor
    }

internal val LocalThemePack = compositionLocalOf { Plaza }

@Immutable
internal data class ResolvedPalette(
    val seed: Int,
    val style: PaletteStyle,
    val character: PlazaCharacterPalette? = null,
    val useSystemPalette: Boolean = false,
)
