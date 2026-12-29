package io.github.nodyssey.data.local

import androidx.room.ConstructedBy
import androidx.room.Database
import androidx.room.RoomDatabase
import androidx.room.RoomDatabaseConstructor
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.execSQL

/**
 * The offline-first single source of truth.
 *
 * Offline-capable screens read their durable content from here; for those flows the network layer's
 * job is to write into the database. That inversion is the whole point of phase two — before it,
 * going back to a list meant re-requesting it and aeroplane mode meant a blank screen.
 */
@Database(
    entities = [
        BoardEntity::class,
        PostEntity::class,
        FeedPositionEntity::class,
        FeedRemoteKeyEntity::class,
        PostDetailEntity::class,
        CommentEntity::class,
        ReadMarkEntity::class,
        ReadingPositionEntity::class,
        CacheSessionEntity::class,
        SelfProfileEntity::class,
        OfflineThreadEntity::class,
        OfflineCommentEntity::class,
        OfflineImageEntity::class,
        CollectedPostMetaEntity::class,
        UserNoteEntity::class,
        TitleKeywordEntity::class,
        TrackedThreadEntity::class,
        TitleRegexHitEntity::class,
        MyStickerEntity::class,
        StickerRepoEntity::class,
        StickerFolderEntity::class,
    ],
    version = 21,
    exportSchema = true,
)
@TypeConverters(RichContentConverters::class)
@ConstructedBy(NodeSeekDatabaseConstructor::class)
abstract class NodeSeekDatabase : RoomDatabase() {
    abstract fun boardDao(): BoardDao

    abstract fun feedDao(): FeedDao

    abstract fun postDetailDao(): PostDetailDao

    abstract fun readMarkDao(): ReadMarkDao

    abstract fun readingPositionDao(): ReadingPositionDao

    abstract fun cacheSessionDao(): CacheSessionDao

    abstract fun profileDao(): ProfileDao

    abstract fun offlineDao(): OfflineDao

    abstract fun collectedPostMetaDao(): CollectedPostMetaDao

    abstract fun userNoteDao(): UserNoteDao

    abstract fun titleKeywordDao(): TitleKeywordDao

    abstract fun trackedThreadDao(): TrackedThreadDao

    abstract fun stickerDao(): StickerDao
}

/**
 * How a target reaches the implementation Room generates for [NodeSeekDatabase].
 *
 * Required because the `@Database` class is in `commonMain` and the generated implementation is per
 * target: an `expect object` is the only thing `commonMain` can name. **The `actual`s are generated
 * by Room's own KSP processor** — writing one by hand is the mistake this KDoc exists to prevent,
 * and the "expected object has no actual declaration" error means the processor did not run for that
 * target rather than that a file is missing.
 */
@Suppress("KotlinNoActualForExpect")
expect object NodeSeekDatabaseConstructor : RoomDatabaseConstructor<NodeSeekDatabase> {
    override fun initialize(): NodeSeekDatabase
}

