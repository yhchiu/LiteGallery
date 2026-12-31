package org.iurl.litegallery

import android.database.MatrixCursor
import android.provider.MediaStore.MediaColumns
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class MediaRefResolverTest {
    private val item = MediaItem(42, "example.mp4", "/storage/abcd-1234/DCIM/example.mp4",
        500_000, 4096, "video/mp4")

    private fun rows(
        volume: String? = "abcd-1234", count: Int = 1, path: String? = item.path,
        modified: Long? = 500, size: Long? = 4096
    ) = MatrixCursor(arrayOf(MediaColumns._ID, MediaColumns.DATA, MediaColumns.DATE_MODIFIED,
        MediaColumns.SIZE, MediaColumns.VOLUME_NAME, MediaColumns.GENERATION_ADDED)).apply {
        repeat(count) { addRow(arrayOf<Any?>(42L, path, modified, size, volume, 1234L)) }
    }

    @Test
    fun verifiedRowUsesSpecificCollectionVolumeAndGeneration() {
        val ref = checkNotNull(MediaRefResolver.match(rows(), item))
        assertEquals("abcd-1234", ref.volume)
        assertEquals(1234L, ref.generationAdded)
        assertEquals("content://media/abcd-1234/video/media/42", ref.uri.toString())
    }

    @Test
    fun neverSelectFirstAmbiguousOrStaleRowForAnOperation() {
        assertNull(MediaRefResolver.match(rows(count = 0), item))
        assertNull(MediaRefResolver.match(rows(count = 2), item))
        assertNull(MediaRefResolver.match(rows("external"), item))
        assertNull(MediaRefResolver.match(rows(null), item))
        assertNull(MediaRefResolver.match(rows(path = null), item))
        assertNull(MediaRefResolver.match(rows(path = "/storage/emulated/0/DCIM/example.mp4"), item))
        assertNull(MediaRefResolver.match(rows(), item.copy(id = 43)))
        assertNull(MediaRefResolver.match(rows(), item.copy(size = 4097)))
        assertNull(MediaRefResolver.match(rows(), item.copy(dateModified = 510_000)))
    }

    @Test
    fun shareNeedsPositiveSizeAndDateFromProvider() {
        for (value in listOf(null, 0L, -1L)) {
            assertNull(MediaRefResolver.match(rows(modified = value), item, requireMetadata = true))
            assertNull(MediaRefResolver.match(rows(size = value), item, requireMetadata = true))
        }
        assertEquals(42L, MediaRefResolver.match(rows(), item, requireMetadata = true)?.id)
    }

    @Test
    fun locationProjectionDoesNotRequestAnUnavailableColumnTwice() {
        val projection = arrayOf(MediaColumns.DATA, MediaColumns.RELATIVE_PATH).withMediaVolume()
        assertEquals(listOf(MediaColumns.DATA, MediaColumns.RELATIVE_PATH, MediaColumns.VOLUME_NAME),
            projection.toList())
    }
}
