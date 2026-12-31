package org.iurl.litegallery

import android.database.sqlite.SQLiteDatabase
import android.os.SystemClock
import android.util.Log
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/** Opt in with an isolated v5 FolderCoverAccessTest seed. Never modifies the device media. */
class FolderPositionDeviceTest {
    @Test
    fun upgradeAndRestoreLargeAlbum() = runBlocking {
        val run = InstrumentationRegistry.getArguments().getString("positionRun")
        assumeTrue(run != null)
        val name = "cover-access-${UUID.fromString(run)}.db"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val folder = "/storage/emulated/0/Pictures/LiteGalleryBench"
        val path = context.getDatabasePath(name)
        check(path.isFile && LocalMediaAccess.scope(context) == LocalMediaAccess.MEDIA)
        val cover = SQLiteDatabase.openDatabase(path.path, null, SQLiteDatabase.OPEN_READONLY).use { db ->
            check(db.version == 5)
            db.rawQuery("SELECT coverRef FROM folder_preferences WHERE folderKey = ?", arrayOf(folder)).use {
                check(it.moveToFirst())
                checkNotNull(it.getString(0))
            }
        }
        fun open() = Room.databaseBuilder(context, MediaIndexDatabase::class.java, name)
            .addMigrations(MediaIndexDatabase.MIGRATION_5_6, MediaIndexDatabase.MIGRATION_6_7,
                MediaIndexDatabase.MIGRATION_7_8, MediaIndexDatabase.MIGRATION_8_9,
                MediaIndexDatabase.MIGRATION_9_10, MediaIndexDatabase.MIGRATION_10_11).build()
        var db = open()
        try {
            val started = SystemClock.elapsedRealtime()
            check(db.folderPreferenceDao().preference(folder)?.coverRef == cover)
            val openMs = SystemClock.elapsedRealtime() - started
            check(db.mediaIndexDao().getMediaCount() == 100_000)
            check(db.folderPositionDao().position(folder) == null)
            val data = ArrayList<MediaItemSkeleton>(100_000)
            var final: LoadEvent.Progress? = null
            // Read once using production paging and its verified final stamp. No rescan fallback.
            check(MediaIndexRepository(context, db).streamIndexedFolder(folder) { event ->
                when (event) {
                    is LoadEvent.FirstScreen -> data.addAll(event.items)
                    is LoadEvent.Progress -> {
                        data.addAll(event.deltaItems)
                        if (event.isFinal) final = event
                    }
                    is LoadEvent.Failed -> throw event.error
                }
            })
            check(data.size == 100_000)
            val labels = FolderDisplayLabels("?", "?", "photo", "video", "other") { it.toString() }
            fun visit() = checkNotNull(FolderPositionStore(db, { true }, { LocalMediaAccess.scope(context) })
                .open(folder))
            val hits = mutableListOf<Long>()
            val misses = mutableListOf<Long>()
            val page = checkNotNull(final)
            val sorts = listOf("date_desc", "date_asc", "name_asc", "name_desc", "size_desc", "size_asc")
            val positions = db.folderPositionDao()
            for (sort in sorts) {
                for (group in FolderGroupBy.entries) {
                    val layout = FolderGridLayout(sort, group, MediaAdapter.ViewMode.GRID, 3, 720, 1040, 320)
                    val display = FolderDisplayBuilder.build(data, sort, group, labels)
                    val grid = checkNotNull(FolderPositionGrid.from(page, display, layout, filtered = false))
                    val last = if (display.isGrouped) display.displayItems.lastIndex else data.lastIndex
                    for (hint in listOf(0, last / 2, last)) {
                        val session = visit()
                        val position = if (display.isGrouped && display.displayItems[hint] is FolderDisplayItem.Header)
                            hint + 1 else hint
                        val expected = FolderScrollTarget(position, -17)
                        check(session.remember(grid, hint, last) { check(it == position); -17 })
                        check(session.flush())
                        suspend fun verify(times: MutableList<Long>) {
                            val next = visit()
                            val begin = SystemClock.elapsedRealtimeNanos()
                            val target = next.restore(grid)
                            times.add(SystemClock.elapsedRealtimeNanos() - begin)
                            check(target == expected) { "Incorrect position for $sort $group $hint" }
                            check(next.restore(grid) == null)
                        }
                        verify(hits)
                        val saved = checkNotNull(positions.position(folder))
                        positions.save(saved.copy(adapterHint = (position + 1) % (last + 1)))
                        verify(misses)
                    }
                }
            }
            check(hits.size == 90 && misses.size == 90)
            val saved = checkNotNull(positions.position(folder))
            db.close()
            db = open()
            check(db.folderPositionDao().position(folder) == saved)
            FolderPositionStore(db, { false }, { error("no media access for clearing") }).clearAll()
            check(db.folderPositionDao().position(folder) == null)
            check(db.folderPreferenceDao().preference(folder)?.coverRef == cover)
            check(db.mediaIndexDao().getMediaCount() == 100_000)
            fun summary(times: List<Long>) = times.sorted().let { sorted ->
                "medianUs=${(sorted[44] + sorted[45]) / 2000} p95Us=${sorted[85] / 1000}"
            }
            Log.i("PositionBench", "openMs=$openMs hits=90 ${summary(hits)} shifts=90 ${summary(misses)}")
        } finally {
            db.close()
        }
        check(context.deleteDatabase(name))
        Unit
    }
}
