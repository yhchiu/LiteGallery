package org.iurl.litegallery

import android.content.ContentUris
import android.graphics.Rect
import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.Trace
import android.provider.MediaStore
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
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/** Use FrameTimeline to determine presentation. A pre-draw or buffer commit alone isn't sufficient. */
@RequiresApi(30)
internal class FolderPositionFrameProbe(
    private val saved: FolderPosition,
    private val atTarget: (RecyclerView) -> Boolean
) : AutoCloseable {
    private val committed = CountDownLatch(1)
    private val targetUri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, saved.mediaStoreId)
    private var loaded: ImageView? = null
    private var applying = false
    private val lifecycle = ActivityLifecycleCallback { activity, stage ->
        if (activity is FolderViewActivity) {
            when (stage) {
                Stage.PRE_ON_CREATE -> mark("LGPosition.open")
                Stage.CREATED -> attach(activity)
                else -> Unit
            }
        }
    }

    fun start() {
        check(Build.VERSION.SDK_INT >= 30 && saved.mediaType == MEDIA_INDEX_TYPE_IMAGE)
        check(FolderPositionController.beforeApplyForTest == null)
        ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(lifecycle)
        FolderPositionController.beforeApplyForTest = {
            check(!applying)
            applying = true
            mark("LGPosition.apply")
        }
    }

    private fun mark(name: String) {
        Trace.beginSection(name)
        Trace.endSection()
    }

    @Suppress("DEPRECATION")
    private fun attach(screen: FolderViewActivity) {
        val grid = screen.findViewById<RecyclerView>(R.id.recyclerView)
        Glide.with(screen).addDefaultRequestListener(object : RequestListener<Any> {
            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Any>?,
                isFirstResource: Boolean) = false

            override fun onResourceReady(resource: Any?, model: Any?, target: Target<Any>?,
                dataSource: DataSource?, isFirstResource: Boolean): Boolean {
                val view = (target as? ViewTarget<*, *>)?.view as? ImageView ?: return false
                if (model == targetUri) loaded = view else if (loaded === view) loaded = null
                return false
            }
        })
        val visible = Rect()
        grid.viewTreeObserver.addOnPreDrawListener(object : ViewTreeObserver.OnPreDrawListener {
            private var requested = false

            override fun onPreDraw(): Boolean {
                if (!applying || grid.hasPendingAdapterUpdates() || !atTarget(grid)) return true
                val row = grid.findViewHolderForAdapterPosition(saved.adapterHint)?.itemView ?: return true
                val image = row.findViewById<ImageView>(R.id.thumbnailImageView) ?: return true
                if (!row.isClickable || !image.getGlobalVisibleRect(visible)) return true
                // Mark subsequent candidates too, in case the compositor drops the first one.
                mark("LGPosition.grid")
                if (image === loaded && image.drawable is BitmapDrawable) {
                    mark("LGPosition.image")
                    if (!requested) {
                        requested = true
                        check(grid.isHardwareAccelerated)
                        grid.viewTreeObserver.registerFrameCommitCallback { committed.countDown() }
                    }
                }
                return true
            }
        })
    }

    fun awaitCommit() = check(committed.await(18, TimeUnit.SECONDS)) { "No target image frame" }

    override fun close() {
        FolderPositionController.beforeApplyForTest = null
        ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(lifecycle)
        loaded = null
    }
}
