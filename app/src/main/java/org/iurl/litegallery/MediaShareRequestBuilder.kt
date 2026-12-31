package org.iurl.litegallery

import android.content.ClipData
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Parcel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal object MediaShareRequestBuilder {
    const val MAX_ITEMS = 100
    // Limit the actual chooser parcel, including its nested stream extras and ClipData.
    private const val MAX_BYTES = 128 * 1024

    fun single(context: Context, uri: Uri, mimeType: String): Intent =
        send(listOf(uri), mimeType, ClipData.newUri(context.contentResolver, "media", uri))

    private fun send(uris: List<Uri>, mimeType: String, clip: ClipData): Intent {
        val multiple = uris.size > 1
        return Intent(if (multiple) Intent.ACTION_SEND_MULTIPLE else Intent.ACTION_SEND).apply {
            type = mimeType
            if (multiple) putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
            else putExtra(Intent.EXTRA_STREAM, uris.single())
            clipData = clip
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
    }

    /** Only accept references obtained by resolving the selected rows against MediaStore. */
    internal fun request(refs: List<MediaRef>, singleType: String?): Intent {
        require(refs.size in 1..MAX_ITEMS)
        val uris = refs.map { it.uri }
        require(uris.all { it.scheme == "content" && it.authority == "media" } && uris.distinct().size == uris.size)
        val mimeType = when {
            refs.size == 1 && !singleType.isNullOrBlank() -> singleType
            refs.all { it.isVideo } -> "video/*"
            refs.none { it.isVideo } -> "image/*"
            else -> "*/*"
        }
        val clip = ClipData("media", arrayOf(mimeType), ClipData.Item(uris.first()))
        for (i in 1 until uris.size) clip.addItem(ClipData.Item(uris[i]))
        return send(uris, mimeType, clip)
    }

    internal fun boundedChooser(request: Intent, title: String): Intent? {
        val chooser = Intent.createChooser(request, title)
        val parcel = Parcel.obtain()
        return try {
            chooser.writeToParcel(parcel, 0)
            chooser.takeIf { parcel.dataSize() <= MAX_BYTES }
        } finally {
            parcel.recycle()
        }
    }

    /** Resolve the entire bounded selection or fail. Never export an unverified path via FileProvider. */
    suspend fun prepare(context: Context, state: MediaSelection): Intent? = withContext(Dispatchers.IO) {
        val scope = state.scope
        val rows = requireNotNull(state.selectedItems(MAX_ITEMS))
        check(rows.isNotEmpty() && scope.access == LocalMediaAccess.scope(context))
        val db = MediaIndexDatabase.getInstance(context)
        val index = MediaIndexRepository(context, db)
        val checkpoint = index.readMediaStoreCheckpoint()
        check(scope.publishedRevision == index.publishedRevision)
        if (Build.VERSION.SDK_INT >= 29) check(checkpoint.version != null)
        val indexed = if (Build.VERSION.SDK_INT >= 30) {
            db.mediaIndexDao().findByPaths(rows.map { it.path }).associateBy { it.path }
        } else emptyMap()
        val refs = rows.map { row ->
            currentCoroutineContext().ensureActive()
            check(row.id > 0 && row.path.startsWith('/') && !row.isRemote && row.size > 0 && row.dateModified > 0)
            val ref = checkNotNull(MediaRefResolver.resolveFile(
                context.contentResolver, row.toMediaItem(), requireMetadata = true
            ))
            if (Build.VERSION.SDK_INT >= 30) {
                val entry = checkNotNull(indexed[row.path])
                check(entry.toMediaItemSkeleton() == row && entry.generationAdded > 0 &&
                    entry.generationAdded == ref.generationAdded)
            }
            ref
        }
        val mime = refs.singleOrNull()?.let { context.contentResolver.getType(it.uri) }
        check(scope.publishedRevision == index.publishedRevision && checkpoint == index.readMediaStoreCheckpoint())
        boundedChooser(request(refs, mime), context.getString(R.string.share))
    }
}
