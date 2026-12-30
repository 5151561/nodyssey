package io.github.nodyssey.data.settings

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import okio.IOException
import androidx.datastore.core.IOException as DataStoreIOException

/** DataStore and its Okio storage have distinct IOException types on Native. */
suspend fun trySettingsWrite(write: suspend () -> Unit): Boolean =
    try {
        write()
        true
    } catch (failure: Exception) {
        if (failure !is IOException && failure !is DataStoreIOException) throw failure
        currentCoroutineContext().ensureActive()
        false
    }

/** Coalesce failed edits until the visible app has shown the failure. */
internal class SettingsWrites {
    private val failed = MutableStateFlow(false)
    val pendingFailure = failed.asStateFlow()

    suspend fun save(write: suspend () -> Unit): Boolean {
        val saved = trySettingsWrite(write)
        if (!saved) failed.value = true
        return saved
    }

    fun acknowledge() {
        failed.value = false
    }
}
