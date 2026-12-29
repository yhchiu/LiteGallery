package org.iurl.litegallery

import android.content.Intent
import android.net.Uri
import android.os.SystemClock
import android.provider.MediaStore
import android.view.View
import android.widget.TextView
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.ConcatAdapter
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso
import androidx.test.espresso.assertion.ViewAssertions.doesNotExist
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isDisplayed
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.text.NumberFormat

/**
 * Opt in on a dedicated device with -e accessCase IMAGES|VIDEOS|LIMITED|NONE|MEDIA|ALL_FILES.
 * Use -e checkPins true or -e checkHidden true to verify the grid after a grant change.
 * The caller selects the grant before launch. Never changes permissions or removes files.
 */
class MediaAccessRegressionTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val images = MediaStore.Images.Media.EXTERNAL_CONTENT_URI
    private val videos = MediaStore.Video.Media.EXTERNAL_CONTENT_URI

    private fun count(uri: Uri): Int =
        checkNotNull(context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID),
            null, null, null)).use { it.count }

    private fun ids(uri: Uri): Set<Long> =
        checkNotNull(context.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID),
            null, null, null)).use { rows ->
            buildSet { while (rows.moveToNext()) add(rows.getLong(0)) }
        }

    private fun <T : android.app.Activity> await(
        scenario: ActivityScenario<T>, label: String, condition: (T) -> Boolean
    ) {
        val until = SystemClock.elapsedRealtime() + 150_000
        do {
            var done = false
            scenario.onActivity { done = condition(it) }
            if (done) return
            SystemClock.sleep(80)
        } while (SystemClock.elapsedRealtime() < until)
        error("Timeout for $label")
    }

    @Test
    fun currentGrantControlsHomeAndPublishedRows() {
        val requested = args.getString("accessCase")
        assumeTrue(requested != null)
        val scope = LocalMediaAccess.scope(context)
        check(scope.name == requested) { "Expected $requested, received $scope" }
        val scanner = MediaScanner(context)
        val dao = MediaIndexDatabase.getInstance(context).mediaIndexDao()
        if (!scope.fullLibrary) {
            runBlocking {
                check(scanner.getCachedMediaFolders().isEmpty())
                check(scanner.getCachedMediaInFolder("/storage/emulated/0/Pictures/LiteGalleryBench").isEmpty())
            }
        }
        if (scope == LocalMediaAccess.NONE) return

        val photos = count(images)
        val clips = count(videos)
        when (scope) {
            LocalMediaAccess.IMAGES -> check(photos > 0 && clips == 0)
            LocalMediaAccess.VIDEOS -> check(photos == 0 && clips > 0)
            LocalMediaAccess.MEDIA, LocalMediaAccess.ALL_FILES -> check(photos > 0 && clips > 0)
            else -> Unit
        }
        val total = photos + clips
        args.getString("expectedRows")?.toIntOrNull()?.let { check(total == it) }
        val database = MediaIndexDatabase.getInstance(context)
        val hidden = if (args.getString("checkHidden") == "true") runBlocking {
            HomeFolderRules.from(database.folderPreferenceDao().homeChoices()).hidden.also { check(it.isNotEmpty()) }
        } else emptySet()
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            val format = NumberFormat.getNumberInstance()
            val photoText = if (scope == LocalMediaAccess.VIDEOS) "—" else format.format(photos)
            val videoText = if (scope == LocalMediaAccess.IMAGES) "—" else format.format(clips)
            var sawHiddenPreview = false
            await(scenario, "home counts") { home ->
                if (hidden.isNotEmpty()) {
                    val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
                    val rows = (grid.adapter as ConcatAdapter).adapters.filterIsInstance<FolderAdapter>().single()
                    check(rows.currentList.none { it.path in hidden })
                    if (database.previews.value.any { it.path in hidden }) sawHiddenPreview = true
                }
                val progress = home.findViewById<View>(R.id.progressBar)
                if (progress.isShown) return@await false
                if (total == 0 && home.findViewById<View>(R.id.emptyView).isShown) return@await true
                val photoCount = home.findViewById<TextView>(R.id.statPhotos) ?: return@await false
                val videoCount = home.findViewById<TextView>(R.id.statVideos) ?: return@await false
                photoCount.isShown && photoCount.text == photoText && videoCount.text == videoText
            }
            if (args.getString("requireHiddenPreview") == "true") check(sawHiddenPreview)
            if (args.getString("checkPins") == "true" || hidden.isNotEmpty()) {
                val (authorized, rules) = runBlocking {
                    val preferences = MediaIndexDatabase.getInstance(context).folderPreferenceDao()
                    dao.getFolders().map { it.path }.toSet() to HomeFolderRules.from(preferences.homeChoices())
                }
                if (args.getString("checkPins") == "true") check(rules.pinned.isNotEmpty())
                if (hidden.isNotEmpty()) check(hidden == rules.hidden)
                val paths = authorized - rules.hidden
                val pins = rules.pinned
                await(scenario, "authorized visible folders and their pins") { home ->
                    val grid = home.findViewById<RecyclerView>(R.id.recyclerView)
                    val adapter = (grid.adapter as ConcatAdapter).adapters.filterIsInstance<FolderAdapter>().single()
                    val local = adapter.currentList.filterNot { MediaSourceRegistry.isManaged(it.path) }
                    local.map { it.path }.toSet() == paths && local.none { it.indexing } &&
                        local.all { it.pinned == (it.path in pins) } &&
                        local.takeWhile { it.pinned }.size == pins.intersect(paths).size
                }
                if (hidden.any { it in authorized }) {
                    scenario.onActivity { home ->
                        check(home.findViewById<Toolbar>(R.id.toolbar).menu.performIdentifierAction(R.id.action_manage_hidden, 0))
                    }
                    for (path in hidden) {
                        val row = Espresso.onView(withText(path)).inRoot(isDialog())
                        if (path in authorized) row.check(matches(isDisplayed())) else row.check(doesNotExist())
                    }
                    Espresso.pressBack()
                }
            }
            runBlocking {
                check(dao.getMediaCount() == total)
                val folders = dao.getFolders()
                check(folders.sumOf { it.imageCount } == photos)
                check(folders.sumOf { it.videoCount } == clips)
                if (total <= 32) {
                    check(dao.getMediaIdsByType(MEDIA_INDEX_TYPE_IMAGE).toSet() == ids(images))
                    check(dao.getMediaIdsByType(MEDIA_INDEX_TYPE_VIDEO).toSet() == ids(videos))
                }
                for (folder in folders.take(4)) {
                    val row = dao.skeletonPage(folder.path, Long.MAX_VALUE, 0, 1).single()
                    if (!row.path.startsWith('/')) continue
                    val ref = checkNotNull(MediaRefResolver.resolveFile(context.contentResolver, row.toMediaItem()))
                    check(ref.id == row.id && ref.isVideo == row.isVideo)
                    checkNotNull(context.contentResolver.openFileDescriptor(ref.uri, "r")).close()
                }
            }
        }
        if (total > 32) return
        // With a small selection compare the actual rendered results, not only totals.
        for ((type, collection) in listOf(MediaTypeFilter.IMAGES to images, MediaTypeFilter.VIDEOS to videos)) {
            val expected = ids(collection)
            val intent = GlobalSearchResultsActivity.createIntent(context, "", type, null, null, total)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            ActivityScenario.launch<GlobalSearchResultsActivity>(intent).use { scenario ->
                await(scenario, "selected results") { activity ->
                    val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                    if (expected.isEmpty()) {
                        val empty = activity.findViewById<TextView>(R.id.folderEmptyTextView)
                        empty.isShown && empty.text == activity.getString(R.string.search_no_media)
                    } else {
                        val adapter = grid.adapter as? MediaAdapter ?: return@await false
                        grid.isShown && adapter.itemCount == expected.size &&
                            adapter.currentList.all { it.id in expected && it.isVideo == (collection == videos) }
                    }
                }
            }
        }
    }
}
