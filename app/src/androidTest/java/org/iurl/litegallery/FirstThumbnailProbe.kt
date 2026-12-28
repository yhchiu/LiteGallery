package org.iurl.litegallery

import android.app.Activity
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.View
import android.view.ViewTreeObserver
import android.widget.ImageView
import androidx.annotation.RequiresApi
import androidx.recyclerview.widget.RecyclerView
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.bumptech.glide.request.target.ViewTarget
import java.util.WeakHashMap

/** Instrumentation only. One visible thumbnail per Activity launch. */
internal class FirstThumbnailProbe(private val screen: Class<out Activity>, private val videos: Boolean) {
    private var start = 0L
    private var activityReady = 0L
    private var attached = 0L
    private var laidOut = 0L
    private var captured = false
    @Volatile var committed = false
        private set

    private data class Ready(val time: Long, val source: DataSource?, val video: Boolean)
    private val ready = WeakHashMap<ImageView, Ready>()
    private fun elapsed() = SystemClock.elapsedRealtime() - start

    private val created = ActivityLifecycleCallback { activity, stage ->
        if (!screen.isInstance(activity)) return@ActivityLifecycleCallback
        // For search the origin is the actual home click, otherwise use Activity creation.
        if (stage == Stage.PRE_ON_CREATE && activity !is GlobalSearchResultsActivity) {
            start = SystemClock.elapsedRealtime()
        }
        if (stage == Stage.CREATED && Build.VERSION.SDK_INT >= 29) {
            activityReady = elapsed()
            attach(activity)
        }
    }

    fun start() {
        check(Build.VERSION.SDK_INT >= 29)
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(created)
        start = SystemClock.elapsedRealtime()
    }

    fun stop() {
        ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(created)
    }

    @Suppress("DEPRECATION")
    @RequiresApi(29)
    private fun attach(activity: Activity) {
        val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
        val childListener = object : RecyclerView.OnChildAttachStateChangeListener {
            override fun onChildViewDetachedFromWindow(view: View) = Unit
            override fun onChildViewAttachedToWindow(view: View) {
                val image = view.findViewById<ImageView>(R.id.thumbnailImageView) ?: return
                if (attached != 0L) return
                attached = elapsed()
                image.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                    if (laidOut == 0L) laidOut = elapsed()
                }
            }
        }
        grid.addOnChildAttachStateChangeListener(childListener)
        Glide.with(activity).addDefaultRequestListener(object : RequestListener<Any> {
            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Any>?,
                isFirstResource: Boolean) = false

            override fun onResourceReady(resource: Any?, model: Any?, target: Target<Any>?,
                dataSource: DataSource?, isFirstResource: Boolean): Boolean {
                if (captured) return false
                val image = (target as? ViewTarget<*, *>)?.view as? ImageView ?: return false
                if (image.id == R.id.thumbnailImageView) {
                    val clip = if (activity is MainActivity) model is String && model.endsWith(".mp4") else videos
                    ready[image] = Ready(elapsed(), dataSource, clip)
                }
                return false
            }
        })
        val visible = Rect()
        grid.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            override fun onPreDraw(): Boolean {
                for (i in 0 until grid.childCount) {
                    val row = grid.getChildAt(i)
                    val image = row.findViewById<ImageView>(R.id.thumbnailImageView) ?: continue
                    val loaded = ready[image] ?: continue
                    if (!row.isClickable || image.drawable !is BitmapDrawable ||
                        !image.getGlobalVisibleRect(visible)) continue
                    val preDraw = elapsed()
                    captured = true
                    grid.removeOnChildAttachStateChangeListener(childListener)
                    grid.viewTreeObserver.removeOnPreDrawListener(this)
                    check(grid.isHardwareAccelerated)
                    // Buffer submitted to the swap chain. This is not a display presentation timestamp.
                    grid.viewTreeObserver.registerFrameCommitCallback {
                        Log.i("ThumbPerf", "video=${loaded.video} source=${loaded.source} " +
                            "createdMs=$activityReady attachedMs=$attached layoutMs=$laidOut " +
                            "readyMs=${loaded.time} preDrawMs=$preDraw commitMs=${elapsed()}")
                        committed = true
                    }
                    break
                }
                return true
            }
        })
    }
}
