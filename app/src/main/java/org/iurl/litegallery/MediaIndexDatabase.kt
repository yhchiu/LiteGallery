package org.iurl.litegallery

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.flow.MutableStateFlow

@Database(
    entities = [
        MediaIndexEntity::class,
        FolderIndexEntity::class,
        MediaSyncStateEntity::class,
        PendingMedia::class,
        MediaIndexBuild::class,
        FolderPreference::class,
        FolderPosition::class,
        PlaybackHistoryEntry::class,
        FavoriteEntity::class,
        PendingMediaChange::class,
        SavedSearch::class,
        VirtualAlbum::class,
        AlbumMember::class
    ],
    version = 11,
    exportSchema = false
)
abstract class MediaIndexDatabase : RoomDatabase() {

    abstract fun mediaIndexDao(): MediaIndexDao
    abstract fun folderPreferenceDao(): FolderPreferenceDao

    abstract fun folderPositionDao(): FolderPositionDao

    abstract fun playbackHistoryDao(): PlaybackHistoryDao

    abstract fun favoriteDao(): FavoriteDao
    abstract fun albumDao(): AlbumDao
    internal val albumRevision = java.util.concurrent.atomic.AtomicLong()
    abstract fun savedSearchDao(): SavedSearchDao
    abstract fun mediaChangeDao(): MediaChangeDao

    // Invalidate playback sessions across screens after a committed clear. Room serializes writes.
    @Volatile internal var playbackRevision = 0L

    // Favorites do not invalidate the media index or search snapshots.
    internal val favoriteRevision = java.util.concurrent.atomic.AtomicLong()

    // null disables viewport work. A single EXISTS when Room opens covers pre-existing v9
    // collections without a preferences mirror or a probe on every album/search page.
    internal val favoriteSource = MutableStateFlow(false)
    internal val favoriteWindows = MutableStateFlow<Long?>(null)
    private var favoriteWrite = 0L
    private var lastPublishedWrite = 0L

    // Take the ticket inside the serialized Room transaction, publish only after commit.
    // IO continuations can resume in a different order, including after the last deletion.
    internal fun favoriteChange(present: Boolean): () -> Unit {
        val ticket = ++favoriteWrite
        return {
            synchronized(favoriteRevision) {
                if (ticket > lastPublishedWrite) {
                    lastPublishedWrite = ticket
                    val revision = favoriteRevision.incrementAndGet()
                    favoriteWindows.value = revision.takeIf { present }
                }
            }
        }
    }

    internal val previews = MutableStateFlow<List<MediaFolder>>(emptyList())

    // Local edits can change search results without moving the MediaStore watermark.
    // This counter belongs to this database instance and never touches disk.
    internal val publishedRevision = java.util.concurrent.atomic.AtomicLong()

