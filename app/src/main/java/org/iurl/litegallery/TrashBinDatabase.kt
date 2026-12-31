package org.iurl.litegallery

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class TrashBinDatabase private constructor(context: Context) :
    SQLiteOpenHelper(context, DATABASE_NAME, null, DATABASE_VERSION) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE trash_records (
                trashed_uri TEXT PRIMARY KEY NOT NULL,
                original_uri TEXT,
                original_name TEXT NOT NULL,
                original_path_hint TEXT,
                trashed_at INTEGER NOT NULL,
                file_stamp TEXT,
                pending INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent()
        )
    }

    // SQLiteOpenHelper runs this migration in a transaction. Never recreate an unknown schema.
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        check(newVersion == 3)
        when (oldVersion) {
            1 -> {
                db.execSQL("ALTER TABLE trash_records RENAME TO trash_records_v1")
                onCreate(db)
                db.execSQL("""
                    INSERT INTO trash_records (trashed_uri, original_name, trashed_at)
                    SELECT path, original_name, trashed_at FROM trash_records_v1
                """.trimIndent())
                db.execSQL("DROP TABLE trash_records_v1")
            }
            2 -> {
                db.execSQL("ALTER TABLE trash_records ADD COLUMN file_stamp TEXT")
                db.execSQL("ALTER TABLE trash_records ADD COLUMN pending INTEGER NOT NULL DEFAULT 0")
            }
            else -> error("Unsupported trash database version $oldVersion")
        }
    }

    internal fun insert(record: TrashRecord) {
        val values = ContentValues().apply {
            put("trashed_uri", record.trashedUri)
            put("original_uri", record.originalUri)
            put("original_name", record.originalName)
            put("original_path_hint", record.originalPathHint)
            put("trashed_at", record.trashedAtMs)
            put("file_stamp", record.fileStamp)
            put("pending", if (record.pending) 1 else 0)
        }
        check(writableDatabase.insertOrThrow(TABLE, null, values) != -1L)
    }

    internal fun settle(record: TrashRecord, moved: Boolean) {
        check(record.pending)
        val where = "trashed_uri = ? AND pending = 1 AND file_stamp = ?"
        val args = arrayOf(record.trashedUri, checkNotNull(record.fileStamp))
        val db = writableDatabase
        val affected = if (moved) {
            db.update(TABLE, ContentValues().apply { put("pending", 0) }, where, args)
        } else {
            db.delete(TABLE, where, args)
        }
        check(affected == 1)
    }

    // Only explicit trash reads look at unresolved moves. Cold startup only queries expired rows.
    internal fun pendingMoves(): List<TrashRecord> = records("pending = 1")

    fun getAllRecords(): List<TrashRecord> = records("pending = 0")

    fun getRecordByTrashedUri(trashedUri: String): TrashRecord? =
        records("trashed_uri = ? AND pending = 0", arrayOf(trashedUri)).singleOrNull()

    private fun records(where: String, args: Array<String>? = null) =
        readableDatabase.query(TABLE, COLUMNS, where, args, null, null, null).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.record())
            }
        }

    private fun Cursor.record() = TrashRecord(
        getString(0), getString(1), getString(2), getString(3), getLong(4), getString(5), getInt(6) == 1
    )

    // Never expire a reservation or guess the identity of a legacy file from its path.
    internal fun expiredFiles(thresholdMs: Long): List<Pair<String, String>> =
        readableDatabase.query(
            TABLE, arrayOf("trashed_uri", "file_stamp"),
            "trashed_at < ? AND pending = 0 AND file_stamp IS NOT NULL",
            arrayOf(thresholdMs.toString()), null, null, null
        ).use { cursor ->
            buildList {
                while (cursor.moveToNext()) add(cursor.getString(0) to cursor.getString(1))
            }
        }

    fun removeByTrashedUris(trashedUris: Collection<String>) {
        if (trashedUris.isEmpty()) return
        val db = writableDatabase
        trashedUris.chunked(900).forEach { chunk ->
            val placeholders = chunk.joinToString(",") { "?" }
            db.delete(TABLE, "pending = 0 AND trashed_uri IN ($placeholders)", chunk.toTypedArray())
        }
    }

    data class TrashRecord(
        val trashedUri: String,
        val originalUri: String?,
        val originalName: String,
        val originalPathHint: String?,
        val trashedAtMs: Long,
        val fileStamp: String? = null,
        val pending: Boolean = false,
        // Legacy local rows can be verified only from listing to a manual action. Never persist
        // that observation as permission to expire a pre-migration file.
        val observedStamp: String? = fileStamp
    )

    companion object {
        private const val DATABASE_NAME = "trash_bin.db"
        private const val DATABASE_VERSION = 3
        private const val TABLE = "trash_records"
        private val COLUMNS = arrayOf("trashed_uri", "original_uri", "original_name", "original_path_hint",
            "trashed_at", "file_stamp", "pending")

        @Volatile
        private var INSTANCE: TrashBinDatabase? = null

        internal fun hasDatabaseFile(context: Context): Boolean =
            context.getDatabasePath(DATABASE_NAME).isFile

        fun getInstance(context: Context): TrashBinDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: TrashBinDatabase(context.applicationContext).also { INSTANCE = it }
            }
        }
    }
}
