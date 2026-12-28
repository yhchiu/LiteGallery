package org.iurl.litegallery

import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.ListPreloader
import com.bumptech.glide.RequestBuilder
import com.bumptech.glide.RequestManager
import com.bumptech.glide.integration.recyclerview.RecyclerViewPreloader
import com.bumptech.glide.load.engine.DiskCacheStrategy

/**
 * The thumbnail request of the media lists. The lists and their preloaders all build it here,
 * so a thumbnail preloaded once is found in Glide's caches when the list binds it: Glide's
 * thumbnail cache key includes the model, the transformation and the size.
 */
object MediaThumbnails {

    /** Items preloaded ahead of the visible ones while scrolling. */
    const val PRELOAD_AHEAD = 20

    fun request(requestManager: RequestManager, skeleton: MediaItemSkeleton): RequestBuilder<Drawable> =
        request(requestManager, skeleton.thumbnailModel(), skeleton.isRemote)

    fun request(requestManager: RequestManager, model: Any, isRemote: Boolean): RequestBuilder<Drawable> =
        requestManager
            .load(model)
            .diskCacheStrategy(diskCacheStrategy(isRemote))
            .centerCrop()
            .apply {
                if (isRemote && model is String) {
                    val scope = MediaSourceRegistry.forPath(model)?.imageCacheScope()
                    if (!scope.isNullOrEmpty()) signature(com.bumptech.glide.signature.ObjectKey(scope))
                }
            }

    internal fun bindGrid(image: ImageView, item: MediaItemSkeleton, list: ViewGroup, position: Int) {
        val glide = Glide.with(image.context)
        if (item.isVideo && item.isRemote) {
            glide.clear(image)
            image.setImageResource(R.drawable.ic_image_placeholder)
            return
        }
        gridRequest(glide, item, list, position)
            .placeholder(R.drawable.ic_image_placeholder)
            .error(R.drawable.ic_image_placeholder)
            .into(image)
    }

    /** A recycled view can still have the previous column's width at bind time. */
    internal fun gridRequest(
        manager: RequestManager, skeleton: MediaItemSkeleton, list: ViewGroup, position: Int
    ): RequestBuilder<Drawable> {
        val builder = request(manager, skeleton)
        val span = targetSpan(list, position) ?: return builder
        val size = laidOutSize(list, span) ?: return builder
        return builder.override(size[0], size[1])
    }

    /**
     * A remote thumbnail is decoded from the whole picture read over the network. Glide's default
     * (AUTOMATIC) keeps that whole picture in the disk cache and no thumbnail, so a large network
     * folder pushes itself out of the cache and every thumbnail is downloaded again. RESOURCE keeps
     * only the small decoded thumbnail. Local files stay on AUTOMATIC: they are never downloaded.
     */
    internal fun diskCacheStrategy(isRemote: Boolean): DiskCacheStrategy =
        if (isRemote) DiskCacheStrategy.RESOURCE else DiskCacheStrategy.AUTOMATIC

    /**
     * Preloads the thumbnails of the next [PRELOAD_AHEAD] items at the size the list shows them.
     * Remote videos have no thumbnail (they show a placeholder) and are skipped.
     */
    fun preloader(
        requestManager: RequestManager,
        list: ViewGroup,
        itemAt: (position: Int) -> MediaItemSkeleton?
    ): RecyclerViewPreloader<MediaItemSkeleton> {
        val modelProvider = object : ListPreloader.PreloadModelProvider<MediaItemSkeleton> {
            override fun getPreloadItems(position: Int): MutableList<MediaItemSkeleton> {
                val item = itemAt(position)
                return if (item == null || (item.isVideo && item.isRemote)) mutableListOf() else mutableListOf(item)
            }

            override fun getPreloadRequestBuilder(item: MediaItemSkeleton): RequestBuilder<Drawable> =
                request(requestManager, item)
        }
        // Null (nothing laid out yet) skips the preload instead of loading at a wrong size.
        val sizeProvider = ListPreloader.PreloadSizeProvider<MediaItemSkeleton> { _, position, _ ->
            boundThumbnailSize(list, position)
        }
        return RecyclerViewPreloader(requestManager, modelProvider, sizeProvider, PRELOAD_AHEAD)
    }

    /**
     * Size Glide loads the thumbnails of [list] at, read from a laid-out item, or null before the
     * first item is laid out. Reading it from the list follows the view mode (grid, list,
     * detailed), the column count and the screen width without knowing any of them.
     */
    fun boundThumbnailSize(list: ViewGroup, position: Int = RecyclerView.NO_POSITION): IntArray? =
        laidOutSize(list, targetSpan(list, position))

    private fun targetSpan(list: ViewGroup, position: Int): Int? {
        if (position < 0) return null
        val grid = (list as? RecyclerView)?.layoutManager as? GridLayoutManager ?: return null
        val available = list.width - list.paddingLeft - list.paddingRight
        if (available <= 0 || available % grid.spanCount == 0) return null
        // GridLayoutManager distributes leftover pixels across the columns. Even a
        // one-pixel difference changes the Glide cache key. Use a laid-out cell in
        // the target span, including after full-width date headers and in RTL.
        return grid.spanSizeLookup.getSpanIndex(position, grid.spanCount)
    }

    private fun laidOutSize(list: ViewGroup, span: Int?): IntArray? {
        for (i in 0 until list.childCount) {
            val child = list.getChildAt(i)
            if (span != null && (child.layoutParams as? GridLayoutManager.LayoutParams)?.spanIndex != span) continue
            val thumbnail = child.findViewById<View>(R.id.thumbnailImageView) ?: continue
            targetSize(thumbnail)?.let { return it }
        }
        return null
    }

    /** The size Glide's ViewTarget requests for a laid-out [view]: its size minus padding. */
    internal fun targetSize(view: View): IntArray? {
        val width = view.width - view.paddingLeft - view.paddingRight
        val height = view.height - view.paddingTop - view.paddingBottom
        return if (width > 0 && height > 0) intArrayOf(width, height) else null
    }
}
