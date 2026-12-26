package org.iurl.litegallery

import android.content.Context
import com.emc.ecs.nfsclient.nfs.NfsGetAttributes
import com.emc.ecs.nfsclient.nfs.NfsType
import com.emc.ecs.nfsclient.nfs.io.Nfs3File
import com.emc.ecs.nfsclient.nfs.nfs3.Nfs3
import com.emc.ecs.nfsclient.rpc.CredentialUnix
import java.io.BufferedInputStream
import java.io.EOFException
import java.io.IOException
import java.io.InputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * [RemoteFileClient] for NFSv3 servers, backed by the EMC nfs-client library.
 *
 * URLs look like nfs://host/volume1/photo/sub/file.jpg — the export path and the
 * path inside the export are joined. The export boundary cannot be derived from
 * the URL alone, so it is resolved against the saved NFS server configs for the
 * host (longest matching export prefix, see [NfsPath.matchExport]).
 *
 * Mounting an export costs several RPC round trips (portmapper + MOUNT + FSINFO),
 * so mounted [Nfs3] handles are cached per host/export/identity. NFSv3 reads are
 * stateless, which is why [RemoteRandomAccessFile.close] has nothing to release.
 */
object NfsFileClient : RemoteFileClient {

    private const val MAX_RETRIES = 2

    // Cache: "host|export|uid|gid" -> mounted Nfs3 handle
    private val mounts = ConcurrentHashMap<String, Nfs3>()

    class NfsException(message: String, cause: Throwable? = null) : IOException(message, cause)

    internal data class Target(
        val config: NetworkServerConfig,
        val export: String,
        val innerPath: String
    )

    internal fun resolveTarget(context: Context, url: String): Target {
        val nfsPath = NfsPath.parse(url) ?: throw NfsException("Invalid NFS URL: $url")
        val configs = NetworkConfigStore.getAllServers(context)
            .filter { it.isNfs && it.host.equals(nfsPath.host, ignoreCase = true) }
        if (configs.isEmpty()) {
            throw NfsException("No saved NFS server for host: ${nfsPath.host}")
        }
        val export = NfsPath.matchExport(configs.map { it.export }, nfsPath.fullPath)
            ?: throw NfsException(
                "No saved export matches ${nfsPath.fullPath} on ${nfsPath.host}"
            )
        val config = configs.first { it.export == export }
        val innerPath = nfsPath.innerPath(export)
            ?: throw NfsException("Path ${nfsPath.fullPath} is outside export $export")
        return Target(config, export, innerPath)
    }

    internal fun normalizeHost(host: String): String = host.trim().lowercase(Locale.ROOT)

    internal fun mountKey(config: NetworkServerConfig): String =
        "${normalizeHost(config.host)}|${config.export}|${config.uid}|${config.gid}"

    internal fun belongsToHost(cacheKey: String, host: String): Boolean =
        cacheKey.startsWith("${normalizeHost(host)}|")

    @Synchronized
    private fun getOrCreateMount(config: NetworkServerConfig): Nfs3 {
        mounts[mountKey(config)]?.let { return it }
        val nfs = Nfs3(
            config.host,
            config.export,
            CredentialUnix(config.uid, config.gid, emptySet()),
            MAX_RETRIES
        )
        mounts[mountKey(config)] = nfs
        return nfs
    }

    /**
     * Run [block] on the file at [url]. If the first attempt fails with an
     * IOException the cached mount is dropped and the call retried once with a
     * fresh mount, mirroring SmbClient.executeWithRetry.
     */
    private fun <T> withFile(context: Context, url: String, block: (Nfs3File) -> T): T {
        val target = resolveTarget(context, url)
        return try {
            block(Nfs3File(getOrCreateMount(target.config), target.innerPath))
        } catch (e: NfsException) {
            throw e
        } catch (e: IOException) {
            android.util.Log.w("NfsFileClient", "NFS mount appears stale, retrying...", e)
            mounts.remove(mountKey(target.config))
            block(Nfs3File(getOrCreateMount(target.config), target.innerPath))
        }
    }

    override fun listFiles(context: Context, folderUrl: String): List<RemoteFileInfo> {
        val target = resolveTarget(context, folderUrl)
        try {
            return withFile(context, folderUrl) { dir ->
                listDirectory(dir, target)
            }
        } catch (e: Exception) {
            android.util.Log.e("NfsFileClient", "Failed to list files: $folderUrl", e)
            throw if (e is NfsException) {
                e
            } else {
                NfsException("Failed to list files: ${e.message}", e)
            }
        }
    }

