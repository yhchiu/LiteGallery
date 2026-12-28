package org.iurl.litegallery

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.net.Uri
import android.os.Build
import android.os.Process
import android.os.SystemClock
import android.provider.MediaStore
import android.util.Log
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.util.concurrent.FutureTask

/**
 * Disposable Android 14 fixture only. The operator chooses the new grant or changes the
 * test volume while the screen is paused. No silent grants, media writes or volume changes.
 */
class MediaSourceTransitionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val args = InstrumentationRegistry.getArguments()
    private val context = instrumentation.targetContext
    private val resolver = context.contentResolver
    private val monitor get() = ActivityLifecycleMonitorRegistry.getInstance()
    private val screen = args.getString("accessScreen")
    private val selectedFolder get() = args.getString("accessFolder", "primary")
    private val primary = MediaStore.VOLUME_EXTERNAL_PRIMARY

    private data class Photo(val id: Long, val path: String, val volume: String, val color: Int) {
        val folder get() = File(path).parent!!
    }

    private fun <T> main(block: () -> T): T {
        val call = FutureTask { block() }
        instrumentation.runOnMainSync(call)
        return call.get()
    }

    private fun until(label: String, timeout: Long = 20_000, ready: () -> Boolean) {
        val start = SystemClock.elapsedRealtime()
        while (!ready()) {
            check(SystemClock.elapsedRealtime() - start < timeout) { "Timeout at $label" }
            SystemClock.sleep(60)
        }
    }

    private fun pixel(bitmap: Bitmap): Int {
        val copy = if (bitmap.config == Bitmap.Config.HARDWARE) checkNotNull(bitmap.copy(Bitmap.Config.ARGB_8888, false)) else bitmap
        val rgb = copy.getPixel(copy.width / 2, copy.height / 2) and 0xffffff
        if (copy !== bitmap) copy.recycle()
        return rgb and 0xf0f0f0
    }

    private fun decode(uri: Uri) = resolver.openInputStream(uri)!!.use {
        val bitmap = checkNotNull(BitmapFactory.decodeStream(it))
        pixel(bitmap).also { bitmap.recycle() }
    }

    private fun photos(): List<Photo> {
        val columns = arrayOf("_id", "_data", "volume_name", "width", "height")
        return resolver.query(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, columns, null, null, null)!!.use { cursor ->
            check(cursor.count <= 24) { "Use the small isolated fixture" }
            buildList {
                while (cursor.moveToNext()) {
                    val id = cursor.getLong(0)
                    val path = cursor.getString(1)
                    val volume = cursor.getString(2)
                    check("/Pictures/LiteAccess/LG_fixture_" in path && cursor.getInt(3) == 96 && cursor.getInt(4) == 96)
                    val uri = Uri.withAppendedPath(MediaStore.Images.Media.getContentUri(volume), id.toString())
                    add(Photo(id, path, volume, decode(uri)))
                }
            }
        }
    }

    private fun verifyRows(expected: List<Photo>) = runBlocking {
        val dao = MediaIndexDatabase.getInstance(context).mediaIndexDao()
        val folders = dao.getFolders()
        check(dao.getMediaCount() == expected.size && folders.map { it.path }.toSet() == expected.map { it.folder }.toSet())
        for (folder in folders) {
            val rows = dao.getMediaInFolder(folder.path)
            check(folder.itemCount == rows.size && rows.size == expected.count { it.folder == folder.path })
            check(rows.any { it.path == folder.thumbnail })
            for (row in rows) {
                val photo = expected.single { it.id == row.mediaStoreId && it.path == row.path }
                val ref = checkNotNull(MediaRefResolver.resolveFile(resolver, row.toMediaItem()))
                check(ref.volume == photo.volume && ref.id == photo.id)
                check(decode(ref.uri) == photo.color)
                check(decode(row.toMediaItemSkeleton().thumbnailModel() as Uri) == photo.color)
            }
        }
    }

    private fun top() = monitor.getActivitiesInStage(Stage.RESUMED).singleOrNull()

    private fun Activity.grid() = findViewById<RecyclerView>(R.id.recyclerView)

    private fun paths(activity: Activity): List<String> {
        val grid = activity.grid() ?: return emptyList()
        if (!grid.isShown) return emptyList()
        return when (val adapter = grid.adapter) {
            is MediaAdapter -> adapter.currentList.map { it.path }
            is GroupedMediaAdapter -> adapter.currentList.filterIsInstance<FolderDisplayItem.Media>().map { it.skeleton.path }
            is ConcatAdapter -> adapter.adapters.filterIsInstance<FolderAdapter>().single().currentList
                .filter { !MediaSourceRegistry.isManaged(it.path) }.mapNotNull { it.thumbnail }
            else -> emptyList()
        }
    }

    private fun firstPhoto(grid: RecyclerView): View? {
        val adapter = grid.adapter
        val index = if (adapter is GroupedMediaAdapter) adapter.currentList.indexOfFirst { it is FolderDisplayItem.Media } else 0
        return grid.findViewHolderForAdapterPosition(index)?.itemView
    }

    private fun loaded(activity: Activity, photos: List<Photo>, folder: String): Boolean {
        if (top() !== activity || activity.findViewById<View>(R.id.progressBar)?.isShown == true) return false
        val grid = activity.grid()
        val visible = paths(activity)
        if (activity is MainActivity) {
            if (photos.isEmpty() && activity.findViewById<View>(R.id.emptyView).isShown) return true
            val count = activity.findViewById<TextView>(R.id.statPhotos) ?: return false
            val folders = photos.groupBy { it.folder }
            return count.text.toString() == photos.size.toString() && visible.size == folders.size &&
                folders.values.all { group -> group.any { it.path in visible } }
        }
        val expected = if (activity is FolderViewActivity) photos.filter { it.folder == folder } else photos
        if (expected.isEmpty()) return visible.isEmpty() && activity.findViewById<View>(R.id.folderEmptyTextView).isShown
        if (visible.toSet() != expected.map { it.path }.toSet() || visible.size != expected.size) return false
        val first = firstPhoto(grid) ?: return false
        val image = first.findViewById<ImageView>(R.id.thumbnailImageView)
        val bitmap = (image.drawable as? BitmapDrawable)?.bitmap ?: return false
        return pixel(bitmap) == expected.single { it.path == visible.first() }.color
    }

    @Test
    fun sameProcessSwitch() {
        assumeTrue(Build.VERSION.SDK_INT >= 34 && screen in listOf("home", "search", "folder", "viewer"))
        val before = photos()
        val pid = Process.myPid()
        val startScope = LocalMediaAccess.scope(context)
        val folder = before.firstOrNull { (it.volume == primary) == (selectedFolder == "primary") }?.folder.orEmpty()
        val intent = when (screen) {
            "home" -> Intent(context, MainActivity::class.java)
            "search" -> GlobalSearchResultsActivity.createIntent(context, "", MediaTypeFilter.IMAGES, null, null, before.size)
            else -> Intent(context, FolderViewActivity::class.java).apply {
                check(folder.isNotEmpty())
                putExtra(FolderViewActivity.EXTRA_FOLDER_PATH, folder)
                putExtra(FolderViewActivity.EXTRA_FOLDER_NAME, "LiteAccess")
            }
        }.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val inFlight = screen == "search" && args.getString("pausePage") == "true"
        val pausedPage = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        val cancelled = CompletableDeferred<Unit>()
        if (inFlight) {
            check(before.size >= 2 && startScope == LocalMediaAccess.LIMITED)
            MediaIndexRepository.singleRowFirstPageForTest = true
            MediaIndexRepository.afterFirstSearchPageForTest = {
                MediaIndexRepository.singleRowFirstPageForTest = false
                MediaIndexRepository.afterFirstSearchPageForTest = null
                pausedPage.complete(Unit)
                try {
                    release.await()
                } catch (e: CancellationException) {
                    cancelled.complete(Unit)
                    throw e
                }
            }
        }
        var launched: Activity? = null
        try {
            val activity = instrumentation.startActivitySync(intent)
            launched = activity
            until("initial $screen") { main {
                if (inFlight) pausedPage.isCompleted && paths(activity).size == 1
                else loaded(activity, before, folder)
            } }
            if (screen == "home" || screen == "search") verifyRows(before)
            val owner = if (screen == "viewer") {
                main { check(firstPhoto(activity.grid())!!.performClick()) }
                until("viewer image") { main {
                    val viewer = top() as? MediaViewerActivity ?: return@main false
                    val pager = viewer.findViewById<ViewPager2>(R.id.viewPager)
                    val photo = (pager.getChildAt(0) as RecyclerView).findViewHolderForAdapterPosition(pager.currentItem)
                        ?.itemView?.findViewById<ImageView>(R.id.photoImageView)
                    val image = (photo?.drawable as? BitmapDrawable)?.bitmap ?: return@main false
                    pixel(image) == before.single { it.path == viewer.intent.getStringExtra(MediaViewerActivity.EXTRA_MEDIA_PATH) }.color
                } }
                main { checkNotNull(top()) }
            } else activity
            val targetCount = args.getString("nextCount")?.toIntOrNull() ?: return
            var paused = false
            var resumed = false
            val drawn = mutableSetOf<String>()
            val callback = ActivityLifecycleCallback { changed, stage ->
                if (changed === owner && stage == Stage.PAUSED) paused = true
                if (changed === activity && paused && stage == Stage.RESUMED) resumed = true
            }
            try {
                main {
                    monitor.addLifecycleCallback(callback)
                    activity.window.decorView.viewTreeObserver.addOnPreDrawListener {
                        if (resumed) drawn.addAll(paths(activity))
                        true
                    }
                    Log.i("SourceCheck", "ready pid=$pid count=${before.size} scope=$startScope")
                    if (args.getString("requestPicker") == "true") {
                        owner.requestPermissions(arrayOf(Manifest.permission.READ_MEDIA_IMAGES,
                            Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED), 812)
                    }
                }
                until("resume after changing source", 100_000) { main { resumed } }
                val after = photos()
                val overlap = after.count { it in before }
                val endScope = LocalMediaAccess.scope(context)
                Log.i("SourceCheck", "resumed pid=${Process.myPid()} count=${after.size} overlap=$overlap scope=$endScope")
                check(Process.myPid() == pid && after.size == targetCount)
                args.getString("overlap")?.toIntOrNull()?.let { check(it == overlap) }
                until("updated $screen") { main { loaded(activity, after, folder) } }
                if (inFlight) check(cancelled.isCompleted)
                if (screen == "home" || screen == "search") verifyRows(after)
                main {
                    if (screen == "viewer") check(owner.isFinishing || owner.isDestroyed)
                    check(drawn.all { path -> after.any { it.path == path } }) { "Previous source at pre-draw" }
                }
                Log.i("SourceCheck", "verified=1")
            } finally {
                main { monitor.removeLifecycleCallback(callback) }
            }
        } finally {
            MediaIndexRepository.singleRowFirstPageForTest = false
            MediaIndexRepository.afterFirstSearchPageForTest = null
            release.complete(Unit)
            main {
                top()?.takeIf { it is MediaViewerActivity }?.finish()
                launched?.finish()
            }
        }
    }
}
