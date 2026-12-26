package org.iurl.litegallery

import android.content.Context
import com.hierynomus.smbj.share.File as SmbFile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.asExecutor
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ExecutionException

/**
 * [RemoteFileClient] adapter for SMB. Parses smb:// URLs and delegates to [SmbClient],
 * which keeps all smbj connection handling unchanged.
 */
object SmbFileClient : RemoteFileClient {

    override fun listFiles(context: Context, folderUrl: String): List<RemoteFileInfo> {
        val smbPath = SmbPath.parse(folderUrl) ?: return emptyList()
        return SmbClient.listFiles(context, smbPath.host, smbPath.share, smbPath.path).map { info ->
            RemoteFileInfo(
                name = info.name,
                url = SmbPath.toUrl(smbPath.host, smbPath.share, info.path),
                isDirectory = info.isDirectory,
                size = info.size,
                lastModified = info.lastModified,
                isMedia = info.isMedia,
                isVideo = info.isVideo
            )
        }
    }

    override fun openInputStream(context: Context, fileUrl: String): InputStream {
        val smbPath = SmbPath.parse(fileUrl) ?: throw IOException("Invalid SMB URL: $fileUrl")
        return SmbClient.openInputStream(context, smbPath.host, smbPath.share, smbPath.path)
    }

    override fun openRandomAccess(context: Context, fileUrl: String): RemoteRandomAccessFile {
        val smbPath = SmbPath.parse(fileUrl) ?: throw IOException("Invalid SMB URL: $fileUrl")
        // A seek can interrupt the loader while SMB CREATE is in flight. If we
        // interrupt smbj itself the server may open the file without us ever
        // receiving its handle. Let CREATE finish and close any late result.
        val appContext = context.applicationContext
        val pending = CompletableFuture.supplyAsync({
            SmbClient.openFile(appContext, smbPath.host, smbPath.share, smbPath.path)
        }, Dispatchers.IO.asExecutor())
        val file = try {
            pending.get()
        } catch (e: InterruptedException) {
            pending.thenAccept { it.closeSilently() }
            throw InterruptedIOException("SMB open interrupted").apply { initCause(e) }
        } catch (e: ExecutionException) {
            throw IOException("Failed to open SMB file", e.cause)
        }

        val fileSize = try {
            file.fileInformation.standardInformation.endOfFile
        } catch (e: Exception) {
            runCatching { closeReadHandle(file) }.onFailure { e.addSuppressed(it) }
            throw e
        }
        return object : RemoteRandomAccessFile {
            override val size: Long = fileSize

            override fun readAt(
                fileOffset: Long,
                buffer: ByteArray,
                bufferOffset: Int,
                length: Int
            ): Int = file.read(buffer, fileOffset, bufferOffset, length)

            override fun close() = closeReadHandle(file)
        }
    }

    private fun closeReadHandle(file: SmbFile) {
        // Media3 interrupts its loader on seek. An outstanding interrupt can
        // prevent smbj from acquiring a credit to send CLOSE at all.
        val interrupted = Thread.interrupted()
        try {
            // A read-only handle has nothing to flush. Let the next seek start
            // without waiting for the server to acknowledge this close.
            file.closeNoWait()
        } finally {
            if (interrupted) Thread.currentThread().interrupt()
        }
    }

    override fun getFileSize(context: Context, fileUrl: String): Long {
        val smbPath = SmbPath.parse(fileUrl) ?: return -1L
        return SmbClient.getFileSize(context, smbPath.host, smbPath.share, smbPath.path)
    }

    override fun rename(context: Context, oldUrl: String, newUrl: String): Boolean {
        val oldPath = SmbPath.parse(oldUrl) ?: return false
        val newPath = SmbPath.parse(newUrl) ?: return false
        if (!oldPath.host.equals(newPath.host, ignoreCase = true) || oldPath.share != newPath.share) {
            return false
        }
        return SmbClient.rename(context, oldPath.host, oldPath.share, oldPath.path, newPath.path)
    }

    override fun fileExists(context: Context, fileUrl: String): Boolean {
        val smbPath = SmbPath.parse(fileUrl) ?: return false
        return SmbClient.fileExists(context, smbPath.host, smbPath.share, smbPath.path)
    }

    override fun testConnection(config: NetworkServerConfig): Boolean =
        SmbClient.testConnection(config)

    override fun disconnect(host: String) = SmbClient.disconnect(host)

    override fun disconnectAll() = SmbClient.disconnectAll()
}
