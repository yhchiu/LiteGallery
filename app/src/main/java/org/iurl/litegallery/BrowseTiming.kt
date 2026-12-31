package org.iurl.litegallery

import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Process
import android.os.SystemClock
import android.util.Log
import android.view.ViewTreeObserver
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView

/** Debug and benchmark timing. Ignore headers, vector placeholders and offscreen rows. */
internal fun RecyclerView.timeFirstThumbnail(event: String, startedAt: Long, homeStart: Long = 0L, trace: Int = 0) {
    if (!BuildConfig.DEBUG && trace == 0) return
    val visible = Rect()
    viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
        override fun onPreDraw(): Boolean {
            val now = SystemClock.elapsedRealtime()
            for (i in 0 until childCount) {
                val row = getChildAt(i)
                val image = row.findViewById<ImageView>(R.id.thumbnailImageView) ?: continue
                if (!row.isClickable || image.drawable !is BitmapDrawable || !image.getGlobalVisibleRect(visible)) continue
                if (trace != 0 && android.os.Build.VERSION.SDK_INT >= 29) {
                    viewTreeObserver.registerFrameCommitCallback { GalleryTrace.finish(GalleryTrace.THUMB, trace) }
                }
                if (BuildConfig.DEBUG && homeStart > 0L) {
                    Log.i("SearchPerf", "run=$homeStart homeThumbPreDrawMs=${now - homeStart}")
                }
                if (BuildConfig.DEBUG) Log.i("IndexPerf", "$event=${now - startedAt} processMs=${now - Process.getStartElapsedRealtime()} at=$now")
                viewTreeObserver.removeOnPreDrawListener(this)
                return true
            }
            if (now - startedAt > 120_000L) viewTreeObserver.removeOnPreDrawListener(this)
            return true
        }
    })
}
