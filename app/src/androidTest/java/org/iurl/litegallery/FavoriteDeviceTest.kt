package org.iurl.litegallery

import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.SystemClock
import android.util.Log
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/** Explicit opt-in on a dedicated benchmark emulator. */
class FavoriteDeviceTest {
    /** First open on a disposable in-place install over v7. Do not synchronize MediaStore. */
    @Test fun upgradePublishedIndex() = runBlocking<Unit> {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") &&
            InstrumentationRegistry.getArguments().getString("favoriteUpgrade") == "7")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val file = context.getDatabasePath("media_index.db")
        val previous = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY).use { old ->
            check(old.version == 7)
            old.rawQuery("""
                SELECT version, generation, syncedAtMs FROM media_sync_state
                WHERE volumeName = 'external' AND (SELECT count(*) FROM media_items) = 100000
                  AND (SELECT itemCount FROM folder_index WHERE path = ?) = 100000
            """.trimIndent(), arrayOf("/storage/emulated/0/Pictures/LiteGalleryBench")).use {
                check(it.moveToFirst())
                MediaSyncStateEntity("external", it.getString(0), it.getLong(1), it.getLong(2))
            }
        }
        val start = SystemClock.elapsedRealtime()
        val db = MediaIndexDatabase.getInstance(context)
        check(!db.favoriteDao().hasEntries())
        val elapsed = SystemClock.elapsedRealtime() - start
        check(db.openHelper.writableDatabase.version == 8)
        check(db.mediaIndexDao().getMediaCount() == 100_000)
        check(db.mediaIndexDao().getSyncState("external") == previous)
        check(db.mediaIndexDao().getFolders().single().itemCount == 100_000)
        check(FavoriteRepository.create(context).page()?.items?.isEmpty() == true)
        Log.i("FavoriteBench", "upgradeOpenMs=$elapsed rows=100000")
    }

    @Test fun verifyAndMeasure() = runBlocking {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") &&
            InstrumentationRegistry.getArguments().getString("favoriteImages") == "100000")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(LocalMediaAccess.scope(context).fullLibrary)
        val name = "favorite-${UUID.randomUUID()}.db"
        val db = Room.databaseBuilder(context, MediaIndexDatabase::class.java, name).build()
        try {
            val library = MediaIndexRepository(context, db)
            val folder = library.getFolders().single()
            check(folder.path == "/storage/emulated/0/Pictures/LiteGalleryBench" && folder.imageCount == 100_000)
            check(db.mediaIndexDao().getMediaCount() == 100_000 && !db.favoriteDao().hasEntries())
            val repo = FavoriteRepository(db, library::readMediaStoreCheckpoint) {
                MediaRefResolver.resolveFile(context.contentResolver, it)
            }
            val raw = db.openHelper.writableDatabase
            fun plan(name: String, sql: String) {
                val steps = mutableListOf<String>()
                raw.query("EXPLAIN QUERY PLAN $sql").use { cursor ->
                    while (cursor.moveToNext()) steps.add(cursor.getString(3))
                }
                Log.i("FavoriteBench", "$name plan=$steps")
                check(steps.size >= 2 && steps.all { "SEARCH" in it && "INDEX" in it })
            }
            plan("page", FAVORITE_PAGE_SQL)
            plan("visible", FAVORITE_VISIBLE_SQL.replace(":paths", List(48) { "?" }.joinToString()))
            val window = db.mediaIndexDao().skeletonPage(folder.path, Long.MAX_VALUE, 0, 48)
            check(window.size == 48)
            val target = checkNotNull(repo.selection(window.first()))
            check(!target.selected)
            repeat(2) {
                check(repo.set(target, true, 1000))
                check(repo.selection(target.item)?.selected == true)
                check(repo.set(target, false, 2000))
            }
            val writes = mutableListOf<Long>()
            repeat(20) { i ->
                val start = SystemClock.elapsedRealtimeNanos()
                check(repo.set(target, i % 2 == 0, 3000L + i))
                writes.add(SystemClock.elapsedRealtimeNanos() - start)
            }
            check(!db.favoriteDao().hasEntries())
            Log.i("FavoriteBench", "writes ${summary(writes)}")
            for (n in listOf(0, 100, 10_000, 100_000)) {
                // Test-only seed. Individual writes above exercise live MediaStore resolution.
                raw.execSQL("DELETE FROM favorites")
                raw.execSQL("""
                    INSERT INTO favorites (volumeName, sourceVersion, mediaType, mediaStoreId, generationAdded,
                                           sizeBytes, dateModifiedMs, addedAtMs, state, trashKey)
                    SELECT 'external_primary', ?, mediaType, mediaStoreId, generationAdded,
                           sizeBytes, dateModifiedMs, 1000, 'active', NULL FROM media_items
                    ORDER BY dateModifiedMs DESC, mediaStoreId ASC LIMIT ?
                """.trimIndent(), arrayOf(target.identity.sourceVersion, n))
                val pages = mutableListOf<Long>()
                val visible = mutableListOf<Long>()
                repeat(23) { round ->
                    val start = SystemClock.elapsedRealtimeNanos()
                    val page = checkNotNull(repo.page())
                    val split = SystemClock.elapsedRealtimeNanos()
                    val matches = checkNotNull(repo.visible(window))
                    val end = SystemClock.elapsedRealtimeNanos()
                    check(page.items.size == minOf(n, FavoriteRepository.FIRST_PAGE))
                    check(matches.size == minOf(n, window.size))
                    if (round >= 3) {
                        pages.add(split - start)
                        visible.add(end - split)
                    }
                }
                var count = 0
                var lastId = 0L
                var cursor: FavoriteRepository.Cursor? = null
                val start = SystemClock.elapsedRealtime()
                do {
                    val page = checkNotNull(repo.page(cursor))
                    for (item in page.items) {
                        check(!item.isVideo && item.id > lastId)
                        lastId = item.id
                        count++
                    }
                    cursor = page.next
                } while (cursor != null)
                check(count == n)
                Log.i("FavoriteBench", "count=$count totalMs=${SystemClock.elapsedRealtime() - start} " +
                    "page ${summary(pages)} visible ${summary(visible)}")
            }
        } finally {
            db.close()
            check(context.deleteDatabase(name))
        }
    }

    private fun summary(values: List<Long>): String {
        val sorted = values.sorted()
        check(sorted.size == 20)
        return "medianUs=${(sorted[9] + sorted[10]) / 2000} p95Us=${sorted[18] / 1000}"
    }
}
