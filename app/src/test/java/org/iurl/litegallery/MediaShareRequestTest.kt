package org.iurl.litegallery

import android.content.Intent
import android.net.Uri
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class MediaShareRequestTest {
    private fun ref(id: Long, video: Boolean = false, path: String = id.toString()) =
        MediaRef("external_primary", id, video, Uri.parse("content://media/external_primary/media/$path"), id)

    @Test fun sharesOnlySelectedStreamsInOrderWithReadPermission() {
        val rows = listOf(ref(8), ref(91, true))
        val request = MediaShareRequestBuilder.request(rows, null)
        assertEquals(Intent.ACTION_SEND_MULTIPLE, request.action)
        assertEquals("*/*", request.type)
        assertEquals(Intent.FLAG_GRANT_READ_URI_PERMISSION, request.flags)
        assertEquals(rows.map { it.uri }, request.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM))
        val clip = checkNotNull(request.clipData)
        assertEquals(2, clip.itemCount)
        rows.forEachIndexed { index, ref -> assertEquals(ref.uri, clip.getItemAt(index).uri) }
        val chooser = checkNotNull(MediaShareRequestBuilder.boundedChooser(request, "Share"))
        assertEquals(Intent.ACTION_CHOOSER, chooser.action)
        assertEquals(0, chooser.flags and Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
    }

    @Test fun usesSingleStreamAndSpecificMimeOrCategory() {
        val video = ref(1, true)
        val single = MediaShareRequestBuilder.request(listOf(video), "video/mp4")
        assertEquals(Intent.ACTION_SEND, single.action)
        assertEquals(video.uri, single.getParcelableExtra<Uri>(Intent.EXTRA_STREAM))
        assertEquals("video/mp4", single.type)
        assertEquals("video/*", MediaShareRequestBuilder.request(listOf(video, ref(2, true)), null).type)
        assertEquals("image/*", MediaShareRequestBuilder.request(listOf(ref(1), ref(2)), null).type)
    }

    @Test fun rejectsUnverifiedUrisDuplicatesAndOversizedPayloadsWithoutTruncation() {
        val max = MediaShareRequestBuilder.MAX_ITEMS
        val full = List(max) { ref(it + 1L) }
        assertNotNull(MediaShareRequestBuilder.boundedChooser(MediaShareRequestBuilder.request(full, null), "Share"))
        val forged = MediaRef(null, 1, false, Uri.parse("file:///private/path"), null)
        for (invalid in listOf(emptyList(), listOf(forged), listOf(ref(1), ref(1)), full + ref(200))) {
            assertThrows(IllegalArgumentException::class.java) { MediaShareRequestBuilder.request(invalid, null) }
        }
        val huge = listOf(ref(9, path = "x".repeat(150_000)))
        assertNull(MediaShareRequestBuilder.boundedChooser(MediaShareRequestBuilder.request(huge, null), "Share"))
    }
}
