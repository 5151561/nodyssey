package io.github.nodyssey.ui.settings.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import io.github.nodyssey.data.settings.ThemeAppearance
import io.github.plaza.designsys.theme.PlazaShapes
import io.github.plaza.designsys.theme.PlazaTypography

internal val ThemeAppearance.typography: Typography
    get() = when (this) {
        ThemeAppearance.SOFT -> PlazaTypography
        ThemeAppearance.EDITORIAL -> EditorialTypography
    }

internal val ThemeAppearance.shapes: Shapes
    get() = when (this) {
        ThemeAppearance.SOFT -> PlazaShapes
        ThemeAppearance.EDITORIAL -> EditorialShapes
    }

// Keep font families, line heights and sp sizes. This accent is hierarchy, not a second reading
// scale or a forced Latin/display font that changes the metrics of Chinese content.
private val EditorialTypography =
    PlazaTypography.copy(
        headlineMedium = PlazaTypography.headlineMedium.copy(fontWeight = FontWeight.Bold),
        headlineSmall = PlazaTypography.headlineSmall.copy(fontWeight = FontWeight.Bold),
        titleMedium = PlazaTypography.titleMedium.copy(fontWeight = FontWeight.Bold),
        titleSmall = PlazaTypography.titleSmall.copy(fontWeight = FontWeight.Bold),
    )

private val EditorialShapes =
    PlazaShapes.copy(
        extraSmall = RoundedCornerShape(2.dp),
        small = RoundedCornerShape(4.dp),
        medium = RoundedCornerShape(6.dp),
        large = RoundedCornerShape(8.dp),
        extraLarge = RoundedCornerShape(16.dp),
    )