    companion object {
        private const val DATABASE_NAME = "media_index.db"

        @Volatile
        private var INSTANCE: MediaIndexDatabase? = null

        // Installed by explicit instrumentation before the first open. No callback in normal builds.
        internal var queryProbe: RoomDatabase.QueryCallback? = null

        // IO-only scheduling hint. Room still validates the schema, access scope and source.
        internal fun hasDatabaseFile(context: Context): Boolean =
            INSTANCE?.isOpen == true || context.getDatabasePath(DATABASE_NAME).exists()

        fun getInstance(context: Context): MediaIndexDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE?.let { return it }
                lateinit var instance: MediaIndexDatabase
                instance = Room.databaseBuilder(
                    context.applicationContext,
                    MediaIndexDatabase::class.java,
                    DATABASE_NAME
                )
                    .apply {
                        if (BuildConfig.DEBUG) queryProbe?.let { probe ->
                            setQueryCallback(probe, java.util.concurrent.Executor { it.run() })
                        }
                    }
                    .addMigrations(MIGRATION_1_2, MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5,
                        MIGRATION_5_6, MIGRATION_6_7, MIGRATION_7_8, MIGRATION_8_9, MIGRATION_9_10, MIGRATION_10_11)
                    .addCallback(object : Callback() {
                        override fun onOpen(db: SupportSQLiteDatabase) {
                            db.query(FAVORITE_PRESENT_SQL).use {
                                if (it.moveToFirst() && it.getInt(0) != 0) {
                                    instance.favoriteWindows.value = instance.favoriteRevision.get()
                                }
                            }
                        }
                    })
                    .build()
                INSTANCE = instance
                instance
            }
        }

        internal val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE virtual_albums (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL, rank INTEGER NOT NULL, createdAt INTEGER NOT NULL, updatedAt INTEGER NOT NULL
                    )
                """.trimIndent())
                db.execSQL("""
                    CREATE TABLE virtual_album_members (
                        albumId INTEGER NOT NULL, volumeName TEXT NOT NULL, sourceVersion TEXT NOT NULL,
                        mediaType TEXT NOT NULL, mediaStoreId INTEGER NOT NULL, generationAdded INTEGER NOT NULL,
                        sizeBytes INTEGER NOT NULL, dateModifiedMs INTEGER NOT NULL, addedAtMs INTEGER NOT NULL,
                        state TEXT NOT NULL, trashKey TEXT,
                        PRIMARY KEY (albumId, volumeName, sourceVersion, mediaType, mediaStoreId, generationAdded)
                    )
                """.trimIndent())
            }
        }

        internal val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE saved_searches (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        name TEXT NOT NULL, definitionVersion INTEGER NOT NULL,
                        definitionJson TEXT NOT NULL, showAsAlbum INTEGER NOT NULL,
                        rank INTEGER NOT NULL, updatedAt INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }

        internal val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE pending_media_changes (
                        operationId TEXT NOT NULL PRIMARY KEY, action TEXT NOT NULL,
                        createdAtMs INTEGER NOT NULL, requestId TEXT,
                        volumeName TEXT NOT NULL, sourceVersion TEXT NOT NULL,
                        mediaType TEXT NOT NULL, mediaStoreId INTEGER NOT NULL,
                        generationAdded INTEGER NOT NULL, sizeBytes INTEGER NOT NULL,
                        dateModifiedMs INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }

        // Derived media rows may disappear during a rebuild or permission change.
        internal val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE favorites (
                        addedAtMs INTEGER NOT NULL, state TEXT NOT NULL, trashKey TEXT,
                        volumeName TEXT NOT NULL, sourceVersion TEXT NOT NULL,
                        mediaType TEXT NOT NULL, mediaStoreId INTEGER NOT NULL,
                        generationAdded INTEGER NOT NULL, sizeBytes INTEGER NOT NULL,
                        dateModifiedMs INTEGER NOT NULL,
                        PRIMARY KEY(volumeName, sourceVersion, mediaType, mediaStoreId, generationAdded)
                    )
                """.trimIndent())
            }
        }

        internal val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE playback_history (
                        mediaStoreId INTEGER NOT NULL PRIMARY KEY, sourceVersion TEXT NOT NULL,
                        generationAdded INTEGER NOT NULL, dateModifiedMs INTEGER NOT NULL,
                        sizeBytes INTEGER NOT NULL, positionMs INTEGER NOT NULL, durationMs INTEGER NOT NULL,
                        lastPlayedAtMs INTEGER NOT NULL, completed INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }

        internal val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE folder_positions (
                        folderKey TEXT NOT NULL PRIMARY KEY, sourceVersion TEXT NOT NULL,
                        mediaType TEXT NOT NULL, mediaStoreId INTEGER NOT NULL, generationAdded INTEGER NOT NULL,
                        adapterHint INTEGER NOT NULL, offsetPx INTEGER NOT NULL, sortOrder TEXT NOT NULL,
                        groupBy TEXT NOT NULL, viewMode TEXT NOT NULL, spanCount INTEGER NOT NULL,
                        widthPx INTEGER NOT NULL, densityDpi INTEGER NOT NULL, updatedAtMs INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }

        // Personal choices must survive removal and republishing of the derived folder index.
        internal val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE folder_preferences (
                        folderKey TEXT NOT NULL PRIMARY KEY, pinned INTEGER NOT NULL,
                        hidden INTEGER NOT NULL, customRank INTEGER, coverRef TEXT
                    )
                """.trimIndent())
            }
        }

        internal val MIGRATION_3_4 = object : Migration(3, 4) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("""
                    CREATE TABLE pending_media (
                        mediaType TEXT NOT NULL, mediaStoreId INTEGER NOT NULL,
                        path TEXT NOT NULL, folderPath TEXT NOT NULL, name TEXT NOT NULL,
                        dateModifiedMs INTEGER NOT NULL, sizeBytes INTEGER NOT NULL,
                        mimeType TEXT NOT NULL, durationMs INTEGER NOT NULL,
                        width INTEGER NOT NULL, height INTEGER NOT NULL,
                        generationAdded INTEGER NOT NULL, generationModified INTEGER NOT NULL,
                        lastSeenScanId INTEGER NOT NULL, updatedAtMs INTEGER NOT NULL,
                        PRIMARY KEY(mediaType, mediaStoreId)
                    )
                """.trimIndent())
                db.execSQL("""
                    CREATE TABLE media_index_build (
                        id INTEGER NOT NULL PRIMARY KEY, version TEXT NOT NULL,
                        generation INTEGER NOT NULL, scanId INTEGER NOT NULL,
                        imageAfter INTEGER NOT NULL, videoAfter INTEGER NOT NULL,
                        itemCount INTEGER NOT NULL
                    )
                """.trimIndent())
            }
        }

        internal val MIGRATION_1_2 = object : Migration(1, 2) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_name` ON `media_items` (`name`)")
                db.execSQL("CREATE INDEX IF NOT EXISTS `index_media_items_sizeBytes` ON `media_items` (`sizeBytes`)")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_items_mediaType_dateModifiedMs` " +
                        "ON `media_items` (`mediaType`, `dateModifiedMs`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_items_mediaType_name` " +
                        "ON `media_items` (`mediaType`, `name`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_items_mediaType_sizeBytes` " +
                        "ON `media_items` (`mediaType`, `sizeBytes`)"
                )
            }
        }

        internal val MIGRATION_2_3 = object : Migration(2, 3) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_media_items_folderPath_dateModifiedMs` " +
                        "ON `media_items` (`folderPath`, `dateModifiedMs`)"
                )
            }
        }
    }
}
