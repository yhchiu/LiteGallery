package org.iurl.litegallery

import android.content.ContentUris
import android.content.ContentValues
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.provider.MediaStore.MediaColumns
import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.UUID

/** Opt-in disposable device only. Edit only images inserted by this test, using an isolated index. */
class FolderCoverDeviceTest {
    @Test
    fun verifyWithMediaStore() = runBlocking {
        assumeTrue(Build.VERSION.SDK_INT >= 30 &&
            InstrumentationRegistry.getArguments().getString("coverCase") == "lifecycle")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(LocalMediaAccess.scope(context).fullLibrary)
        val resolver = context.contentResolver
        val key = "lg-cover-${UUID.randomUUID()}"
        val name = "$key.db"
        val directory = "Pictures/$key/"
        val created = mutableSetOf<Uri>()
        val collection = MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
        fun edit(uri: Uri, values: ContentValues) {
            check(uri in created)
            check(resolver.update(uri, values, null, null) == 1)
        }
        fun insert(fileName: String): Uri {
            val uri = checkNotNull(resolver.insert(collection, ContentValues().apply {
                put(MediaColumns.RELATIVE_PATH, directory)
                put(MediaColumns.DISPLAY_NAME, fileName)
                put(MediaColumns.MIME_TYPE, "image/jpeg")
                put(MediaColumns.IS_PENDING, 1)
            }))
            created.add(uri)
            checkNotNull(resolver.openOutputStream(uri)).use {
                check(Bitmap.createBitmap(32, 32, Bitmap.Config.ARGB_8888)
                    .compress(Bitmap.CompressFormat.JPEG, 90, it))
            }
            edit(uri, ContentValues().apply { put(MediaColumns.IS_PENDING, 0) })
            return uri
        }

        fun open() = Room.databaseBuilder(context, MediaIndexDatabase::class.java, name).build()
        var db = open()
        try {
            val photo = insert("first.jpg")
            val id = ContentUris.parseId(photo)
            // Keep the original album visible even when the cover moves or goes to trash.
            insert("other.jpg")
            suspend fun sync() = MediaIndexRepository(context, db).getFolders()
            fun store() = FolderCoverStore(context, db)
            val folders = sync()
            val folder = folders.single { it.name == key }
            val item = db.mediaIndexDao().getMediaInFolder(folder.path).single { it.mediaStoreId == id }
            check(store().select(folder, item.toMediaItemSkeleton())) { "Selection failed" }
            val saved = checkNotNull(db.folderPreferenceDao().preference(folder.path)?.coverRef)
            db.close()
            db = open()
            suspend fun current() = store().resolve(listOf(folder))[folder.path]
            check(current() == item.path) { "Missing cover on reopen" }

            edit(photo, ContentValues().apply { put(MediaColumns.DISPLAY_NAME, "renamed.jpg") })
            check(current() == null) { "Stale path after rename" }
            sync()
            val renamed = "${folder.path}/renamed.jpg"
            check(current() == renamed) { "Rename did not resolve" }
            edit(photo, ContentValues().apply { put(MediaColumns.RELATIVE_PATH, "Pictures/$key-moved/") })
            val moved = sync().single { it.name == "$key-moved" }
            check(store().resolve(listOf(folder, moved)).isEmpty()) { "Followed image out of album" }
            edit(photo, ContentValues().apply { put(MediaColumns.RELATIVE_PATH, directory) })
            sync()
            check(current() == renamed) { "Original identity did not return" }

            edit(photo, ContentValues().apply { put(MediaColumns.IS_TRASHED, 1) })
            sync()
            check(current() == null)
            edit(photo, ContentValues().apply { put(MediaColumns.IS_TRASHED, 0) })
            sync()
            check(current() == renamed) { "Restore lost original identity" }
            check(resolver.delete(photo, null, null) == 1)
            created.remove(photo)
            val replacement = insert("renamed.jpg")
            sync()
            val next = db.mediaIndexDao().getMediaInFolder(folder.path)
                .single { it.mediaStoreId == ContentUris.parseId(replacement) }
            check(next.path == renamed)
            check(current() == null) { "Replacement inherited cover" }
            check(db.folderPreferenceDao().preference(folder.path)?.coverRef == saved)
            check(store().select(folder, next.toMediaItemSkeleton()))
            check(current() == renamed)
            check(store().reset(folder))
            check(current() == null && db.folderPreferenceDao().preference(folder.path) == null)
        } finally {
            db.close()
            context.deleteDatabase(name)
            for (uri in created) resolver.delete(uri, null, null)
        }
    }
}