/** Adds the signed-in profile cache without disturbing existing posts or read marks. */
val MIGRATION_3_4 =
    object : Migration(3, 4) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `self_profile` (
                    `sessionFingerprint` INTEGER NOT NULL,
                    `uid` INTEGER NOT NULL,
                    `name` TEXT NOT NULL,
                    `avatarUrl` TEXT NOT NULL,
                    `rank` INTEGER,
                    `createdAt` TEXT,
                    `chickenCount` INTEGER,
                    `starCount` INTEGER,
                    `streakDays` INTEGER,
                    `bio` TEXT,
                    `readme` TEXT,
                    `topicCount` INTEGER,
                    `commentCount` INTEGER,
                    `cachedAtMillis` INTEGER NOT NULL,
                    PRIMARY KEY(`sessionFingerprint`)
                )
                """.trimIndent(),
            )
        }
    }

/**
 * Gives a cached thread a start as well as an end, so a jump can load page 12 alone.
 *
 * Every v4 row held a prefix that began at page 1, which is exactly the default, and `loadedPages`
 * counted that prefix — the same number as the window's last page. So the whole upgrade is one
 * column, and no stored thread has to be re-fetched to be readable.
 */
val MIGRATION_4_5 =
    object : Migration(4, 5) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                "ALTER TABLE `post_details` ADD COLUMN `firstLoadedPage` INTEGER NOT NULL DEFAULT 1",
            )
        }
    }

/**
 * Records the site's block mark on a cached row.
 *
 * Defaulting to 0 is right for every stored row: they were parsed before the mark was read, so
 * nothing is known about them, and "not blocked" is what the app did with them anyway. The next
 * refresh writes the truth. Comments need no migration — their column is a serialized `PostContent`
 * and the new field has a default.
 */
val MIGRATION_5_6 =
    object : Migration(5, 6) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("ALTER TABLE `posts` ADD COLUMN `isBlocked` INTEGER NOT NULL DEFAULT 0")
        }
    }

/**
 * Gives read marks enough of a thread to list it as browsing history, and cached threads a place to
 * remember whether they are collected.
 *
 * Two tables in one migration because they ship together, and because both are the same kind of
 * change: a fact the app never used to record. Every column is nullable with no default, which is
 * the whole point — a v6 row genuinely does not know its own title or collection state, and writing
 * `''` or `0` would dress that ignorance up as an answer. The screens read null as "ask the server"
 * rather than as "no".
 */
val MIGRATION_6_7 =
    object : Migration(6, 7) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("ALTER TABLE `post_read_marks` ADD COLUMN `title` TEXT")
            connection.execSQL("ALTER TABLE `post_read_marks` ADD COLUMN `authorName` TEXT")
            connection.execSQL("ALTER TABLE `post_read_marks` ADD COLUMN `authorUid` INTEGER")
            connection.execSQL("ALTER TABLE `post_read_marks` ADD COLUMN `categoryTitle` TEXT")
            connection.execSQL("ALTER TABLE `post_read_marks` ADD COLUMN `commentCount` INTEGER")
            connection.execSQL("ALTER TABLE `post_details` ADD COLUMN `collected` INTEGER")
            connection.execSQL("ALTER TABLE `post_details` ADD COLUMN `collectionCount` INTEGER")
        }
    }

/**
 * Gives every thread a place to remember which page and floor it was left on.
 *
 * A new table and nothing else: no existing row means anything different afterwards. Nobody is
 * upgrading with places to carry over either — the bookmark shipped in this same release, so the
 * only stores that ever held one are the debug builds this branch was tested on.
 */
val MIGRATION_7_8 =
    object : Migration(7, 8) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `post_reading_positions` (
                    `postId` INTEGER NOT NULL,
                    `page` INTEGER NOT NULL,
                    `floor` TEXT,
                    `updatedAtMillis` INTEGER NOT NULL,
                    PRIMARY KEY(`postId`)
                )
                """.trimIndent(),
            )
        }
    }

/**
 * Teaches a stored feed which page each row came from, and how many pages the site offered.
 *
 * Both defaults describe a v8 store honestly rather than conveniently: every stored feed began at
 * page 1 and was only ever appended to, so `page = 1` is wrong for the tail and right for the head —
 * and the tail corrects itself on the next refresh, which clears the feed and rewrites every row.
 * `totalPages = 1` is the same claim the pager makes when it offers no other page, so 首页翻页栏
 * stays hidden on an unrefreshed store instead of drawing "第 1 / 1 页" over a list of hundreds.
 */
val MIGRATION_8_9 =
    object : Migration(8, 9) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("ALTER TABLE `feed_positions` ADD COLUMN `page` INTEGER NOT NULL DEFAULT 1")
            connection.execSQL("ALTER TABLE `feed_remote_keys` ADD COLUMN `totalPages` INTEGER NOT NULL DEFAULT 1")
        }
    }

