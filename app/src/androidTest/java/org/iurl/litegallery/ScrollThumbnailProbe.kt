package org.iurl.litegallery

import android.graphics.drawable.BitmapDrawable
import android.util.Log
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.request.target.ViewTarget

/** Optional diagnostic on the synthetic photo grid, separate from the timing runs.
 * Keep only the most recent completed preloads. Never emit models or media identifiers. */
internal class ScrollThumbnailProbe : RequestListener<Any> {
    private val recent = object : LinkedHashMap<Any, Long>() {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<Any, Long>?) = size > 128
    }
    private var preloads = 0
    private var views = 0
    private var hits = 0
    private var local = 0
    private var matched = 0
    private var different = 0
    private var failures = 0
    private var minWidth = Int.MAX_VALUE
    private var maxWidth = 0

    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Any>?,
        isFirstResource: Boolean): Boolean {
        failures++
        return false
    }

    override fun onResourceReady(resource: Any?, model: Any?, target: Target<Any>?,
        dataSource: DataSource?, isFirstResource: Boolean): Boolean {
        if (model == null || resource !is BitmapDrawable) return false
        val bitmap = resource.bitmap
        val size = (bitmap.width.toLong() shl 32) or bitmap.height.toLong()
        if (dataSource == DataSource.LOCAL) local++
        if (target is ViewTarget<*, *>) {
            views++
            if (dataSource == DataSource.MEMORY_CACHE) hits++
            minWidth = minOf(minWidth, bitmap.width)
            maxWidth = maxOf(maxWidth, bitmap.width)
            val previous = recent.remove(model)
            if (previous == size) matched++ else if (previous != null) different++
        } else {
            preloads++
            recent[model] = size
        }
        return false
    }

    fun report() {
        check(views > 0 && preloads > 0) { "Missing grid or preload callbacks" }
        Log.i("P0Thumb", "views=$views preloads=$preloads hits=$hits local=$local " +
            "matched=$matched different=$different failures=$failures minWidth=$minWidth maxWidth=$maxWidth")
    }
}
