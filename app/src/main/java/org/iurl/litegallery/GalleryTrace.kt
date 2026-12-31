package org.iurl.litegallery

import android.os.Build
import android.os.Trace
import java.util.concurrent.atomic.AtomicInteger

/** The driver requires one completed span per milestone. Never emit paths or search text. */
internal object GalleryTrace {
    const val EXTRA = "gallery.trace"
    const val INDEX = "GalleryIndex"
    const val BATCH = "GalleryBatch"
    const val THUMB = "GalleryThumbnail"
    private val ids = AtomicInteger()

    fun start(vararg names: String): Int {
        if (Build.VERSION.SDK_INT < 29 || !Trace.isEnabled()) return 0
        val id = ids.incrementAndGet()
        names.forEach { Trace.beginAsyncSection(it, id) }
        return id
    }

    fun finish(name: String, id: Int) {
        if (id != 0 && Build.VERSION.SDK_INT >= 29) Trace.endAsyncSection(name, id)
    }
}
