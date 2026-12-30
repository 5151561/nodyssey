package io.github.nodyssey.data.offline

import io.github.nodyssey.core.Site
import okio.FileSystem
import okio.IOException
import okio.Path
import kotlin.concurrent.Volatile

private const val MARKER = ".legacy-migrated"

/** Both sites used the same URL-based names. Only the site's Room rows establish ownership. */
class LegacyOfflineImages(
    private val root: Path,
    private val legacyRoot: Path,
    private val fs: FileSystem,
    private val onStored: (String) -> Unit = {},
) {
    private val source = legacyRoot / "images"
    private val images = root / "images"
    private val marker = root / MARKER

    @Volatile
    private var complete = false

    val pending: Boolean
        get() {
            if (complete) return false
            if (!fs.exists(marker) && fs.metadataOrNull(source)?.isDirectory == true) return true
            complete = true
            return false
        }

    fun contains(name: String): Boolean = pending && fs.metadataOrNull(source / name)?.isRegularFile == true

    /** Called under the active library's mutex or by the single inactive-site startup task. */
    fun migrate(fileNames: Collection<String>) {
        if (!pending) return
        val entries = fs.listOrNull(source)?.mapTo(hashSetOf()) { it.name } ?: return
        var failed = false
        for (name in fileNames) {
            if (name !in entries) continue
            val target = images / name
            val temp = images / "$name.migrate.tmp"
            try {
                if (fs.metadataOrNull(target)?.isRegularFile != true) {
                    fs.createDirectories(images)
                    fs.copy(source / name, temp)
                    fs.atomicMove(temp, target)
                }
                onStored(name)
            } catch (_: IOException) {
                failed = true
                runCatching { fs.delete(temp) }
            }
        }
        if (failed) return
        try {
            fs.createDirectories(root)
            fs.write(marker) {}
        } catch (_: IOException) {
            return
        }
        complete = true
        reclaimIfComplete()
    }

    internal fun reclaimIfComplete() {
        val base = legacyRoot.parent ?: return
        try {
            if (Site.entries.all { fs.metadataOrNull(base / offlineDirectoryName(it) / MARKER)?.isRegularFile == true }) {
                fs.deleteRecursively(source, mustExist = false)
            }
        } catch (_: IOException) {
            // Both copies are safe. Retry cleanup at the next launch.
        }
    }
}
