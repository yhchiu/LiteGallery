package org.iurl.litegallery

import android.app.Activity
import android.view.View
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast
import java.text.NumberFormat

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class HomeQuickFilterTest {
    private val activity = Robolectric.buildActivity(Activity::class.java).setup().get().apply {
        setTheme(R.style.Theme_LiteGallery_Pack_FirstLight_NoActionBar)
    }
    private val parent = RecyclerView(activity).apply { layoutManager = GridLayoutManager(activity, 2) }
    private val media = mutableListOf<MediaTypeFilter>()
    private var folderClicks = 0
    private var sortClicks = 0
    private var manageClicks = 0
    private var sizeClicks = 0
    private val adapter = HomeOverviewAdapter({ sortClicks++ }, { media.add(it) }, { folderClicks++ }, { manageClicks++ }, { sizeClicks++ })
    private val holder = adapter.onCreateViewHolder(parent, HomeOverviewAdapter.HEADER_VIEW_TYPE)
    private val photos = view(R.id.openPhotos)
    private val videos = view(R.id.openVideos)
    private val folders = view(R.id.searchFolders)
    private val full = OverviewStats(100_160, 100_000, 160, 2, 1024L)

    private fun view(id: Int): View = holder.itemView.findViewById(id)
    private fun text(id: Int) = holder.itemView.findViewById<TextView>(id).text.toString()
    private fun show(stats: OverviewStats?) {
        adapter.submitStats(stats)
        adapter.onBindViewHolder(holder, 0)
    }

    @Test
    fun managementReplacesSortOnlyWhileAllFoldersAreHiddenOrUnavailable() {
        for (reason in listOf(R.string.folder_all_hidden, R.string.folder_hidden_unavailable)) {
            adapter.submitFolderNotice(reason)
            show(full)
            assertEquals(activity.getString(reason), text(R.id.folderSectionTitle))
            assertEquals(activity.getString(R.string.folder_manage_hidden), view(R.id.sortLabel).contentDescription)
            view(R.id.sortLabel).performClick()
            photos.performClick()
        }
        assertEquals(2, manageClicks)
        assertEquals(0, sortClicks)
        assertEquals(listOf(MediaTypeFilter.IMAGES, MediaTypeFilter.IMAGES), media)
        adapter.submitFolderNotice(0)
        show(full)
        assertEquals(activity.getString(R.string.home_section_folders), text(R.id.folderSectionTitle))
        view(R.id.sortLabel).performClick()
        assertEquals(1, sortClicks)
    }

    @Test
    fun indexingAndInvalidatedCardsCannotLaunch() {
        show(null)
        for (id in listOf(R.id.overviewTotal, R.id.statPhotos, R.id.statVideos, R.id.statFolders, R.id.statSize)) {
            assertEquals("…", text(id))
        }
        for (action in listOf(photos, videos, folders, view(R.id.openLargeFiles))) {
            assertFalse(action.isEnabled)
            action.performClick()
        }
        show(full)
        adapter.submitStats(null) // A grant changed just before the next layout.
        photos.performClick()
        videos.performClick()
        folders.performClick()
        view(R.id.openLargeFiles).performClick()
        assertEquals(0, sizeClicks)
        assertTrue(media.isEmpty())
        assertEquals(0, folderClicks)
    }

    @Test
    fun onlyLocalCategoriesAreActionsAndEachHasOneAccessibleTarget() {
        show(full)
        for (action in listOf(photos, videos, folders, view(R.id.openLargeFiles))) {
            assertTrue(action.isEnabled && action.isFocusable && action.isClickable)
            assertNotNull(action.background)
            assertTrue(action.minimumHeight >= 48 * activity.resources.displayMetrics.density)
            action.performClick()
        }
        assertEquals(listOf(MediaTypeFilter.IMAGES, MediaTypeFilter.VIDEOS), media)
        assertEquals(1, folderClicks)
        val count = NumberFormat.getNumberInstance().format(100_000)
        assertEquals(activity.getString(R.string.home_browse_photos, count), photos.contentDescription)
        assertEquals(activity.getString(R.string.home_browse_videos, text(R.id.statVideos)), videos.contentDescription)
        assertEquals(activity.getString(R.string.home_search_folders, text(R.id.statFolders)), folders.contentDescription)
        assertFalse(view(R.id.overviewTotal).isClickable)
        assertEquals(1, sizeClicks)
        view(R.id.sortLabel).performClick()
        assertEquals(1, sortClicks)
    }

    @Test
    fun emptyAndMissingAccessExplainWhyWithoutSearching() {
        show(OverviewStats(0, 0, 0, 0, 0L))
        assertEquals(NumberFormat.getNumberInstance().format(0), text(R.id.statVideos))
        photos.performClick()
        assertEquals(activity.getString(R.string.home_no_photos), ShadowToast.getTextOfLatestToast())
        videos.performClick()
        assertEquals(activity.getString(R.string.home_no_videos), ShadowToast.getTextOfLatestToast())
        folders.performClick()
        assertEquals(activity.getString(R.string.home_no_folders), ShadowToast.getTextOfLatestToast())
        show(OverviewStats(1, 1, null, 1, 1024L))
        assertEquals("—", text(R.id.statVideos))
        videos.performClick()
        assertEquals(activity.getString(R.string.home_videos_not_granted), ShadowToast.getTextOfLatestToast())
        show(OverviewStats(1, null, 1, 1, 1024L))
        assertEquals("—", text(R.id.statPhotos))
        photos.performClick()
        assertEquals(activity.getString(R.string.home_photos_not_granted), ShadowToast.getTextOfLatestToast())
        assertTrue(media.isEmpty())
        assertEquals(0, folderClicks)
    }
}
