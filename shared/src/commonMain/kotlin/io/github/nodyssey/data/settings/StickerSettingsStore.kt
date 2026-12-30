package io.github.nodyssey.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.core.stringSetPreferencesKey
import io.github.nodyssey.data.sticker.StickerCdn
import io.github.nodyssey.data.sticker.StickerCdnSettings
import io.github.nodyssey.data.sticker.StickerGroupLayout
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import okio.IOException

/**
 * 表情管理's settings: where pictures load from, and the order and visibility of the panel's groups.
 * Keys in the settings store, made by [SettingsRepository] for the reason [ReportCompareStore] is:
 * two `DataStore`s over one file is an error.
 */
class StickerSettingsStore internal constructor(
    private val dataStore: DataStore<Preferences>,
    private val writes: SettingsWrites = SettingsWrites(),
) {
    private val preferences: Flow<Preferences> =
        dataStore.data.catch { throwable -> if (throwable is IOException) emit(emptyPreferences()) else throw throwable }

    val settings: Flow<StickerCdnSettings> =
        preferences
            .map { StickerCdnSettings(cdn = StickerCdn.fromId(it[KEY_CDN]), customBase = it[KEY_CUSTOM].orEmpty()) }
            .distinctUntilChanged()

    val groupLayout: Flow<StickerGroupLayout> =
        preferences
            .map { prefs ->
                StickerGroupLayout(
                    order = prefs.groupOrder(),
                    hidden = prefs[KEY_GROUPS_HIDDEN].orEmpty(),
                )
            }.distinctUntilChanged()

    suspend fun setCdn(cdn: StickerCdn) {
        writes.save { dataStore.edit { it[KEY_CDN] = cdn.id } }
    }

    suspend fun selectCustomCdn(base: String): Boolean = writes.save {
        dataStore.edit {
            it[KEY_CUSTOM] = base.trim()
            it[KEY_CDN] = StickerCdn.CUSTOM.id
        }
    }

    suspend fun setGroupOrder(keys: List<String>): Boolean = writes.save {
        dataStore.edit { it[KEY_GROUP_ORDER] = keys.joinToString("\n") }
    }

    suspend fun setGroupHidden(
        key: String,
        hidden: Boolean,
    ): Boolean = writes.save {
        dataStore.edit { prefs ->
            val current = prefs[KEY_GROUPS_HIDDEN].orEmpty()
            prefs[KEY_GROUPS_HIDDEN] = if (hidden) current + key else current - key
        }
    }

    /** The import dialog reports partial success itself, so don't also queue a generic snackbar. */
    internal suspend fun restoreGroupLayout(order: List<String>, hidden: List<String>): Boolean {
        if (order.isEmpty() && hidden.isEmpty()) return true
        return trySettingsWrite {
            dataStore.edit { prefs ->
                if (order.isNotEmpty() && prefs.groupOrder().isEmpty()) {
                    prefs[KEY_GROUP_ORDER] = order.joinToString("\n")
                }
                if (hidden.isNotEmpty()) {
                    prefs[KEY_GROUPS_HIDDEN] = prefs[KEY_GROUPS_HIDDEN].orEmpty() + hidden
                }
            }
        }
    }

    private fun Preferences.groupOrder(): List<String> = this[KEY_GROUP_ORDER]?.split('\n')?.filter { it.isNotEmpty() }.orEmpty()

    private companion object {
        val KEY_CDN = stringPreferencesKey("sticker_cdn")
        val KEY_CUSTOM = stringPreferencesKey("sticker_cdn_custom")
        val KEY_GROUP_ORDER = stringPreferencesKey("sticker_group_order")
        val KEY_GROUPS_HIDDEN = stringSetPreferencesKey("sticker_groups_hidden")
    }
}
