package io.github.nodyssey.ui.settings.theme

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import io.github.nodyssey.data.settings.ThemePackId
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.theme_pack_title
import io.github.nodyssey.ui.settings.SettingsGroup
import io.github.nodyssey.ui.settings.SettingsMenuRow
import io.github.nodyssey.ui.theme.pack
import io.github.plaza.designsys.component.PlazaIcons
import io.github.plaza.designsys.theme.Spacing
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ThemePackPicker(
    selected: ThemePackId,
    onSelect: (ThemePackId) -> Unit,
) {
    val pack = selected.pack
    SettingsGroup {
        SettingsMenuRow(
            icon = PlazaIcons.Palette,
            title = stringResource(Res.string.theme_pack_title),
            subtitle = stringResource(pack.name),
            choices = ThemePackId.entries.map { it to stringResource(it.pack.name) },
            selected = selected,
            onSelect = onSelect,
            first = true,
        )
        Text(
            stringResource(pack.caption),
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}
