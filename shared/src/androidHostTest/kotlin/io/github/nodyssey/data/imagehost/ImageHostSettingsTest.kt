package io.github.nodyssey.data.imagehost

import androidx.datastore.core.CorruptionException
import androidx.datastore.core.DataMigration
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.emptyPreferences
import androidx.datastore.preferences.core.mutablePreferencesOf
import androidx.datastore.preferences.core.stringPreferencesKey
import io.github.nodyssey.data.PreferenceStoreScope
import io.github.nodyssey.data.security.PlainCipher
import io.github.nodyssey.data.security.ReversingCipher
import io.github.nodyssey.data.security.SecretCipher
import io.github.nodyssey.data.security.UnencryptableCipher
import io.github.nodyssey.data.security.UnreadableCipher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okio.IOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import java.io.File
import java.nio.file.Files

private const val NODE_IMAGE_KEY = "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef"

/**
 * The stored half of 图床设置.
 *
 * Each test gets its own store file, so a test that reads before writing reads an empty store rather
 * than whatever the test before it left behind.
 */
class ImageHostSettingsTest {
    @get:Rule
    val store = PreferenceStoreScope("imagehost")

    /**
     * The real cipher is the platform keystore, which a JVM test does not have — it would fail every
     * call and store nothing, and every assertion below would be about that rather than about this
     * class. See `TestCiphers.kt` for what each stand-in pins down.
     */
    private val settings = DataStoreImageHostSettings(store.dataStore, ReversingCipher)

    @Test
    fun `each host's credentials are kept apart`() = runTest {
        settings.save(ImageHostConfig(ImageHostProvider.NODE_IMAGE, token = NODE_IMAGE_KEY))
        settings.save(
            ImageHostConfig(
                provider = ImageHostProvider.LSKY_PRO,
                siteUrl = "https://img.example.com",
                token = "1|lskytoken",
            ),
        )

        assertEquals(NODE_IMAGE_KEY, settings.config(ImageHostProvider.NODE_IMAGE).first().token)
        assertEquals("1|lskytoken", settings.config(ImageHostProvider.LSKY_PRO).first().token)
        // Storing one host must not give another an address it never had.
        assertEquals("", settings.config(ImageHostProvider.NODE_IMAGE).first().siteUrl)
    }

    /** A pasted address arrives with a trailing slash half the time; every path appended starts with one. */
    @Test
    fun `a trailing slash is stripped from the site url on the way in`() = runTest {
        settings.save(
            ImageHostConfig(ImageHostProvider.EASY_IMAGE, siteUrl = "https://img.example.com/", token = "t"),
        )

        assertEquals("https://img.example.com", settings.config(ImageHostProvider.EASY_IMAGE).first().siteUrl)
    }

    /**
     * 断开 on a custom host takes the whole record, and it has to.
     *
     * The other five are disconnected by forgetting their token: [ImageHostConfig.problem] then
     * answers MISSING_TOKEN and the host reads as 未连接, so the address left behind is a
     * convenience and nothing more. A custom host may legitimately need no credential at all — the
     * LAN uploader case the validator allows for — so clearing only its secret leaves a
     * configuration that is still complete, still 已连接 on the next visit, and still the address
     * every attachment goes to. That is the opposite of what the dialog promises, and it left no way
     * to remove a custom host at all: an empty address cannot be saved over it either, because
     * saving validates first.
     */
    @Test
    fun `disconnecting a custom host clears the whole record, not just the credential`() = runTest {
        settings.save(
            ImageHostConfig(
                provider = ImageHostProvider.CUSTOM,
                siteUrl = "https://img.example.com/api/upload",
                custom = CustomHostFields(
                    fileField = "smfile",
                    headerName = "X-Token",
                    headerValue = "secret",
                    formFields = "token=alsosecret",
                    urlPath = "data.url",
                    urlPrefix = "https://img.example.com",
                ),
            ),
        )

        settings.disconnect(ImageHostProvider.CUSTOM)

        val config = settings.config(ImageHostProvider.CUSTOM).first()
        assertEquals("", config.siteUrl)
        assertEquals("", config.custom.headerValue)
        assertEquals("", config.custom.formFields)
        assertEquals("", config.custom.headerName)
        assertEquals("", config.custom.urlPrefix)
        // Back to the field's own default rather than to blank — an unset 取值路径 still reads `url`.
        assertEquals(CustomHostFields().urlPath, config.custom.urlPath)
        assertEquals(CustomHostFields().fileField, config.custom.fileField)
        assertFalse("a disconnected custom host must not still count as configured", config.isConfigured)
    }

