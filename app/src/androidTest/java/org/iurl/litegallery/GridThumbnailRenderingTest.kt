package org.iurl.litegallery

import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.graphics.drawable.ColorDrawable
import android.os.Handler
import android.os.Looper
import android.view.ContextThemeWrapper
import android.view.Gravity
import android.view.LayoutInflater
import android.view.PixelCopy
import android.widget.FrameLayout
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import org.iurl.litegallery.databinding.ItemMediaBinding
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Check the hardware clip and foreground on a synthetic tile. Never capture gallery contents. */
@SdkSuppress(minSdkVersion = 29)
class GridThumbnailRenderingTest {
    // Surface rendering and PixelCopy can round a channel by one or two levels.
    private fun assertColor(expected: Int, actual: Int) {
        for (shift in 0..24 step 8) {
            val difference = ((expected ushr shift) and 255) - ((actual ushr shift) and 255)
            assertTrue("Expected ${expected.toUInt().toString(16)}, got ${actual.toUInt().toString(16)}",
                difference in -2..2)
        }
    }

    @Test
    fun roundedThumbnailClipsAndClearsItsSelectionStroke() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("gridRendering") == "true")
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var image: GridThumbnailView
            scenario.onActivity { home ->
                val context = ContextThemeWrapper(home, R.style.Theme_LiteGallery_Pack_FirstLight_NoActionBar)
                val tile = ItemMediaBinding.inflate(LayoutInflater.from(context))
                tile.root.setBackgroundColor(Color.BLUE)
                image = tile.thumbnailImageView
                image.setImageDrawable(ColorDrawable(Color.RED))
                val size = (120 * context.resources.displayMetrics.density).toInt()
                home.addContentView(tile.root, FrameLayout.LayoutParams(size, size, Gravity.CENTER))
            }
            for (selected in listOf(true, false)) {
                val drawn = CountDownLatch(1)
                scenario.onActivity {
                    image.setSelectionStroke(if (selected) Color.GREEN else null, 6f)
                    image.viewTreeObserver.registerFrameCommitCallback { drawn.countDown() }
                    image.invalidate()
                }
                check(drawn.await(10, TimeUnit.SECONDS))
                val copied = CountDownLatch(1)
                var result = PixelCopy.ERROR_UNKNOWN
                lateinit var bitmap: Bitmap
                scenario.onActivity { home ->
                    val location = IntArray(2)
                    image.getLocationInWindow(location)
                    val rect = Rect(0, 0, image.width, image.height)
                    rect.offset(location[0], location[1])
                    bitmap = Bitmap.createBitmap(rect.width(), rect.height(), Bitmap.Config.ARGB_8888)
                    PixelCopy.request(home.window, rect, bitmap, {
                        result = it
                        copied.countDown()
                    }, Handler(Looper.getMainLooper()))
                }
                check(copied.await(10, TimeUnit.SECONDS))
                try {
                    assertEquals(PixelCopy.SUCCESS, result)
                    assertColor(Color.BLUE, bitmap.getPixel(0, 0))
                    assertColor(Color.RED, bitmap.getPixel(bitmap.width / 2, bitmap.height / 2))
                    assertColor(if (selected) Color.GREEN else Color.RED, bitmap.getPixel(bitmap.width / 2, 2))
                } finally {
                    bitmap.recycle()
                }
            }
        }
    }
}
