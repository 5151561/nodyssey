package io.github.nodyssey.data.offline

import android.os.StatFs
import io.github.nodyssey.core.ActiveSite
import io.github.nodyssey.core.Site
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap

/**
 * [OfflineFileStore] on this device's filesystem.
 *
 * SHA-256 of the URL is the file name — see the interface for why the *URL* rather than the bytes.
 *
 * In `:app` rather than in `:shared/androidMain`, which is where the OkHttp half of this package
 * went: [fileOf] is the reason. `OfflineImageInterceptor` hands Coil a `File`, and a `File` is
 * exactly what the contract above cannot promise. That method is this class's own, not the
 * interface's, and its one caller is in this module.
 */
class AndroidOfflineFileStore(
    /** `filesDir/offline-<site>`, not `cacheDir` — the system may empty a cache directory at will. */
    val root: File,
    /** Legacy shared `filesDir/offline`, read-only during one-time migration. */
    private val legacyRoot: File? = null,
) : OfflineFileStore {
    private val images = File(root, "images")
    private val legacyImages = legacyRoot?.let { File(it, "images") }
    private val migrationMarker = File(root, LEGACY_MIGRATION_MARKER)

    @Volatile
    private var legacyMigrated: Boolean = legacyRoot == null

    /**
     * In-memory index of stored image file names so [fileOf] (called on every Coil image request)
     * avoids SHA-256 hashing and filesystem `stat()` syscalls when no offline images are stored or
     * when the requested URL is not in the offline store.
     */
    @Volatile
    private var storedNames: MutableSet<String>? = null

    private fun index(): MutableSet<String> {
        storedNames?.let { return it }
        return synchronized(this) {
            storedNames?.let { return@synchronized it }
            val loaded = ConcurrentHashMap.newKeySet<String>()
            images.list()?.let { loaded.addAll(it) }
            storedNames = loaded
            loaded
        }
    }

    override fun nameOf(url: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
        val chars = CharArray(digest.size * 2)
        for (i in digest.indices) {
            val v = digest[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[v ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[v and 0x0F]
        }
        return String(chars)
    }

    override fun hasStored(url: String): Boolean = fileOf(url) != null

    /** The stored file for this URL, or null when this device does not have it. */
    fun fileOf(url: String): File? {
        val names = index()
        if (names.isEmpty()) return null
        val name = nameOf(url)
        if (name !in names) return null
        val file = File(images, name)
        return if (file.isFile) {
            file
        } else {
            names.remove(name)
            null
        }
    }

    override fun write(
        name: String,
        bytes: ByteArray,
    ): Long {
        images.mkdirs()
        val file = File(images, name)
        file.writeBytes(bytes)
        index().add(name)
        return file.length()
    }

    override fun sweep(keep: Set<String>) {
        val names = index()
        images.listFiles()?.forEach { file ->
            if (file.name !in keep) {
                file.delete()
                names.remove(file.name)
            }
        }
    }

    override fun clear() {
        images.deleteRecursively()
        storedNames?.clear()
    }

    /**
     * A reading of exactly zero is folded into "will not say" on purpose. It is what a `StatFs` that
     * cannot model this path answers, and it cannot be told apart from a volume that genuinely has
     * nothing left — so the app declines to guess and lets the write itself be the authority, which
     * it has to be anyway: this class cannot reserve the space between the check and the write.
     */
    override fun freeBytes(): Long? =
        runCatching {
            root.mkdirs()
            StatFs(root.path).availableBytes.takeIf { it > 0 }
        }.getOrNull()

    override fun hasRoomFor(bytes: Long): Boolean {
        val free = freeBytes() ?: return true
        return free - bytes > OfflineFileStore.SPACE_FLOOR_BYTES
    }

    override val needsLegacyMigration: Boolean
        get() {
            if (legacyMigrated) return false
            val legacy = legacyImages ?: return false
            if (migrationMarker.isFile || !legacy.isDirectory) {
                legacyMigrated = true
                if (legacy.isDirectory) reclaimLegacyImages()
                return false
            }
            return true
        }

    override fun migrateFromLegacy(fileNames: Collection<String>) {
        if (!needsLegacyMigration) return
        synchronized(this) {
            if (legacyMigrated) return
            val legacy =
                legacyImages ?: run {
                    legacyMigrated = true
                    return
                }
            if (migrationMarker.isFile || !legacy.isDirectory) {
                legacyMigrated = true
                return
            }
            val legacyEntries = legacy.list()?.toHashSet() ?: return
            if (legacyEntries.isEmpty()) {
                markLegacyMigrated()
                return
            }
            var allCopied = true
            val names = index()
            for (name in fileNames) {
                if (name !in legacyEntries) continue
                val target = File(images, name)
                if (target.isFile) {
                    names.add(name)
                    continue
                }
                val source = File(legacy, name)
                if (!source.isFile) return
                val copied =
                    runCatching {
                        images.mkdirs()
                        copyAtomically(source, target)
                    }.isSuccess
                if (copied) {
                    names.add(name)
                } else {
                    allCopied = false
                }
            }
            if (allCopied) {
                markLegacyMigrated()
            }
        }
    }

    private fun copyAtomically(
        source: File,
        target: File,
    ) {
        val temp = File(images, "${target.name}.migrate.tmp")
        try {
            source.inputStream().use { input ->
                temp.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            // Never stream directly to the final path. A partial file would look complete on retry.
            check(temp.renameTo(target)) { "Could not commit migrated image" }
        } catch (t: Throwable) {
            temp.delete()
            throw t
        }
    }

    private fun reclaimLegacyImages() {
        val base = legacyRoot?.parentFile ?: return
        if (Site.entries.all { File(File(base, offlineDirectoryName(it)), LEGACY_MIGRATION_MARKER).isFile }) {
            legacyImages?.deleteRecursively()
        }
    }

    private fun markLegacyMigrated() {
        runCatching {
            root.mkdirs()
            migrationMarker.createNewFile()
        }.onFailure { return }
        legacyMigrated = true
        reclaimLegacyImages()
    }

    companion object {
        private const val LEGACY_MIGRATION_MARKER = ".legacy-migrated"
        private val HEX_CHARS = "0123456789abcdef".toCharArray()
        private val instances = ConcurrentHashMap<String, AndroidOfflineFileStore>()

        /**
         * Opens the per-site directory downloads live in, sharing one in-memory index per canonical
         * directory so writes from the offline engine immediately become visible to Coil's
         * [OfflineImageInterceptor].
         */
        fun of(
            filesDir: File,
            site: Site = ActiveSite.current,
        ): AndroidOfflineFileStore {
            val offlineRoot = File(filesDir, offlineDirectoryName(site))
            val legacyRoot = File(filesDir, "offline")
            val key = runCatching { offlineRoot.canonicalPath }.getOrElse { offlineRoot.absolutePath }
            return instances.computeIfAbsent(key) { AndroidOfflineFileStore(offlineRoot, legacyRoot) }
        }
    }
}