    /** The other five keep their address: the token is what connects them, and it is what goes. */
    @Test
    fun `disconnecting a self-hosted host forgets the token and keeps the address`() = runTest {
        settings.save(
            ImageHostConfig(ImageHostProvider.LSKY_PRO, siteUrl = "https://img.example.com", token = "1|lskytoken"),
        )

        settings.disconnect(ImageHostProvider.LSKY_PRO)

        val config = settings.config(ImageHostProvider.LSKY_PRO).first()
        assertEquals("", config.token)
        assertEquals("https://img.example.com", config.siteUrl)
        assertFalse(config.isConfigured)
    }

    /**
     * Before this feature there was one host and one key, in its own file under `api-key`. An upgrade
     * that ignored it would silently disconnect everybody who had already set the app up, and the
     * first they would hear of it is a failed attachment halfway through writing a post.
     */
    @Test
    fun `an existing NodeImage key is carried into the multi-host store`() = runTest {
        val migration = LegacyNodeImageKeyMigration(readLegacyKey = { NODE_IMAGE_KEY })

        assertTrue("a store that has never been written must migrate", migration.shouldMigrate(emptyPreferences()))
        val migrated = migration.migrate(emptyPreferences())

        assertEquals(ImageHostProvider.NODE_IMAGE.id, migrated[stringPreferencesKey("selected")])
        assertEquals(NODE_IMAGE_KEY, migrated[stringPreferencesKey("nodeimage.token")])
        assertFalse("it must not run twice", migration.shouldMigrate(migrated))
    }

    /** A fresh install or blank legacy key migrates to a selection with no credential. */
    @Test
    fun `a fresh install or blank legacy key migrates to a selection with no credential`() = runTest {
        val absent = LegacyNodeImageKeyMigration(readLegacyKey = { null }).migrate(emptyPreferences())
        assertEquals(ImageHostProvider.NODE_IMAGE.id, absent[stringPreferencesKey("selected")])
        assertNull(absent[stringPreferencesKey("nodeimage.token")])

        val blank = LegacyNodeImageKeyMigration(readLegacyKey = { "   " }).migrate(emptyPreferences())
        assertEquals(ImageHostProvider.NODE_IMAGE.id, blank[stringPreferencesKey("selected")])
        assertNull(blank[stringPreferencesKey("nodeimage.token")])
    }

    /** A genuinely corrupt old store yields a selection and cleans up the corrupt file. */
    @Test
    fun `a corrupt old store yields a selection and cleans up the corrupt file`() = runTest {
        var cleared = false
        val migration = LegacyNodeImageKeyMigration(
            readLegacyKey = { throw CorruptionException("bad protobuf") },
            clearCorruptLegacy = { cleared = true },
        )

        val migrated = migration.migrate(emptyPreferences())
        assertFalse("corrupt file must not be cleared before DataStore persists SELECTED", cleared)
        migration.cleanUp()

        assertEquals(ImageHostProvider.NODE_IMAGE.id, migrated[stringPreferencesKey("selected")])
        assertNull(migrated[stringPreferencesKey("nodeimage.token")])
        assertTrue("corrupt legacy store must be cleaned up after migration", cleared)
    }

