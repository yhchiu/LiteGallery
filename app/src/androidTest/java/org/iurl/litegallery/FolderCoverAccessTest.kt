package org.iurl.litegallery

import android.os.Build
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/** Caller changes grants across processes on a disposable 100k photo fixture. No media writes. */
class FolderCoverAccessTest {
    @Test
    fun revalidateAgainstCurrentGrant() = runBlocking {
        val args = InstrumentationRegistry.getArguments()
        val mode = args.getString("coverAccess")
        assumeTrue(Build.VERSION.SDK_INT >= 34 && mode != null)
        val run = UUID.fromString(checkNotNull(args.getString("coverRun")))
        val name = "cover-access-$run.db"
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val start = mode == "seed" || mode == "pickA"
        val finish = mode == "restore" || mode == "returnA"
        val expected = when (mode) {
            "seed", "restore" -> "MEDIA"
            "pickA", "pickB", "returnA" -> "LIMITED"
            "LIMITED", "NONE", "VIDEOS", "IMAGES" -> mode
            else -> error("Unexpected mode")
        }
        val scope = LocalMediaAccess.scope(context)
        check(scope.name == expected) { "Expected $expected, received $scope" }
        val db = Room.databaseBuilder(context, MediaIndexDatabase::class.java, name).build()
        try {
            val folder = MediaFolder("LiteGalleryBench", "/storage/emulated/0/Pictures/LiteGalleryBench", 100_000)
            val store = FolderCoverStore(context, db)
            val repository = MediaIndexRepository(context, db)
            suspend fun current() = store.resolve(listOf(folder))[folder.path]
            suspend fun saved() = db.folderPreferenceDao().preference(folder.path)?.coverRef
            val before = saved()
            if (start) {
                check(before == null)
            } else {
                checkNotNull(before)
                check(current() == null) { "Previous grant still active before index refresh" }
            }
            if (scope == LocalMediaAccess.NONE) {
                check(saved() == before)
                return@runBlocking
            }
            val actual = repository.getFolders().singleOrNull { it.path == folder.path }
            if (mode == "LIMITED" || mode == "VIDEOS") {
                // The fixture uses an empty partial selection and no app-owned media.
                check(actual == null && current() == null)
            } else {
                val count = if (scope == LocalMediaAccess.LIMITED) 1 else folder.itemCount
                check(checkNotNull(actual).itemCount == count)
                val image = db.mediaIndexDao().skeletonPage(folder.path, Long.MAX_VALUE, 0, 1).single()
                if (start) check(store.select(actual, image))
                val ref = checkNotNull(FolderCoverRef.decode(checkNotNull(saved())))
                if (mode == "pickB") {
                    check(ref.id != image.id && current() == null)
                } else {
                    check(ref.id == image.id && current() == image.path)
                }
            }
            if (!start) check(saved() == before)
        } finally {
            db.close()
            if (finish) context.deleteDatabase(name)
        }
    }
}
