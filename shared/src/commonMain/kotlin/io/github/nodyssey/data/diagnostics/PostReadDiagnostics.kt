package io.github.nodyssey.data.diagnostics

import io.github.plaza.core.net.SiteError
import io.github.plaza.core.net.SiteException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update

/** Process-local counts for board, search and thread reads. No addresses, identifiers or bodies. */
data class PostReadCounts(
    val transport: Int = 0,
    val refused: Int = 0,
    val parsing: Int = 0,
    val offline: Int = 0,
)

class PostReadDiagnostics {
    private val counts = MutableStateFlow(PostReadCounts())
    fun snapshot(): PostReadCounts = counts.value

    internal suspend fun <T> record(read: suspend () -> T): T = try {
        read()
    } catch (failure: SiteException) {
        counts.update {
            when (failure.error) {
                SiteError.Network -> it.copy(transport = it.transport + 1)
                SiteError.Unparsable -> it.copy(parsing = it.parsing + 1)
                else -> it.copy(refused = it.refused + 1)
            }
        }
        throw failure
    }

    internal fun usedOfflineCopy() {
        counts.update { it.copy(offline = it.offline + 1) }
    }
}