    /**
     * A transient I/O error reading the legacy store must NOT mark migration done, must degrade
     * safely without crashing reads, and must retry on the next read until the key is carried over
     * and encrypted.
     */
    @Test
    fun `a transient IO error retries migration on the next read without losing the legacy key`() = runTest {
        var failRead = true
        var legacyExists = true
        val dataStore = newTempStore(
            migrations = listOf(
                LegacyNodeImageKeyMigration(
                    readLegacyKey = {
                        if (failRead) throw IOException("transient read failure")
                        NODE_IMAGE_KEY
                    },
                ),
                ImageHostSecretEncryptionMigration(ReversingCipher),
                LegacyNodeImageCleanupMigration(
                    hasLegacyStore = { legacyExists },
                    clearLegacyStore = { legacyExists = false },
                ),
            ),
        )
        val migratedSettings = DataStoreImageHostSettings(dataStore, ReversingCipher)

        // First read hits the transient IOException: UI-facing Flow falls back to defaults without
        // crashing, and the legacy store is left untouched.
        assertEquals("", migratedSettings.config(ImageHostProvider.NODE_IMAGE).first().token)
        assertTrue("legacy store must stay intact after a transient IO error", legacyExists)

        // Second read succeeds: DataStore retries migration, encrypts the key, and cleans up.
        failRead = false
        assertEquals(NODE_IMAGE_KEY, migratedSettings.config(ImageHostProvider.NODE_IMAGE).first().token)
        assertFalse("legacy store must be cleaned up after retry succeeds", legacyExists)
    }

    /** Coroutine cancellation during migration must propagate rather than be recorded as migrated. */
    @Test
    fun `cancellation during legacy migration propagates immediately`() = runTest {
        val migration = LegacyNodeImageKeyMigration(
            readLegacyKey = { throw CancellationException("cancelled") },
        )

        try {
            migration.migrate(emptyPreferences())
            fail("expected CancellationException to propagate")
        } catch (_: CancellationException) {
            // Expected.
        }
    }

    /**
     * The legacy plaintext store is deleted only after the migrated credential has been encrypted
     * and persisted to the new store.
     */
    @Test
    fun `legacy plaintext store is cleaned up only after encrypted credential is persisted`() = runTest {
        val file = newTempStoreFile("imagehost-encrypted-cleanup")
        var legacyExists = true
        var tokenEncryptedWhenCleared = false

        val dataStore = newTempStore(
            file = file,
            migrations = listOf(
                LegacyNodeImageKeyMigration(readLegacyKey = { NODE_IMAGE_KEY }),
                ImageHostSecretEncryptionMigration(ReversingCipher),
                LegacyNodeImageCleanupMigration(
                    hasLegacyStore = { legacyExists },
                    clearLegacyStore = {
                        // DataStore persists the migrated file before invoking cleanUp().
                        tokenEncryptedWhenCleared = file.exists() && file.length() > 0L
                        legacyExists = false
                    },
                ),
            ),
        )

        val migratedSettings = DataStoreImageHostSettings(dataStore, ReversingCipher)
        assertEquals(NODE_IMAGE_KEY, migratedSettings.config(ImageHostProvider.NODE_IMAGE).first().token)
        assertFalse("legacy plaintext store must be cleaned up after encryption succeeds", legacyExists)
        assertTrue("new store file must already be persisted when legacy cleanup runs", tokenEncryptedWhenCleared)

        val onDisk = DataStoreImageHostSettings(dataStore, PlainCipher).config(ImageHostProvider.NODE_IMAGE).first()
        assertTrue("stored token must be ciphertext", SecretCipher.isEncrypted(onDisk.token))
    }

    /** If keystore encryption fails, the legacy plaintext store must not be deleted. */
    @Test
    fun `legacy plaintext store is preserved when keystore encryption fails`() = runTest {
        var legacyExists = true
        val dataStore = newTempStore(
            migrations = listOf(
                LegacyNodeImageKeyMigration(readLegacyKey = { NODE_IMAGE_KEY }),
                ImageHostSecretEncryptionMigration(UnencryptableCipher),
                LegacyNodeImageCleanupMigration(
                    hasLegacyStore = { legacyExists },
                    clearLegacyStore = { legacyExists = false },
                ),
            ),
        )

        val migratedSettings = DataStoreImageHostSettings(dataStore, UnencryptableCipher)
        assertEquals(NODE_IMAGE_KEY, migratedSettings.config(ImageHostProvider.NODE_IMAGE).first().token)
        assertTrue("legacy plaintext store must not be deleted when encryption failed", legacyExists)
    }

