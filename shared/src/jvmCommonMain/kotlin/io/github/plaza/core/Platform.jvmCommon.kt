package io.github.plaza.core

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers

internal actual fun currentTimeMillis(): Long = System.currentTimeMillis()

internal actual fun ioDispatcher(): CoroutineDispatcher = Dispatchers.IO

internal actual class PlatformLock {
    actual fun <T> withLock(block: () -> T): T = synchronized(this) { block() }
}
