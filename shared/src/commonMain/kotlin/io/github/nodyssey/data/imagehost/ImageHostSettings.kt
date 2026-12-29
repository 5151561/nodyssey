package io.github.nodyssey.data.imagehost

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataMigration
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.MutablePreferences
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.nodyssey.data.security.SecretCipher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import okio.IOException

/**
 * Carries a pre-existing NodeImage key into the multi-host store, once.
 *
 * Before this feature there was one host and one key, under `api-key` in its own file. An upgrade
 * that ignored it would silently disconnect everybody who had already set the app up, and the first
 * they would hear of it is a failed attachment halfway through writing a post.
 */
class LegacyNodeImageKeyMigration(
    /** Reads the old store. A parameter so this can be exercised without a DataStore at all. */
    private val readLegacyKey: suspend () -> String?,
    /** Removes the old store when its contents are corrupt and unrecoverable. */
    private val clearCorruptLegacy: suspend () -> Unit = {},
) : DataMigration<Preferences> {
    private var corruptLegacyDetected = false

    // The selected-provider key is the marker: it is written by the migration and by every save, so
    // its absence means this store has never been used, and its presence means the copy already ran.
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData[ImageHostKeys.SELECTED] == null

    override suspend fun migrate(currentData: Preferences): Preferences {
        corruptLegacyDetected = false
        // Only a genuinely corrupt legacy store is treated as absent: transient I/O failures and
        // coroutine cancellation must propagate so `SELECTED` is not written prematurely and
        // DataStore retries migration on the next read.
        val legacyKey = try {
            readLegacyKey()
        } catch (_: CorruptionException) {
            corruptLegacyDetected = true
            null
        }?.trim()?.ifBlank { null }

        return currentData.toMutablePreferences().apply {
            set(ImageHostKeys.SELECTED, ImageHostProvider.DEFAULT.id)
            if (legacyKey != null) set(ImageHostKeys.token(ImageHostProvider.NODE_IMAGE), legacyKey)
        }
    }

    // Valid plaintext keys are removed by [LegacyNodeImageCleanupMigration] only after encryption
    // succeeds and lands on disk; corrupt legacy files have no recoverable key and can be dropped
    // once `SELECTED` is persisted.
    override suspend fun cleanUp() {
        if (corruptLegacyDetected) {
            corruptLegacyDetected = false
            clearCorruptLegacy()
        }
    }
}

/**
 * Where the NodeImage key lived when nodeimage.com was the only host the app could talk to.
 *
 * Named here rather than at the store that still holds it, because [LegacyNodeImageKeyMigration] is
 * the only reader left and this is the file that says why the read happens at all.
 */
val LEGACY_NODE_IMAGE_KEY = stringPreferencesKey("api-key")

internal object ImageHostKeys {
    val SELECTED = stringPreferencesKey("selected")

    fun token(provider: ImageHostProvider) = stringPreferencesKey("${provider.id}.token")

    fun siteUrl(provider: ImageHostProvider) = stringPreferencesKey("${provider.id}.site-url")

    val CUSTOM_FILE_FIELD = stringPreferencesKey("custom.file-field")
    val CUSTOM_HEADER_NAME = stringPreferencesKey("custom.header-name")
    val CUSTOM_HEADER_VALUE = stringPreferencesKey("custom.header-value")
    val CUSTOM_FORM_FIELDS = stringPreferencesKey("custom.form-fields")
    val CUSTOM_URL_PATH = stringPreferencesKey("custom.url-path")
    val CUSTOM_URL_PREFIX = stringPreferencesKey("custom.url-prefix")
}

/**
 * The values in this store that are credentials rather than configuration.
 *
 * An address, a field name and a JSON path are all worth reading in plain sight when something is
 * misconfigured; a token is worth reading to nobody. The form fields are in here because the app
 * already treats them as a credential: a custom host's secret goes either in the header value or in a
 * `token=…` line among these, which is why 断开 clears both.
 */
internal object ImageHostSecretKeys {
    val all: List<Preferences.Key<String>> =
        ImageHostProvider.entries.map(ImageHostKeys::token) +
            listOf(ImageHostKeys.CUSTOM_HEADER_VALUE, ImageHostKeys.CUSTOM_FORM_FIELDS)
}

/**
 * Encrypts the credentials an existing install already has, once.
 *
 * Reading plaintext back is handled anyway — [DataStoreImageHostSettings] accepts an unmarked value
 * as the credential it is — so this migration is not what keeps those installs working. What it does
 * is get the plaintext off the disk on the first launch after the update, rather than whenever the
 * user next happens to open 图床设置 and press 保存. For most people that day never comes, and the
 * backup would keep copying the token off the device until it did.
 */
