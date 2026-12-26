package org.iurl.litegallery

import android.net.Uri
import androidx.media3.common.C
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.EOFException

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class RemoteDataSourceTest {
    private class TestFile(override val size: Long, val maxRead: Int = Int.MAX_VALUE) : RemoteRandomAccessFile {
        var closes = 0
        val requests = mutableListOf<Pair<Long, Int>>()

        override fun readAt(fileOffset: Long, buffer: ByteArray, bufferOffset: Int, length: Int): Int {
            requests.add(fileOffset to length)
            val count = minOf(length, maxRead)
            repeat(count) { buffer[bufferOffset + it] = (fileOffset + it).toByte() }
            return count
        }

        override fun close() { closes++ }
    }

    private fun spec(position: Long, length: Long = C.LENGTH_UNSET.toLong()) =
        DataSpec.Builder().setUri(Uri.parse("nfs://nas/export/test.mp4"))
            .setPosition(position).setLength(length).build()

    @Test
    fun shortReadsAndReopenAtLargeOffsetDoNotReturnOldBytes() {
        val start = 1L shl 33
        val file = TestFile(start + 10, maxRead = 3)
        val source = RemoteDataSource { file }
        val bytes = ByteArray(6)
        source.open(spec(0))
        assertEquals(1, source.read(bytes, 0, 1))
        source.close()
        assertNull(source.uri)
        assertEquals(4L, source.open(spec(start + 2, 4)))
        assertEquals(3, source.read(bytes, 1, 5))
        assertEquals(1, source.read(bytes, 4, 2))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(bytes, 0, 1))
        assertArrayEquals(byteArrayOf(0, 2, 3, 4, 5, 0), bytes)
        assertEquals(listOf(start + 2 to 4, start + 5 to 1), file.requests.drop(1))
        source.close()
        source.close()
        assertEquals(2, file.closes)
    }

    @Test
    fun seekAtEndDoesNotIssueReadAndPastEndReleasesHandle() {
        val file = TestFile(10)
        val source = RemoteDataSource { file }
        assertEquals(0L, source.open(spec(10)))
        assertEquals(0, source.read(ByteArray(1), 0, 0))
        assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(1), 0, 1))
        source.close()
        val error = assertThrows(DataSourceException::class.java) { source.open(spec(11)) }
        assertTrue(DataSourceException.isCausedByPositionOutOfRange(error))
        source.close()
        assertEquals(2, file.closes)
        assertTrue(file.requests.isEmpty())
    }

    @Test
    fun boundedReadCannotOverrunUnknownOrShortFile() {
        for (size in listOf(-1L, 8L)) {
            val file = TestFile(size)
            val source = RemoteDataSource { file }
            assertEquals(5L, source.open(spec(6, 5)))
            assertEquals(if (size < 0) 5 else 2, source.read(ByteArray(32), 0, 32))
            assertEquals(C.RESULT_END_OF_INPUT, source.read(ByteArray(32), 0, 32))
            source.close()
        }
    }

    @Test
    fun unexpectedZeroIsNotSilentlyAcceptedAsEndOfKnownFile() {
        val source = RemoteDataSource { TestFile(200, maxRead = 0) }
        source.open(spec(0))
        assertThrows(EOFException::class.java) { source.read(ByteArray(1), 0, 1) }
        source.close()
    }

    @Test
    fun sequentialReadsAreBatchedAndSeekStartsWithASmallProbe() {
        val file = TestFile(64L * 1024 * 1024)
        val source = RemoteDataSource { file }
        source.open(spec(0))
        val bytes = ByteArray(8192)
        repeat(1024) { source.read(bytes, 0, bytes.size) }
        assertTrue(file.requests.size < 40)
        assertTrue(file.requests.all { it.second <= 512 * 1024 })
        source.close()
        source.open(spec(100))
        source.read(bytes, 0, 1)
        assertEquals(100L to 65536, file.requests.last())
        source.close()
    }
}
