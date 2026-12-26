package org.iurl.litegallery

import android.content.Context
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.PlaybackException
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSourceException
import androidx.media3.datasource.DataSpec
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException

/** Seekable Media3 source backed by an SMB or NFS read handle. */
class RemoteDataSource internal constructor(
    private val openFile: (String) -> RemoteRandomAccessFile
) : BaseDataSource(/* isNetwork= */ true) {
    constructor(context: Context) : this({ url ->
        val client = RemoteClients.forUrl(url) ?: throw IOException("Unsupported remote URL")
        client.openRandomAccess(context, url)
    })

    private var remoteFile: RemoteRandomAccessFile? = null
    private var currentUri: Uri? = null
    private var fileOffset = 0L
    private var bytesRemaining = 0L

    // Start small for container probes. Bound a blocking read so a seek doesn't
    // have to wait behind a multi-megabyte transfer from the old position.
    private val readBuffer = ByteArray(512 * 1024)
    private var nextReadSize = 0
    private var bufferPosition = 0
    private var bufferLimit = 0

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        try {
            val file = openFile(dataSpec.uri.toString())
            remoteFile = file
            fileOffset = dataSpec.position
            val size = file.size
            if (size >= 0 && fileOffset > size) {
                throw DataSourceException(PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE)
            }
            bytesRemaining = when {
                size < 0 -> dataSpec.length
                dataSpec.length == C.LENGTH_UNSET.toLong() -> size - fileOffset
                else -> minOf(size - fileOffset, dataSpec.length)
            }
            bufferPosition = 0
            bufferLimit = 0
            nextReadSize = 64 * 1024
        } catch (e: Exception) {
            close()
            if (e is IOException) throw e
            throw IOException("Failed to open remote file", e)
        }
        currentUri = dataSpec.uri
        transferStarted(dataSpec)
        return if (dataSpec.length == C.LENGTH_UNSET.toLong()) bytesRemaining else dataSpec.length
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (bytesRemaining == 0L) return C.RESULT_END_OF_INPUT
        val file = remoteFile ?: return C.RESULT_END_OF_INPUT

        if (bufferPosition == bufferLimit) {
            val request = if (bytesRemaining < 0) nextReadSize
                else minOf(nextReadSize.toLong(), bytesRemaining).toInt()
            val count = try {
                file.readAt(fileOffset, readBuffer, 0, request)
            } catch (e: Exception) {
                if (e is InterruptedIOException || e is InterruptedException || e.cause is InterruptedException) {
                    Thread.interrupted()
                    throw InterruptedIOException("Remote read interrupted").apply { initCause(e) }
                }
                throw IOException("Failed to read remote file", e)
            }
            if (count <= 0) {
                if (bytesRemaining > 0) throw EOFException("Premature EOF at offset $fileOffset")
                bytesRemaining = 0
                return C.RESULT_END_OF_INPUT
            }
            bufferPosition = 0
            bufferLimit = count
            nextReadSize = minOf(nextReadSize * 2, readBuffer.size)
        }

        val count = minOf(length, bufferLimit - bufferPosition)
        System.arraycopy(readBuffer, bufferPosition, buffer, offset, count)
        bufferPosition += count
        fileOffset += count
        if (bytesRemaining > 0) bytesRemaining -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = currentUri

    override fun close() {
        try {
            remoteFile?.close()
        } catch (e: Exception) {
            android.util.Log.w("RemoteDataSource", "Error closing remote file", e)
        } finally {
            remoteFile = null
            bytesRemaining = 0
            if (currentUri != null) {
                currentUri = null
                transferEnded()
            }
        }
    }
}

class RemoteDataSourceFactory(private val context: Context) : DataSource.Factory {
    override fun createDataSource(): DataSource = RemoteDataSource(context)
}