    /**
     * Installs that migrated on an earlier version already have `SELECTED` and an encrypted token
     * in `imagehost`, with a leftover `nodeimage` file still on disk. Compensating cleanup must
     * remove that leftover once on the next launch.
     */
    @Test
    fun `already migrated store performs one-time compensating cleanup of leftover legacy file`() = runTest {
        val file = newTempStoreFile("imagehost-compensating")
        val initialScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val seedStore = PreferenceDataStoreFactory.create(scope = initialScope) { file }
            seedStore.edit { prefs ->
                prefs[ImageHostKeys.SELECTED] = ImageHostProvider.NODE_IMAGE.id
                prefs[ImageHostKeys.token(ImageHostProvider.NODE_IMAGE)] =
                    requireNotNull(ReversingCipher.encrypt(NODE_IMAGE_KEY))
            }
        } finally {
            initialScope.cancel()
        }

        var legacyExists = true
        var clearCalls = 0
        val reopenedStore = newTempStore(
            file = file,
            migrations = listOf(
                LegacyNodeImageKeyMigration(readLegacyKey = { error("must not re-run key migration") }),
                ImageHostSecretEncryptionMigration(ReversingCipher),
                LegacyNodeImageCleanupMigration(
                    hasLegacyStore = { legacyExists },
                    clearLegacyStore = {
                        clearCalls++
                        legacyExists = false
                    },
                ),
            ),
        )

