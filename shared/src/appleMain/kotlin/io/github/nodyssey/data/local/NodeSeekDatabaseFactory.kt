package io.github.nodyssey.data.local

import androidx.room.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import io.github.nodyssey.core.ActiveSite
import io.github.nodyssey.core.Site
import kotlinx.cinterop.ExperimentalForeignApi
import platform.Foundation.NSApplicationSupportDirectory
import platform.Foundation.NSFileManager
import platform.Foundation.NSURL
import platform.Foundation.NSUserDomainMask

/**
 * The same database, opened where an Apple platform keeps one.
 *
 * Application Support rather than Documents: this file is the app's cache and bookkeeping, not
 * something the person using it produced, and Documents is the directory a file-browsing user is
 * shown. The file name is the one Android already uses — see [databaseFileName] — which costs
 * nothing and makes a store recognisable across the two.
 *
 * [BundledSQLiteDriver] rather than the platform's own: Apple ships a system SQLite but Room's
 * driver for it is Android's, and a bundled copy is also the only way both targets are known to be
 * on the same SQLite version as the schemas were generated against.
 */
@OptIn(ExperimentalForeignApi::class)
fun createNodeSeekDatabase(site: Site = ActiveSite.current): NodeSeekDatabase =
    Room
        .databaseBuilder<NodeSeekDatabase>(name = nodeSeekDatabasePath(site))
        .setDriver(BundledSQLiteDriver())
        .addMigrations(*NODESEEK_MIGRATIONS)
        // The same narrowing as the Android factory, and see the note there: only v1/v2 — the
        // versions with no migration — and downgrades fall back destructively; a missing future
        // migration crashes at open instead of silently emptying the store.
        .apply {
            // A background scan must never reset another site's database.
            if (site == ActiveSite.current) {
                fallbackToDestructiveMigrationFrom(dropAllTables = true, 1, 2)
                fallbackToDestructiveMigrationOnDowngrade(dropAllTables = true)
            }
        }
        .build()

@OptIn(ExperimentalForeignApi::class)
private fun nodeSeekDatabasePath(site: Site): String {
    val directory: NSURL? =
        NSFileManager.defaultManager.URLForDirectory(
            directory = NSApplicationSupportDirectory,
            inDomain = NSUserDomainMask,
            appropriateForURL = null,
            create = true,
            error = null,
        )
    return requireNotNull(directory?.path) { "no Application Support directory" } +
        "/" + databaseFileName(site)
}