/**
 * Gives stored rows somewhere to remember 推荐阅读.
 *
 * The two defaults differ because the two columns answer different questions. A list row is rewritten
 * on the next refresh, so `0` is a value that corrects itself and keeps the column non-null. A cached
 * thread may never be re-fetched from page 1, so its column stays nullable and starts null: "no page
 * has said" rather than "not 加精", which is the same rule `collected` already follows.
 */
val MIGRATION_9_10 =
    object : Migration(9, 10) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("ALTER TABLE `posts` ADD COLUMN `isAwarded` INTEGER NOT NULL DEFAULT 0")
            connection.execSQL("ALTER TABLE `post_details` ADD COLUMN `isAwarded` INTEGER DEFAULT NULL")
        }
    }

/**
 * Gives 离线阅读 somewhere to put the threads it downloads.
 *
 * Three new tables and not one existing column touched, which is the point: the download engine is
 * a second store beside the reader's cache, not a flag on it — see `OfflineEntities.kt` for why a
 * pin bit on `post_details` could not have held. Nothing to back-fill either; a device upgrading
 * has downloaded nothing, and that is exactly what an empty table says.
 */
val MIGRATION_10_11 =
    object : Migration(10, 11) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `offline_threads` (
                    `postId` INTEGER NOT NULL,
                    `title` TEXT NOT NULL,
                    `body` TEXT,
                    `totalPages` INTEGER NOT NULL,
                    `storedCommentCount` INTEGER NOT NULL,
                    `remoteCommentCount` INTEGER,
                    `status` INTEGER NOT NULL,
                    `progress` REAL,
                    `failure` INTEGER,
                    `textBytes` INTEGER NOT NULL,
                    `collected` INTEGER,
                    `collectionCount` INTEGER,
                    `isAwarded` INTEGER,
                    `queuedAtMillis` INTEGER NOT NULL,
                    `downloadedAtMillis` INTEGER,
                    PRIMARY KEY(`postId`)
                )
                """.trimIndent(),
            )
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `offline_comments` (
                    `postId` INTEGER NOT NULL,
                    `page` INTEGER NOT NULL,
                    `position` INTEGER NOT NULL,
                    `content` TEXT NOT NULL,
                    PRIMARY KEY(`postId`, `page`, `position`),
                    FOREIGN KEY(`postId`) REFERENCES `offline_threads`(`postId`)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `offline_images` (
                    `postId` INTEGER NOT NULL,
                    `url` TEXT NOT NULL,
                    `fileName` TEXT NOT NULL,
                    `bytes` INTEGER NOT NULL,
                    PRIMARY KEY(`postId`, `url`),
                    FOREIGN KEY(`postId`) REFERENCES `offline_threads`(`postId`)
                        ON UPDATE NO ACTION ON DELETE CASCADE
                )
                """.trimIndent(),
            )
            connection.execSQL("CREATE INDEX IF NOT EXISTS `index_offline_images_fileName` ON `offline_images` (`fileName`)")
        }
    }

/**
 * Gives 收藏 somewhere to keep what the site has already said about a collected thread.
 *
 * One table, every column nullable, nothing back-filled — and the empty start is honest rather than
 * merely convenient: on the device this upgrades, the app has been told plenty about these threads
 * and never wrote any of it down. The rows fill in as they are learned again, which for a thread the
 * reader opens or downloads is immediately, and for one they never touch again is never — the same
 * bare row the list already draws today.
 */
