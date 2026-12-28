package org.iurl.litegallery

import android.app.Activity
import android.graphics.Outline
import android.graphics.drawable.GradientDrawable
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.imageview.ShapeableImageView
import org.iurl.litegallery.databinding.ItemMediaBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GridThumbnailViewTest {
    @Test
    fun outlineMatchesPackAndCustomCornersWithoutForcingALayer() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        fun checkRadius(theme: Int, dp: Int, overlay: Int? = null) {
            val context = ContextThemeWrapper(activity, theme)
            if (overlay != null) context.theme.applyStyle(overlay, true)
            val image = ItemMediaBinding.inflate(LayoutInflater.from(context)).thumbnailImageView
            image.layout(0, 0, 192, 240)
            assertEquals(View.LAYER_TYPE_NONE, image.layerType)
            assertEquals(dp > 0, image.clipToOutline)
            if (dp > 0) {
                val outline = Outline()
                image.outlineProvider.getOutline(image, outline)
                assertEquals(dp * context.resources.displayMetrics.density, outline.radius, 0.01f)
            }
        }
        checkRadius(R.style.Theme_LiteGallery_Pack_FirstLight_NoActionBar, 14)
        checkRadius(R.style.Theme_LiteGallery_Pack_WarmPaper_NoActionBar, 12)
        checkRadius(R.style.Theme_LiteGallery_Pack_Editorial_NoActionBar, 4)
        checkRadius(R.style.Theme_LiteGallery_Pack_Monolith_NoActionBar, 4)
        checkRadius(R.style.Theme_LiteGallery_Pack_Prism_NoActionBar, 16)
        checkRadius(R.style.Theme_LiteGallery_Pack_Brutalist_NoActionBar, 0)
        val custom = R.style.Theme_LiteGallery_Pack_Custom_NoActionBar
        checkRadius(custom, 12)
        checkRadius(custom, 0, R.style.ThemeOverlay_Custom_Corner_None)
        checkRadius(custom, 4, R.style.ThemeOverlay_Custom_Corner_Small)
        checkRadius(custom, 12, R.style.ThemeOverlay_Custom_Corner_Medium)
        checkRadius(custom, 18, R.style.ThemeOverlay_Custom_Corner_Large)
    }

    @Test
    fun thumbnailAndOverlaysKeepTheirBoundsInBothDirections() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_LiteGallery_Pack_FirstLight_NoActionBar)
        val parent = RecyclerView(activity).apply { layoutManager = GridLayoutManager(activity, 3) }
        val binding = ItemMediaBinding.inflate(activity.layoutInflater, parent, false)
        binding.playIcon.visibility = View.VISIBLE
        binding.durationTextView.apply {
            text = "1:05"
            visibility = View.VISIBLE
        }
        binding.sourceBadgeTextView.apply {
            text = "DCIM"
            visibility = View.VISIBLE
        }
        val width = (100 * activity.resources.displayMetrics.density).toInt()
        val height = (120 * activity.resources.displayMetrics.density).toInt()
        for (direction in listOf(View.LAYOUT_DIRECTION_LTR, View.LAYOUT_DIRECTION_RTL)) {
            val root = binding.root
            root.layoutDirection = direction
            root.measure(
                View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY)
            )
            root.layout(0, 0, width, height)
            val size = checkNotNull(MediaThumbnails.targetSize(binding.thumbnailImageView))
            assertEquals(width, size[0])
            assertEquals(height, size[1])
            assertEquals(width / 2, binding.playIcon.left + binding.playIcon.width / 2)
            assertEquals(height / 2, binding.playIcon.top + binding.playIcon.height / 2)
            assertTrue(binding.sourceBadgeTextView.top < binding.playIcon.top)
            assertTrue(binding.durationTextView.bottom > binding.playIcon.bottom)
            val badgeAtLeft = binding.sourceBadgeTextView.left < binding.durationTextView.left
            assertEquals(direction == View.LAYOUT_DIRECTION_LTR, badgeAtLeft)
        }
    }

    @Test
    fun groupedPhotosSkipMetadataUnlessDetailedAndStillReuseVideoHolders() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_LiteGallery_Pack_FirstLight_NoActionBar)
        val parent = RecyclerView(activity).apply { layoutManager = GridLayoutManager(activity, 3) }
        val video = MediaItemSkeleton(41L, "/a/clip.mp4", "clip.mp4", 120L, 100L, true)
        val photo = MediaItemSkeleton(42L, "/b/photo.jpg", "photo.jpg", 150L, 120L, false)
        val adapter = GroupedMediaAdapter({ _, _ -> })
        adapter.submitList(listOf(FolderDisplayItem.Media(video, 0), FolderDisplayItem.Media(photo, 1)))
        val generation = MediaMetadataCache.generation
        try {
            check(MediaMetadataCache.putIfCurrent(video, video.toMediaItem().copy(duration = 65_000), generation))
            check(MediaMetadataCache.putIfCurrent(photo, photo.toMediaItem().copy(width = 321, height = 123), generation))
            for (mode in MediaAdapter.ViewMode.entries) {
                adapter.viewMode = mode
                val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
                val item = holder.itemView
                adapter.onBindViewHolder(holder, 0)
                assertEquals(View.VISIBLE, item.findViewById<View>(R.id.durationTextView).visibility)
                adapter.onBindViewHolder(holder, 1)
                assertEquals(View.GONE, item.findViewById<View>(R.id.playIcon).visibility)
                assertEquals(View.GONE, item.findViewById<View>(R.id.durationTextView).visibility)
                if (mode == MediaAdapter.ViewMode.DETAILED) {
                    val resolution = item.findViewById<android.widget.TextView>(R.id.resolutionTextView)
                    assertEquals("321 x 123", resolution.text.toString())
                }
            }
        } finally {
            MediaMetadataCache.remove(video)
            MediaMetadataCache.remove(photo)
        }
    }

    @Test
    fun selectionAndVideoOverlaysDoNotLeakToRecycledPhotos() {
        val activity = Robolectric.buildActivity(Activity::class.java).setup().get()
        activity.setTheme(R.style.Theme_LiteGallery_Pack_FirstLight_NoActionBar)
        val parent = RecyclerView(activity).apply { layoutManager = GridLayoutManager(activity, 3) }
        val video = MediaItemSkeleton(41L, "/a/clip.mp4", "clip.mp4", 120L, 100L, true)
        val photo = MediaItemSkeleton(42L, "/b/photo.jpg", "photo.jpg", 150L, 120L, false)
        val adapter = MediaAdapter(
            onMediaClick = { _, _ -> },
            isItemSelected = { it == video },
            sourceBadgeLabelProvider = { if (it == video) "Camera" else null }
        )
        adapter.submitList(listOf(video, photo))
        val metadata = video.toBaselineMediaItem().copy(duration = 65_000)
        check(MediaMetadataCache.putIfCurrent(video, metadata, MediaMetadataCache.generation))
        try {
            for (mode in MediaAdapter.ViewMode.entries) {
                adapter.viewMode = mode
                val holder = adapter.onCreateViewHolder(parent, adapter.getItemViewType(0))
                val item = holder.itemView
                val image = item.findViewById<ImageView>(R.id.thumbnailImageView)
                adapter.onBindViewHolder(holder, 0)
                assertTrue(item.isSelected)
                assertEquals(View.VISIBLE, item.findViewById<View>(R.id.playIcon).visibility)
                assertEquals(View.VISIBLE, item.findViewById<View>(R.id.durationTextView).visibility)
                if (mode == MediaAdapter.ViewMode.GRID) {
                    assertTrue(image.foreground is GradientDrawable)
                    assertEquals(View.VISIBLE, item.findViewById<View>(R.id.sourceBadgeTextView).visibility)
                } else {
                    assertTrue((image as ShapeableImageView).strokeWidth > 0)
                }
                adapter.onBindViewHolder(holder, 1)
                assertFalse(item.isSelected)
                assertEquals(View.GONE, item.findViewById<View>(R.id.playIcon).visibility)
                assertEquals(View.GONE, item.findViewById<View>(R.id.durationTextView).visibility)
                if (mode == MediaAdapter.ViewMode.GRID) {
                    assertNull(image.foreground)
                    assertEquals(View.GONE, item.findViewById<View>(R.id.sourceBadgeTextView).visibility)
                } else {
                    assertEquals(0f, (image as ShapeableImageView).strokeWidth, 0f)
                }
            }
        } finally {
            MediaMetadataCache.remove(video)
        }
    }
}
