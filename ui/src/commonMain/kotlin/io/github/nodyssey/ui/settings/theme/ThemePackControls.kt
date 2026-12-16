package io.github.nodyssey.ui.settings.theme

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import io.github.nodyssey.data.settings.HomePostLayout
import io.github.nodyssey.data.settings.SettingsGroupStyle
import io.github.nodyssey.data.settings.ThemeAppearance
import io.github.nodyssey.data.settings.ThemePackId
import io.github.nodyssey.data.settings.UserSettings
import io.github.nodyssey.ui.resources.Res
import io.github.nodyssey.ui.resources.action_cancel
import io.github.nodyssey.ui.resources.settings_home_post_card
import io.github.nodyssey.ui.resources.settings_home_post_compact
import io.github.nodyssey.ui.resources.settings_home_post_layout
import io.github.nodyssey.ui.resources.theme_appearance
import io.github.nodyssey.ui.resources.theme_appearance_editorial
import io.github.nodyssey.ui.resources.theme_appearance_soft
import io.github.nodyssey.ui.resources.theme_follow_pack
import io.github.nodyssey.ui.resources.theme_follow_pack_value
import io.github.nodyssey.ui.resources.theme_pack_apply_all
import io.github.nodyssey.ui.resources.theme_pack_apply_hint
import io.github.nodyssey.ui.resources.theme_pack_apply_title
import io.github.nodyssey.ui.resources.theme_pack_keep_palette
import io.github.nodyssey.ui.resources.theme_pack_restore
import io.github.nodyssey.ui.resources.theme_pack_title
import io.github.nodyssey.ui.resources.theme_settings_group
import io.github.nodyssey.ui.resources.theme_settings_group_cards
import io.github.nodyssey.ui.resources.theme_settings_group_divided
import io.github.nodyssey.ui.settings.SettingsGroup
import io.github.nodyssey.ui.settings.SettingsMenuRow
import io.github.plaza.designsys.component.PlazaIcons
import io.github.plaza.designsys.theme.Spacing
import org.jetbrains.compose.resources.stringResource

@Composable
internal fun ThemePackPicker(
    settings: UserSettings,
    onApplyPack: (ThemePackId, Boolean) -> Unit,
) {
    var pendingId by rememberSaveable { mutableStateOf<String?>(null) }
    val pack = ThemePacks[settings.themePack]
    SettingsGroup {
        SettingsMenuRow(
            icon = PlazaIcons.Palette,
            title = stringResource(Res.string.theme_pack_title),
            subtitle = stringResource(pack.name),
            choices = ThemePacks.all.map { it.id to stringResource(it.name) },
            selected = pack.id,
            onSelect = { if (it != pack.id) pendingId = it.id },
            first = true,
        )
        Text(
            stringResource(pack.caption),
            modifier = Modifier.padding(horizontal = Spacing.lg, vertical = Spacing.xs),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        TextButton(
            onClick = { pendingId = pack.id.id },
            enabled = settings.usesPersonalPalette ||
                settings.themeAppearance != null || settings.homePostLayout != null || settings.settingsGroupStyle != null,
            modifier = Modifier.padding(horizontal = Spacing.sm),
        ) {
            Text(stringResource(Res.string.theme_pack_restore))
        }
    }

    val pending = pendingId?.let { ThemePacks[ThemePackId.fromId(it)] } ?: return
    fun apply(keepPalette: Boolean) {
        pendingId = null
        onApplyPack(pending.id, keepPalette)
    }
    AlertDialog(
        onDismissRequest = { pendingId = null },
        title = { Text(stringResource(Res.string.theme_pack_apply_title, stringResource(pending.name))) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(Spacing.sm)) {
                Text(stringResource(pending.caption), style = MaterialTheme.typography.titleSmall)
                Text(stringResource(Res.string.theme_pack_apply_hint))
            }
        },
        confirmButton = {
            Column {
                FilledTonalButton(onClick = { apply(false) }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.theme_pack_apply_all))
                }
                if (settings.usesPersonalPalette) {
                    TextButton(onClick = { apply(true) }, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(Res.string.theme_pack_keep_palette))
                    }
                }
                TextButton(onClick = { pendingId = null }, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(Res.string.action_cancel))
                }
            }
        },
    )
}

@Composable
internal fun ThemeStylePickers(
    settings: UserSettings,
    onAppearanceChange: (ThemeAppearance?) -> Unit,
    onHomePostLayoutChange: (HomePostLayout?) -> Unit,
    onSettingsGroupStyleChange: (SettingsGroupStyle?) -> Unit,
) {
    val pack = ThemePacks[settings.themePack]
    SettingsGroup {
        ThemeOverrideRow(
            title = stringResource(Res.string.theme_appearance),
            choices = listOf(
                ThemeAppearance.SOFT to stringResource(Res.string.theme_appearance_soft),
                ThemeAppearance.EDITORIAL to stringResource(Res.string.theme_appearance_editorial),
            ),
            selected = settings.themeAppearance,
            packDefault = pack.appearance,
            onSelect = onAppearanceChange,
            first = true,
        )
        ThemeOverrideRow(
            title = stringResource(Res.string.settings_home_post_layout),
            choices = listOf(
                HomePostLayout.CARD to stringResource(Res.string.settings_home_post_card),
                HomePostLayout.COMPACT to stringResource(Res.string.settings_home_post_compact),
            ),
            selected = settings.homePostLayout,
            packDefault = pack.posts,
            onSelect = onHomePostLayoutChange,
        )
        ThemeOverrideRow(
            title = stringResource(Res.string.theme_settings_group),
            choices = listOf(
                SettingsGroupStyle.CARDS to stringResource(Res.string.theme_settings_group_cards),
                SettingsGroupStyle.DIVIDED to stringResource(Res.string.theme_settings_group_divided),
            ),
            selected = settings.settingsGroupStyle,
            packDefault = pack.settingsGroups,
            onSelect = onSettingsGroupStyleChange,
            last = true,
        )
    }
}

@Composable
private fun <T : Any> ThemeOverrideRow(
    title: String,
    choices: List<Pair<T, String>>,
    selected: T?,
    packDefault: T,
    onSelect: (T?) -> Unit,
    first: Boolean = false,
    last: Boolean = false,
) {
    val label = choices.first { it.first == (selected ?: packDefault) }.second
    SettingsMenuRow(
        icon = PlazaIcons.Contrast,
        title = title,
        subtitle = if (selected == null) stringResource(Res.string.theme_follow_pack_value, label) else label,
        choices = listOf(null to stringResource(Res.string.theme_follow_pack)) + choices,
        selected = selected,
        onSelect = onSelect,
        first = first,
        last = last,
    )
}
