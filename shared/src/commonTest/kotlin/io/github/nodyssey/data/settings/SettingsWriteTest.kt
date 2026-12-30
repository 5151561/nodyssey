package io.github.nodyssey.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import okio.IOException
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import androidx.datastore.core.IOException as DataStoreIOException

class SettingsWriteTest {
    private val store = FailingStore()
    private val repository = SettingsRepository(store)

    @Test
    fun `a failed recolour preserves the original and retry replaces it atomically`() = runTest {
        val old = 0xff123456.toInt()
        val new = 0xff654321.toInt()
        repository.selectCustomSeed(old, "Original")
        val before = repository.settings.first()
        store.failure = IOException("disk full")
        repository.selectCustomSeed(new, "Replacement", replacing = old)
        assertTrue(repository.writeFailed.value)
        assertEquals(before, repository.settings.first())

        repository.acknowledgeWriteFailure()
        repository.selectCustomSeed(new, "Replacement", replacing = old)
        assertEquals(before.copy(seedColor = new, savedThemes = listOf(SavedTheme("Replacement", new))), repository.settings.first())
        assertFalse(repository.writeFailed.value)
    }

    @Test
    fun `a second failure is reported after the first was acknowledged`() = runTest {
        store.failure = DataStoreIOException("read-only")
        repository.setThemePack(ThemePackId.NIGHT_HARBOR)
        assertTrue(repository.writeFailed.value)
        assertEquals(ThemePackId.PLAZA, repository.settings.first().themePack)
        repository.acknowledgeWriteFailure()
        assertFalse(repository.writeFailed.value)
        store.failure = IOException("disk full")
        assertFalse(repository.setReadHistoryLimit(100))
        assertTrue(repository.writeFailed.value)
    }

    @Test
    fun `cancellation and programming errors are not storage failures`() = runTest {
        store.failure = CancellationException()
        assertFailsWith<CancellationException> { repository.setPersonalPalette(true) }
        store.failure = IllegalStateException()
        assertFailsWith<IllegalStateException> { repository.setPersonalPalette(true) }
        assertFalse(repository.writeFailed.value)
    }

    @Test
    fun `failed notification checkpoints still reach background callers`() = runTest {
        store.failure = IOException("read-only")
        assertFailsWith<IOException> { repository.setKeywordAlertBaseline(42) }
        assertFalse(repository.writeFailed.value)
    }

    private class FailingStore : DataStore<Preferences> {
        override val data = MutableStateFlow(emptyPreferences())
        var failure: Exception? = null

        override suspend fun updateData(transform: suspend (t: Preferences) -> Preferences): Preferences {
            val updated = transform(data.value)
            failure?.let {
                failure = null
                throw it
            }
            data.value = updated
            return updated
        }
    }
}
