package org.iurl.litegallery

import android.content.Context
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class MediaThumbnailsTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Test
    fun remoteThumbnailsKeepOnlyTheDecodedThumbnailOnDisk() {
        assertEquals(DiskCacheStrategy.RESOURCE, MediaThumbnails.diskCacheStrategy(isRemote = true))
        assertEquals(DiskCacheStrategy.AUTOMATIC, MediaThumbnails.diskCacheStrategy(isRemote = false))
    }

    @Test
    fun requestCarriesTheDiskCacheStrategy() {
        val glide = Glide.with(context)

        val remote = MediaThumbnails.request(glide, "smb://nas.example/photos/a.jpg", isRemote = true)
        val local = MediaThumbnails.request(glide, "/storage/emulated/0/DCIM/a.jpg", isRemote = false)

        assertEquals(DiskCacheStrategy.RESOURCE, remote.diskCacheStrategy)
        assertEquals(DiskCacheStrategy.AUTOMATIC, local.diskCacheStrategy)
    }

    @Test
    fun targetSizeIsTheLaidOutSizeMinusPadding() {
        val view = View(context).apply {
            setPadding(2, 3, 4, 5)
            layout(0, 0, 300, 330)
        }

        assertArrayEquals(intArrayOf(294, 322), MediaThumbnails.targetSize(view))
    }

    @Test
    fun targetSizeIsNullBeforeLayout() {
        assertNull(MediaThumbnails.targetSize(View(context)))
    }

    @Test
    fun boundThumbnailSizeSkipsItemsWithoutThumbnail() {
        val list = FrameLayout(context)
        // A date header (no thumbnail) comes first, like in the grouped list.
        list.addView(TextView(context).apply { layout(0, 0, 900, 60) })
        list.addView(FrameLayout(context).apply {
            addView(ImageView(context).apply {
                id = R.id.thumbnailImageView
                layout(0, 0, 357, 330)
            })
        })

        assertArrayEquals(intArrayOf(357, 330), MediaThumbnails.boundThumbnailSize(list))
    }

    @Test
    fun boundThumbnailSizeIsNullWhenNothingIsLaidOut() {
        val list = FrameLayout(context)
        list.addView(FrameLayout(context).apply {
            addView(ImageView(context).apply { id = R.id.thumbnailImageView })
        })

        assertNull(MediaThumbnails.boundThumbnailSize(list))
    }

    @Test
    fun gridPreloadsUseTheDestinationColumnAfterHeadersAndResize() {
        val photo = MediaItemSkeleton(1, "/album/a.jpg", "a.jpg", 1, 1, false)
        val rows = buildList {
            add(FolderDisplayItem.Header("a", "A", 5))
            repeat(5) { add(FolderDisplayItem.Media(photo, it)) }
            add(FolderDisplayItem.Header("b", "B", 9))
            repeat(9) { add(FolderDisplayItem.Media(photo, it + 5)) }
        }
        val grid = RecyclerView(context)
        val manager = GridLayoutManager(context, 3)
        manager.spanSizeLookup = MediaGridSpanLookup(3) { rows }
        grid.setPadding(8, 0, 8, 0)
        grid.layoutManager = manager
        grid.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun getItemCount() = rows.size
            override fun getItemViewType(position: Int) = if (rows[position] is FolderDisplayItem.Header) 0 else 1
            override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                val child = if (viewType == 0) View(context) else ImageView(context).apply {
                    id = R.id.thumbnailImageView
                    setPadding(2, 1, 2, 1)
                }
                child.layoutParams = GridLayoutManager.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 48)
                return object : RecyclerView.ViewHolder(child) {}
            }
            override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) = Unit
        }
        val glide = Glide.with(context)
        assertNull(MediaThumbnails.boundThumbnailSize(grid, 9))
        assertFalse(MediaThumbnails.gridRequest(glide, photo, grid, 9).isValidOverride)
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            grid.layoutDirection = direction
            for (width in listOf(704, 703, 720)) {
                grid.measure(View.MeasureSpec.makeMeasureSpec(width + 16, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(300, View.MeasureSpec.EXACTLY))
                grid.layout(0, 0, width + 16, 300)
                val widths = mutableSetOf<Int>()
                for (i in 7..9) {
                    val child = checkNotNull(manager.findViewByPosition(i))
                    widths.add(child.width)
                    // The off-screen third row starts in the first span at position 13.
                    assertArrayEquals(intArrayOf(child.width - 4, 46),
                        MediaThumbnails.boundThumbnailSize(grid, i + 6))
                    val request = MediaThumbnails.gridRequest(glide, photo, grid, i + 6)
                    if (width % 3 == 0) {
                        assertFalse(request.isValidOverride)
                    } else {
                        assertEquals(child.width - 4, request.overrideWidth)
                        assertEquals(46, request.overrideHeight)
                    }
                }
                assertEquals(if (width % 3 == 0) 1 else 2, widths.size)
            }
        }
    }
}