class ImageHostSecretEncryptionMigration(private val cipher: SecretCipher) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        ImageHostSecretKeys.all.any { currentData[it].orEmpty().isPlaintextSecret() }

    override suspend fun migrate(currentData: Preferences): Preferences =
        currentData.toMutablePreferences().apply {
            for (key in ImageHostSecretKeys.all) {
                val stored = currentData[key].orEmpty()
                if (!stored.isPlaintextSecret()) continue
                // A keystore that refuses leaves the value alone: still readable, still plaintext, and
                // tried again on the next launch. Dropping it would disconnect a working host.
                set(key, cipher.encrypt(stored) ?: continue)
            }
        }

    override suspend fun cleanUp() = Unit
}

/**
 * Removes the legacy single-host `nodeimage` store once the multi-host store no longer needs it.
 *
 * Runs after [LegacyNodeImageKeyMigration] and [ImageHostSecretEncryptionMigration]. Deletion runs
 * in [cleanUp] — after DataStore has persisted the migrated preferences — and only when `SELECTED`
 * is present and `nodeimage.token` is not left in plaintext. If keystore encryption failed, this
 * migration does not run so the legacy credential is preserved until a later launch encrypts it.
 *
 * Because it inspects the current store state rather than whether [LegacyNodeImageKeyMigration] ran
 * in this process, it also performs one-time compensating cleanup for installs that migrated on an
 * earlier version which left `nodeimage.preferences_pb` behind.
 */
class LegacyNodeImageCleanupMigration(
    private val hasLegacyStore: suspend () -> Boolean,
    private val clearLegacyStore: suspend () -> Unit,
) : DataMigration<Preferences> {
    override suspend fun shouldMigrate(currentData: Preferences): Boolean =
        currentData.isSafeToClearLegacyNodeImage() && hasLegacyStore()

    override suspend fun migrate(currentData: Preferences): Preferences = currentData

    override suspend fun cleanUp() {
        clearLegacyStore()
    }
}

/**
 * Wraps this store so writes that leave it migrated and without a plaintext NodeImage credential
 * (such as disconnecting NodeImage or saving an encrypted replacement after an earlier keystore
 * failure) clear the legacy `nodeimage` store immediately instead of waiting for the next launch.
 */
fun DataStore<Preferences>.withLegacyNodeImageCleanup(
    hasLegacyStore: suspend () -> Boolean,
    clearLegacyStore: suspend () -> Unit,
): DataStore<Preferences> = object : DataStore<Preferences> by this {
    override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
        val updated = this@withLegacyNodeImageCleanup.updateData(transform)
        if (updated.isSafeToClearLegacyNodeImage() && hasLegacyStore()) {
            clearLegacyStore()
        }
        return updated
    }
}

private fun Preferences.isSafeToClearLegacyNodeImage(): Boolean =
    this[ImageHostKeys.SELECTED] != null &&
        !this[ImageHostKeys.token(ImageHostProvider.NODE_IMAGE)].orEmpty().isPlaintextSecret()

private fun String.isPlaintextSecret() = isNotEmpty() && !SecretCipher.isEncrypted(this)

/** The stored side of 图床设置. Split from [ImageHostRepository] so the HTTP half can be faked alone. */
interface ImageHostSettings {
    val selected: Flow<ImageHostProvider>

    /** The stored configuration for one host, whether or not it is the selected one. */
    fun config(provider: ImageHostProvider): Flow<ImageHostConfig>

    suspend fun select(provider: ImageHostProvider)

    suspend fun save(config: ImageHostConfig)

    /**
     * Forgets one host's credentials. The selection is left alone — a disconnected host stays chosen.
     *
     * For [ImageHostProvider.CUSTOM] this takes the whole record, address and field names included:
     * that host is the one whose credential may legitimately be empty, so clearing only the secret
     * would leave a configuration that still uploads. See the implementation for the long version.
     */
    suspend fun disconnect(provider: ImageHostProvider)
}

/**
 * Which host is selected, and the credentials for each.
 *
 * All six live in one store, keyed by [ImageHostProvider.id], so switching hosts does not mean
 * re-pasting a token: the one that was there before is still there when the user switches back.
 * That is the whole reason the configs are kept per provider rather than as a single current record.
 *
 * Nothing here leaves the device — except that a DataStore file is part of the cloud backup, which
 * `data_extraction_rules.xml` only holds the Room database and the WebView cookies out of. So on
 * Android the credentials go in encrypted — see [ImageHostSecretKeys] for which values those are and
 * [io.github.nodyssey.data.security.SecretCipher] for what encrypted means here — while iOS keeps the
 * whole file out of backup and the credentials in it as typed. These are the user's
 * own credentials on services this app does not run, and the only place they are ever sent is the
 * host they belong to.
 */