val MIGRATION_11_12 =
    object : Migration(11, 12) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `collected_post_meta` (
                    `postId` INTEGER NOT NULL,
                    `title` TEXT,
                    `categoryTitle` TEXT,
                    `categorySlug` TEXT,
                    `authorName` TEXT,
                    `commentCount` INTEGER,
                    `createdAtText` TEXT,
                    `updatedAtMillis` INTEGER NOT NULL,
                    PRIMARY KEY(`postId`)
                )
                """.trimIndent(),
            )
        }
    }

/**
 * Gives a remembered thread its author's picture.
 *
 * Two columns, both null on every existing row, and null is the honest value: v12 stored the
 * author's *name* and never asked anything for a face, so no row can be back-filled from what is
 * already in the file. They fill in the next time the thread is opened, collected or downloaded.
 *
 * A version of its own rather than a wider v12, even though v12 has never shipped: the identity
 * hash is checked at open time and a changed one at an unchanged version is not something
 * `fallbackToDestructiveMigration` catches — it throws, and every device carrying a test build of
 * v12 would crash on launch rather than upgrade.
 */
val MIGRATION_12_13 =
    object : Migration(12, 13) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("ALTER TABLE `collected_post_meta` ADD COLUMN `avatarUrl` TEXT")
            connection.execSQL("ALTER TABLE `collected_post_meta` ADD COLUMN `authorUid` INTEGER")
        }
    }

/**
 * Gives the remembered threads a *list* as well as details.
 *
 * v13 could say what it knew about a collected thread and not which threads were collected, so 收藏
 * had to ask the site before it could draw anything — and an aeroplane turned a screen built around
 * downloaded reading into an error page. The column is null on every existing row, which is the
 * honest value: no walk has recorded a list yet, and the first successful load writes one.
 */
val MIGRATION_13_14 =
    object : Migration(13, 14) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("ALTER TABLE `collected_post_meta` ADD COLUMN `listedOrder` INTEGER")
        }
    }

/**
 * Gives a feed row the name of whoever replied last, which the card's foot prints beside the time.
 *
 * Null on every existing row: v14 never read the name, and a list row is rewritten by the next
 * refresh of its board anyway, so nothing is worth back-filling.
 */
val MIGRATION_14_15 =
    object : Migration(14, 15) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("ALTER TABLE `posts` ADD COLUMN `lastCommenterName` TEXT")
        }
    }

/**
 * Gives the reader's own decisions somewhere to live: 备注, title keywords to hide or be told about,
 * and threads to follow.
 *
 * Three new tables and nothing else. They ship together because they are one kind of thing — state
 * the site has never heard of — and an upgrading device has decided none of it yet, which is exactly
 * what three empty tables say.
 */
val MIGRATION_15_16 =
    object : Migration(15, 16) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `user_notes` (
                    `uid` INTEGER NOT NULL,
                    `note` TEXT NOT NULL,
                    `updatedAtMillis` INTEGER NOT NULL,
                    PRIMARY KEY(`uid`)
                )
                """.trimIndent(),
            )
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `title_keywords` (
                    `kind` TEXT NOT NULL,
                    `keyword` TEXT NOT NULL,
                    `addedAtMillis` INTEGER NOT NULL,
                    PRIMARY KEY(`kind`, `keyword`)
                )
                """.trimIndent(),
            )
            connection.execSQL(
                """
                CREATE TABLE IF NOT EXISTS `tracked_threads` (
                    `postId` INTEGER NOT NULL,
                    `title` TEXT NOT NULL,
                    `lastKnownCount` INTEGER NOT NULL,
                    `addedAtMillis` INTEGER NOT NULL,
                    PRIMARY KEY(`postId`)
                )
                """.trimIndent(),
            )
        }
    }

/**
 * Gives a followed thread its author and board, so 追踪的帖子 can say more than a title.
 *
 * Null on every existing row, which is honest: v16 never recorded them. A version of its own rather
 * than a wider v16 because debug builds already carry v16, and a changed identity hash at the same
 * version throws on open instead of upgrading.
 */
val MIGRATION_16_17 =
    object : Migration(16, 17) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("ALTER TABLE `tracked_threads` ADD COLUMN `authorName` TEXT")
            connection.execSQL("ALTER TABLE `tracked_threads` ADD COLUMN `categoryTitle` TEXT")
            connection.execSQL("ALTER TABLE `tracked_threads` ADD COLUMN `categorySlug` TEXT")
        }
    }

/**
 * Adds the table 标题屏蔽's regular-expression rules are matched into. Empty on arrival, which is
 * right: no build before this one could store such a rule.
 */
val MIGRATION_17_18 =
    object : Migration(17, 18) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                "CREATE TABLE IF NOT EXISTS `title_regex_hits` (`postId` INTEGER NOT NULL, PRIMARY KEY(`postId`))",
            )
        }
    }

/**
 * Adds 我的表情 and the GitHub sticker packs. All three tables arrive empty, which is right: no
 * build before this one could save a sticker.
 */
val MIGRATION_18_19 =
    object : Migration(18, 19) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL(
                "CREATE TABLE IF NOT EXISTS `my_stickers` (`url` TEXT NOT NULL, `name` TEXT NOT NULL, " +
                    "`position` INTEGER NOT NULL, `addedAtMillis` INTEGER NOT NULL, PRIMARY KEY(`url`))",
            )
            connection.execSQL(
                "CREATE TABLE IF NOT EXISTS `sticker_repos` (`slug` TEXT NOT NULL, `ref` TEXT NOT NULL, " +
                    "`pinnedSha` TEXT NOT NULL, `latestSha` TEXT, `checkedAtMillis` INTEGER NOT NULL, " +
                    "`position` INTEGER NOT NULL, PRIMARY KEY(`slug`))",
            )
            connection.execSQL(
                "CREATE TABLE IF NOT EXISTS `sticker_folders` (`repoSlug` TEXT NOT NULL, `path` TEXT NOT NULL, " +
                    "`files` TEXT NOT NULL, `pendingFiles` TEXT, `hidden` INTEGER NOT NULL, " +
                    "`position` INTEGER NOT NULL, PRIMARY KEY(`repoSlug`, `path`))",
            )
        }
    }

/**
 * Adds how many image folders a subscribed repository has. Null on the rows already there, which is
 * honest — v19 never counted — until the next update check lists the repository and fills it in. A
 * version of its own rather than a wider v19: debug builds already carry v19.
 */
val MIGRATION_19_20 =
    object : Migration(19, 20) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("ALTER TABLE `sticker_repos` ADD COLUMN `folderCount` INTEGER")
        }
    }

// Version zero covers both unversioned formats. Only the live cookie jar can disambiguate them.
val MIGRATION_20_21 =
    object : Migration(20, 21) {
        override fun migrate(connection: SQLiteConnection) {
            connection.execSQL("ALTER TABLE `cache_session` ADD COLUMN `fingerprintVersion` INTEGER NOT NULL DEFAULT 0")
        }
    }

/**
 * Every migration this schema has, in order — the list `createNodeSeekDatabase` opens the file with.
 *
 * Named here, beside the migrations themselves, rather than at the builder: which upgrades are known
 * is a fact about the schema, and leaving one out is how a device with real content in it takes the
 * destructive fallback instead.
 *
 * This and each `MIGRATION_*` beside it are public rather than `internal`, which they were while the
 * schema lived in `:app`. Two consumers outside this module need them by name: the migration test,
 * which runs where Room's Android `MigrationTestHelper` and Robolectric already work, and any
 * platform shell that assembles a builder of its own.
 */
val NODESEEK_MIGRATIONS = arrayOf(
    MIGRATION_3_4,
    MIGRATION_4_5,
    MIGRATION_5_6,
    MIGRATION_6_7,
    MIGRATION_7_8,
    MIGRATION_8_9,
    MIGRATION_9_10,
    MIGRATION_10_11,
    MIGRATION_11_12,
    MIGRATION_12_13,
    MIGRATION_13_14,
    MIGRATION_14_15,
    MIGRATION_15_16,
    MIGRATION_16_17,
    MIGRATION_17_18,
    MIGRATION_18_19,
    MIGRATION_19_20,
    MIGRATION_20_21,
)