        val reopenedSettings = DataStoreImageHostSettings(reopenedStore, ReversingCipher)
        assertEquals(NODE_IMAGE_KEY, reopenedSettings.config(ImageHostProvider.NODE_IMAGE).first().token)
        assertFalse("leftover legacy file must be removed by compensating cleanup", legacyExists)
        assertEquals(1, clearCalls)
    }

    /**
     * When encryption failed on launch and left the legacy file intact, disconnecting NodeImage
     * must clear the legacy plaintext file immediately rather than leaving it behind.
     */
    @Test
    fun `disconnecting NodeImage leaves no legacy plaintext store behind`() = runTest {
        var legacyExists = true
        val rawStore = newTempStore(
            migrations = listOf(
                LegacyNodeImageKeyMigration(readLegacyKey = { NODE_IMAGE_KEY }),
                ImageHostSecretEncryptionMigration(UnencryptableCipher),
                LegacyNodeImageCleanupMigration(
                    hasLegacyStore = { legacyExists },
                    clearLegacyStore = { legacyExists = false },
                ),
            ),
        )
        val wrappedStore = rawStore.withLegacyNodeImageCleanup(
            hasLegacyStore = { legacyExists },
            clearLegacyStore = { legacyExists = false },
        )
        val migratedSettings = DataStoreImageHostSettings(wrappedStore, UnencryptableCipher)

        assertEquals(NODE_IMAGE_KEY, migratedSettings.config(ImageHostProvider.NODE_IMAGE).first().token)
        assertTrue("legacy store stays while token is unencrypted", legacyExists)

        try {
            migratedSettings.save(ImageHostConfig(ImageHostProvider.NODE_IMAGE, token = "replacement"))
            fail("a failed encryption must abort the entire edit")
        } catch (_: ImageHostEncryptionException) {
            assertEquals(NODE_IMAGE_KEY, migratedSettings.config(ImageHostProvider.NODE_IMAGE).first().token)
            assertTrue(legacyExists)
        }

        // Switching to another host while NodeImage still has an unencrypted token keeps legacy intact.
        migratedSettings.select(ImageHostProvider.LSKY_PRO)
        assertTrue("switching host must not delete legacy while NodeImage token is still plaintext", legacyExists)

        // Disconnecting NodeImage removes its token and clears the leftover legacy plaintext file.
        migratedSettings.disconnect(ImageHostProvider.NODE_IMAGE)
        assertFalse("disconnecting NodeImage must clear any leftover legacy store", legacyExists)
    }

    private fun newTempStoreFile(prefix: String = "imagehost-migration"): File {
        val directory = Files.createTempDirectory("nodyssey-$prefix").toFile().apply { deleteOnExit() }
        return File(directory, "$prefix.preferences_pb")
    }

    private fun kotlinx.coroutines.test.TestScope.newTempStore(
        file: File = newTempStoreFile(),
        migrations: List<DataMigration<Preferences>>,
    ) = PreferenceDataStoreFactory.create(
        scope = backgroundScope,
        migrations = migrations,
    ) { file }

    /** What a backup, or anyone reading the file, would find where the credential used to be. */
    @Test
    fun `a token is stored encrypted and the address beside it is not`() = runTest {
        settings.save(
            ImageHostConfig(ImageHostProvider.LSKY_PRO, siteUrl = "https://img.example.com", token = "1|lskytoken"),
        )

        // Reading the same file back with a cipher that does nothing shows what actually landed on disk.
        val onDisk = DataStoreImageHostSettings(store.dataStore, PlainCipher).config(ImageHostProvider.LSKY_PRO).first()
        assertTrue("the token must be stored as ciphertext", SecretCipher.isEncrypted(onDisk.token))
        assertFalse("and must not contain the token", onDisk.token.contains("lskytoken"))
        assertEquals("https://img.example.com", onDisk.siteUrl)
    }

    /**
     * A custom host's secret is in one of two fields and the app cannot tell which, so both are
     * encrypted — the same two 断开 clears. The names and paths around them stay readable.
     */
    @Test
    fun `a custom host's secret-bearing fields are encrypted and its field names are not`() = runTest {
        settings.save(
            ImageHostConfig(
                provider = ImageHostProvider.CUSTOM,
                siteUrl = "https://img.example.com/api/upload",
                custom = CustomHostFields(
                    fileField = "smfile",
                    headerName = "X-Token",
                    headerValue = "headersecret",
                    formFields = "token=formsecret",
                    urlPath = "data.url",
                ),
            ),
        )

        val onDisk = DataStoreImageHostSettings(store.dataStore, PlainCipher).config(ImageHostProvider.CUSTOM).first()
        assertTrue(SecretCipher.isEncrypted(onDisk.custom.headerValue))
        assertTrue(SecretCipher.isEncrypted(onDisk.custom.formFields))
        assertEquals("X-Token", onDisk.custom.headerName)
        assertEquals("smfile", onDisk.custom.fileField)
        assertEquals("data.url", onDisk.custom.urlPath)

        // And it all comes back the way it was typed.
        val readable = settings.config(ImageHostProvider.CUSTOM).first()
        assertEquals("headersecret", readable.custom.headerValue)
        assertEquals("token=formsecret", readable.custom.formFields)
    }

    /**
     * An install from before this store encrypted anything. Its token is a working credential, and an
     * update that stopped reading it would disconnect the host with nothing on screen to explain why.
     */
    @Test
    fun `a plaintext token from an older version is still read as the token`() = runTest {
        // PlainCipher writes unmarked, which is exactly the shape those installs have on disk.
        DataStoreImageHostSettings(store.dataStore, PlainCipher)
            .save(ImageHostConfig(ImageHostProvider.SMMS, token = "plainsmmstoken"))

        assertEquals("plainsmmstoken", settings.config(ImageHostProvider.SMMS).first().token)
    }

    /** A restored backup carries ciphertext to a phone whose keystore has no key for it. */
    @Test
    fun `a token that cannot be decrypted reads as no token, and the address survives`() = runTest {
        settings.save(
            ImageHostConfig(ImageHostProvider.EASY_IMAGE, siteUrl = "https://img.example.com", token = "gone"),
        )

        val recovered = DataStoreImageHostSettings(store.dataStore, UnreadableCipher)
            .config(ImageHostProvider.EASY_IMAGE)
            .first()
        assertEquals("", recovered.token)
        assertEquals("https://img.example.com", recovered.siteUrl)
    }

    @Test
    fun `failure encrypting the last custom field rolls back the URL and earlier credentials`() = runTest {
        val original = ImageHostConfig(
            ImageHostProvider.CUSTOM,
            siteUrl = "https://original.example",
            custom = CustomHostFields(headerValue = "old-header", formFields = "token=old"),
        )
        settings.save(original)
        val before = store.dataStore.data.first()
        val cipher = object : SecretCipher by ReversingCipher {
            override fun encrypt(plaintext: String): String? =
                if (plaintext == "token=new") null else ReversingCipher.encrypt(plaintext)
        }
        try {
            DataStoreImageHostSettings(store.dataStore, cipher).save(
                original.copy(
                    siteUrl = "https://changed.example",
                    custom = CustomHostFields(headerValue = "new-header", formFields = "token=new"),
                ),
            )
            fail("expected the custom configuration edit to abort")
        } catch (_: ImageHostEncryptionException) {
            assertEquals(before, store.dataStore.data.first())
        }
    }

    /** Encryption failing is not a reason to fall back to plaintext. */
    @Test
    fun `a device that cannot encrypt stores no token at all`() = runTest {
        try {
            DataStoreImageHostSettings(store.dataStore, UnencryptableCipher)
                .save(ImageHostConfig(ImageHostProvider.IMGBB, token = "neverstored"))
            fail("expected encryption failure")
        } catch (_: ImageHostEncryptionException) {
            assertFalse(store.dataStore.data.first().contains(ImageHostKeys.token(ImageHostProvider.IMGBB)))
        }

        assertEquals("", DataStoreImageHostSettings(store.dataStore, PlainCipher).config(ImageHostProvider.IMGBB).first().token)
    }

    /**
     * The upgrade path: the credentials an install already has are encrypted on the first launch after
     * the update, not whenever the user next happens to open 图床设置 and press 保存.
     */
    @Test
    fun `credentials already in the store are encrypted once, and configuration is left alone`() = runTest {
        val existing = mutablePreferencesOf(
            ImageHostKeys.token(ImageHostProvider.NODE_IMAGE) to "plaintoken",
            ImageHostKeys.siteUrl(ImageHostProvider.LSKY_PRO) to "https://img.example.com",
            ImageHostKeys.CUSTOM_HEADER_VALUE to "plainheader",
            ImageHostKeys.CUSTOM_HEADER_NAME to "X-Token",
        )
        val migration = ImageHostSecretEncryptionMigration(ReversingCipher)

        assertTrue("plaintext in the store is what this migration is for", migration.shouldMigrate(existing))
        val migrated = migration.migrate(existing)

        assertEquals(SecretCipher.MARKER + "nekotnialp", migrated[ImageHostKeys.token(ImageHostProvider.NODE_IMAGE)])
        assertEquals(SecretCipher.MARKER + "redaehnialp", migrated[ImageHostKeys.CUSTOM_HEADER_VALUE])
        assertEquals("https://img.example.com", migrated[ImageHostKeys.siteUrl(ImageHostProvider.LSKY_PRO)])
        assertEquals("X-Token", migrated[ImageHostKeys.CUSTOM_HEADER_NAME])
        assertFalse("it must not run twice", migration.shouldMigrate(migrated))
    }

    /** A keystore that refuses must leave a working credential working, not drop it. */
    @Test
    fun `a device that cannot encrypt keeps its credentials readable`() = runTest {
        val existing = mutablePreferencesOf(ImageHostKeys.token(ImageHostProvider.SMMS) to "plaintoken")

        val migrated = ImageHostSecretEncryptionMigration(UnencryptableCipher).migrate(existing)

        assertEquals("plaintoken", migrated[ImageHostKeys.token(ImageHostProvider.SMMS)])
    }
}