class DataStoreImageHostSettings(
    private val dataStore: DataStore<Preferences>,
    /** The same cipher [ImageHostSecretEncryptionMigration] runs with, unless a test says otherwise. */
    private val cipher: SecretCipher,
) : ImageHostSettings {
    private val preferences: Flow<Preferences> = dataStore.data
        .catch { throwable -> if (throwable is IOException) emit(emptyPreferences()) else throw throwable }

    override val selected: Flow<ImageHostProvider> =
        preferences.map { ImageHostProvider.fromId(it[ImageHostKeys.SELECTED]) }

    override fun config(provider: ImageHostProvider): Flow<ImageHostConfig> =
        preferences.map { it.readConfig(provider) }

    override suspend fun select(provider: ImageHostProvider) {
        dataStore.edit { it[ImageHostKeys.SELECTED] = provider.id }
    }

    override suspend fun save(config: ImageHostConfig) {
        dataStore.edit { preferences ->
            preferences.putSecret(ImageHostKeys.token(config.provider), config.token)
            preferences[ImageHostKeys.siteUrl(config.provider)] = config.siteUrl.normalizedSiteUrl()
            if (config.provider != ImageHostProvider.CUSTOM) return@edit
            preferences[ImageHostKeys.CUSTOM_FILE_FIELD] = config.custom.fileField.trim()
            preferences[ImageHostKeys.CUSTOM_HEADER_NAME] = config.custom.headerName.trim()
            preferences.putSecret(ImageHostKeys.CUSTOM_HEADER_VALUE, config.custom.headerValue)
            preferences.putSecret(ImageHostKeys.CUSTOM_FORM_FIELDS, config.custom.formFields)
            preferences[ImageHostKeys.CUSTOM_URL_PATH] = config.custom.urlPath.trim()
            preferences[ImageHostKeys.CUSTOM_URL_PREFIX] = config.custom.urlPrefix.trim()
        }
    }

    override suspend fun disconnect(provider: ImageHostProvider) {
        dataStore.edit { preferences ->
            preferences.remove(ImageHostKeys.token(provider))
            if (provider != ImageHostProvider.CUSTOM) return@edit
            // A custom host keeps its credential in one of two places, and which one is the user's
            // choice: a header value, or a `token=…` line among the form fields. Both go — and so
            // does the rest of the record, which is the one place this provider cannot be treated
            // like the other five.
            //
            // For them the token *is* the connection: take it away and [ImageHostConfig.problem]
            // answers MISSING_TOKEN, the host reads as 未连接, and the address left behind is a
            // convenience for the next token. A custom host may legitimately need no credential at
            // all, so the same clear leaves a configuration that is still complete — still
            // `isConfigured`, still shown as 已连接 on the next visit, still the address every
            // attachment goes to. That is the opposite of what 断开 says it does, and it left no way
            // to remove a custom host at all: an empty address cannot be saved over it either,
            // because saving validates first.
            preferences.remove(ImageHostKeys.siteUrl(provider))
            preferences.remove(ImageHostKeys.CUSTOM_FILE_FIELD)
            preferences.remove(ImageHostKeys.CUSTOM_HEADER_NAME)
            preferences.remove(ImageHostKeys.CUSTOM_HEADER_VALUE)
            preferences.remove(ImageHostKeys.CUSTOM_FORM_FIELDS)
            preferences.remove(ImageHostKeys.CUSTOM_URL_PATH)
            preferences.remove(ImageHostKeys.CUSTOM_URL_PREFIX)
        }
    }

    private fun Preferences.readConfig(provider: ImageHostProvider) = ImageHostConfig(
        provider = provider,
        siteUrl = this[ImageHostKeys.siteUrl(provider)].orEmpty(),
        token = secret(ImageHostKeys.token(provider)),
        custom = CustomHostFields(
            // Each falls back to the field's own default rather than to empty: an unset 取值路径
            // should read `url`, which is what most uploaders answer with, not a blank that fails
            // validation before the user has typed anything.
            fileField = this[ImageHostKeys.CUSTOM_FILE_FIELD] ?: CustomHostFields().fileField,
            headerName = this[ImageHostKeys.CUSTOM_HEADER_NAME].orEmpty(),
            headerValue = secret(ImageHostKeys.CUSTOM_HEADER_VALUE),
            formFields = secret(ImageHostKeys.CUSTOM_FORM_FIELDS),
            urlPath = this[ImageHostKeys.CUSTOM_URL_PATH] ?: CustomHostFields().urlPath,
            urlPrefix = this[ImageHostKeys.CUSTOM_URL_PREFIX].orEmpty(),
        ),
    )

    /**
     * A credential on its way out.
     *
     * A device that cannot encrypt stores nothing rather than the credential in the clear: the user
     * sees an empty field and has to paste the token again, which is recoverable. A leaked token is
     * not — it uploads under their account until they think to rotate it.
     */
    private fun MutablePreferences.putSecret(key: Preferences.Key<String>, value: String) {
        this[key] = cipher.encrypt(value.trim()).orEmpty()
    }

    /**
     * A credential on its way in, in whichever form it was left in.
     *
     * Unmarked means plaintext from before this store encrypted anything, or from a device
     * [ImageHostSecretEncryptionMigration] could not encrypt on — a working credential either way, so
     * it is handed back as it is and rewritten by the next save. Marked but unreadable means a
     * restored backup or a reset keystore, and there the credential is genuinely gone.
     */
    private fun Preferences.secret(key: Preferences.Key<String>): String {
        val stored = this[key].orEmpty()
        return if (SecretCipher.isEncrypted(stored)) cipher.decrypt(stored) else stored
    }
}
