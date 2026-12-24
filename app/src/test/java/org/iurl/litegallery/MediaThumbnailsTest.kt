package org.iurl.litegallery

import android.content.Context
import android.view.View
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.test.core.app.ApplicationProvider
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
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
}