    private fun listDirectory(dir: Nfs3File, target: Target): List<RemoteFileInfo> {
        fun info(child: Nfs3File, attributes: NfsGetAttributes): RemoteFileInfo {
            val name = child.name
            val isDirectory = attributes.type == NfsType.NFS_DIR
            return RemoteFileInfo(
                name = name,
                url = NfsPath.toUrl(target.config.host, target.export + child.path),
                isDirectory = isDirectory,
                size = if (isDirectory) 0L else attributes.size,
                lastModified = attributes.mtime.timeInMillis,
                isMedia = !isDirectory && RemoteFileTypes.isMedia(name),
                isVideo = !isDirectory && RemoteFileTypes.isVideo(name)
            )
        }

        // READDIRPLUS usually provides type, size and mtime for a whole page.
        // Each individual Nfs3File property would otherwise issue another RPC.
        val files = mutableListOf<RemoteFileInfo>()
        var cookie = 0L
        var verifier = 0L
        while (true) {
            val page = try {
                dir.readdirplus(cookie, verifier, 8192, 64 * 1024)
            } catch (e: IOException) {
                // Some servers support only READDIR. Restart from the beginning.
                return dir.listFiles().filterNot { it.name.startsWith(".") }
                    .map { info(it, it.attributes) }
            }
            for (entry in page.entries) {
                if (entry.fileName.startsWith(".")) continue
                val child = dir.getChildFile(entry.fileName)
                files.add(info(child, entry.attributes ?: child.attributes))
            }
            if (page.isEof) return files
            if (page.entries.isEmpty() || page.cookie == cookie) {
                throw NfsException("NFS directory listing made no progress")
            }
            cookie = page.cookie
            verifier = page.cookieverf
        }
    }

    override fun openInputStream(context: Context, fileUrl: String): InputStream =
        withFile(context, fileUrl) { file ->
            // NfsFileInputStream checks file.length() over RPC on every Glide read,
            // even when it still has buffered data. Read in blocks until the server's EOF.
            val blockSize = file.fsinfo().fsInfo.rtmax.coerceIn(1, 1024 * 1024L).toInt()
            BufferedInputStream(object : InputStream() {
                private var offset = 0L
                private var eof = false

                override fun read(): Int {
                    val byte = ByteArray(1)
                    return if (read(byte, 0, 1) < 0) -1 else byte[0].toInt() and 0xff
                }

                override fun read(buffer: ByteArray, off: Int, len: Int): Int {
                    if (len == 0) return 0
                    if (eof) return -1
                    val response = file.read(offset, minOf(len, blockSize), buffer, off)
                    eof = response.isEof
                    val count = response.bytesRead
                    if (count == 0 && !eof) throw EOFException("Empty NFS read at $offset")
                    offset += count
                    return if (count == 0) -1 else count
                }
            }, blockSize)
        }

    override fun openRandomAccess(
        context: Context,
        fileUrl: String
    ): RemoteRandomAccessFile =
        withFile(context, fileUrl) { file ->
            val fileSize = file.lengthEx()
            object : RemoteRandomAccessFile {
                override val size: Long = fileSize

                override fun readAt(
                    fileOffset: Long,
                    buffer: ByteArray,
                    bufferOffset: Int,
                    length: Int
                ): Int {
                    val response = file.read(fileOffset, length, buffer, bufferOffset)
                    val bytesRead = response.bytesRead
                    return if (bytesRead <= 0 && response.isEof) -1 else bytesRead
                }

                override fun close() {
                    // NFSv3 reads are stateless: no handle to release.
                }
            }
        }

    override fun getFileSize(context: Context, fileUrl: String): Long = try {
        withFile(context, fileUrl) { it.lengthEx() }
    } catch (e: Exception) {
        android.util.Log.e("NfsFileClient", "Failed to get file size: $fileUrl", e)
        -1L
    }

    override fun rename(context: Context, oldUrl: String, newUrl: String): Boolean = try {
        val oldTarget = resolveTarget(context, oldUrl)
        val newTarget = resolveTarget(context, newUrl)
        if (!oldTarget.config.host.equals(newTarget.config.host, ignoreCase = true) ||
            oldTarget.export != newTarget.export
        ) {
            false
        } else {
            val mount = getOrCreateMount(oldTarget.config)
            Nfs3File(mount, oldTarget.innerPath)
                .renameTo(Nfs3File(mount, newTarget.innerPath))
        }
    } catch (e: Exception) {
        android.util.Log.e("NfsFileClient", "Failed to rename: $oldUrl -> $newUrl", e)
        false
    }

    override fun fileExists(context: Context, fileUrl: String): Boolean = try {
        withFile(context, fileUrl) { it.exists() }
    } catch (e: Exception) {
        false
    }

    override fun testConnection(config: NetworkServerConfig): Boolean = try {
        // Constructing Nfs3 performs the mount (portmapper + MOUNT + FSINFO);
        // nullCall additionally proves the NFS program answers.
        Nfs3(
            config.host,
            config.export,
            CredentialUnix(config.uid, config.gid, emptySet()),
            1
        ).nullCall()
        true
    } catch (e: Exception) {
        android.util.Log.e(
            "NfsFileClient",
            "Connection test failed for ${config.host}:${config.export}",
            e
        )
        false
    }

    // Dropping the cached Nfs3 is all that is needed: the handle holds no open socket.
    // The EMC client routes every RPC through a process-wide NetMgr singleton that owns
    // the actual connections, so there is nothing on the Nfs3 object to close here.
    override fun disconnect(host: String) {
        mounts.keys.filter { belongsToHost(it, host) }.forEach { mounts.remove(it) }
    }

    override fun disconnectAll() {
        mounts.clear()
    }
}
