package org.iurl.litegallery

import android.content.Context
import com.hierynomus.msdtyp.AccessMask
import com.hierynomus.msfscc.FileAttributes
import com.hierynomus.msfscc.fileinformation.FileIdBothDirectoryInformation
import com.hierynomus.mssmb2.SMB2CreateDisposition
import com.hierynomus.mssmb2.SMB2CreateOptions
import com.hierynomus.mssmb2.SMB2ShareAccess
import com.hierynomus.smbj.SMBClient
import com.hierynomus.smbj.SmbConfig as SmbjConfig
import com.hierynomus.smbj.auth.AuthenticationContext
import com.hierynomus.smbj.connection.Connection
import com.hierynomus.smbj.session.Session
import com.hierynomus.smbj.share.DiskShare
import java.io.FilterInputStream
import java.io.InputStream
import java.util.EnumSet
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * SMB client wrapper around smbj library.
 * Manages connections, sessions, and file operations.
 */
object SmbClient {

    private val client: SMBClient by lazy {
        val config = SmbjConfig.builder()
            .withTimeout(60, TimeUnit.SECONDS)
            .withSoTimeout(0, TimeUnit.SECONDS)
            .build()
        SMBClient(config)
    }

    // Sentinel identity for guest logins so they never collide with a real username.
    private const val GUEST_IDENTITY = "\u0000guest"

    // Cache: host -> Connection
    private val connections = ConcurrentHashMap<String, Connection>()
    // Cache: "host|identity" -> Session
    private val sessions = ConcurrentHashMap<String, Session>()
    // Cache: "host|identity|share" -> DiskShare
    private val shares = ConcurrentHashMap<String, DiskShare>()

    private val imageExtensions = RemoteFileTypes.IMAGE_EXTENSIONS
    private val videoExtensions = RemoteFileTypes.VIDEO_EXTENSIONS

    data class SmbFileInfo(
        val name: String,
        val path: String,           // relative path within share
        val isDirectory: Boolean,
        val size: Long,
        val lastModified: Long,     // epoch millis
        val isMedia: Boolean,
        val isVideo: Boolean
    )

    /**
     * List available shares on an SMB server.
     */
    fun listShares(context: Context, host: String): List<String> {
        val config = resolveConfig(context, host) ?: throw SmbException("No config for host: $host")
        val session = getOrCreateSession(config)
        // Use a special share to list shares
        return try {
            // smbj doesn't have a direct listShares API on Session,
            // we connect to IPC$ to enumerate shares
            val transport = session.connection
            // Fallback: try common share names
            // For simplicity, we'll try to connect to well-known shares
            val shareNames = mutableListOf<String>()
            // Try listing via RPC
            try {
                val pipe = session.connectShare("IPC\$") as? com.hierynomus.smbj.share.PipeShare
                // Use the pipe to enumerate shares if available
                pipe?.close()
            } catch (e: Exception) {
                android.util.Log.d("SmbClient", "IPC$ enumeration not available")
            }
            shareNames
        } catch (e: Exception) {
            android.util.Log.e("SmbClient", "Failed to list shares")
            emptyList()
        }
    }

    /**
     * List files and directories in an SMB path.
     */
    fun listFiles(context: Context, host: String, shareName: String, path: String = ""): List<SmbFileInfo> {
        val dirPath = if (path.isBlank()) "" else path.replace('/', '\\').trimEnd('\\')

        try {
            return executeWithRetry(context, host, shareName) { share ->
                val results = mutableListOf<SmbFileInfo>()
                val listing = share.list(dirPath)
                for (info in listing) {
                    val name = info.fileName
                    if (!shouldIncludeEntry(name, info.fileAttributes)) continue

                    val isDir = info.fileAttributes and FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value != 0L

                    val ext = name.substringAfterLast('.', "").lowercase()
                    val isVideoFile = videoExtensions.contains(ext)
                    val isImageFile = imageExtensions.contains(ext)
                    val isMedia = isVideoFile || isImageFile

                    val relativePath = if (dirPath.isBlank()) name else "$dirPath\\$name"

                    results.add(
                        SmbFileInfo(
                            name = name,
                            path = relativePath.replace('\\', '/'),
                            isDirectory = isDir,
                            size = info.endOfFile,
                            lastModified = info.lastWriteTime.toEpochMillis(),
                            isMedia = isMedia,
                            isVideo = isVideoFile
                        )
                    )
                }
                results
            }
        } catch (e: Exception) {
            android.util.Log.e("SmbClient", "Failed to list files")
            throw SmbException("Failed to list files", e)
        }
    }

    /**
     * Returns whether a directory entry should appear in SMB folder listings.
     * Excludes empty names, dot-prefixed entries (`.`, `..`, `.DS_Store`, and macOS `._*`
     * metadata sidecars on shares that do not set the hidden attribute), and hidden entries.
     */
    internal fun shouldIncludeEntry(name: String, fileAttributes: Long): Boolean {
        if (name.isEmpty() || name.startsWith(".")) return false
        return (fileAttributes and FileAttributes.FILE_ATTRIBUTE_HIDDEN.value) == 0L
    }

    /**
     * Open an InputStream for reading an SMB file.
     * Caller is responsible for closing the returned InputStream.
     */
    fun openInputStream(context: Context, host: String, shareName: String, filePath: String): InputStream {
        val file = openFile(context, host, shareName, filePath)
        // smbj's InputStream.close() only discards its buffers. The SMB handle
        // must also be closed, even when Glide stops decoding before EOF.
        return object : FilterInputStream(file.inputStream) {
            private var closed = false

            @Synchronized
            override fun close() {
                if (closed) return
                closed = true
                file.use { super.close() }
            }
        }
    }

    /**
     * Open an SMB file for reading with seek support (for ExoPlayer DataSource).
     * Returns the smbj File object. Caller must close it.
     */
    fun openFile(
        context: Context,
        host: String,
        shareName: String,
        filePath: String
    ): com.hierynomus.smbj.share.File {
        val smbPath = filePath.replace('/', '\\')

        try {
            return executeWithRetry(context, host, shareName) { share ->
                share.openFile(
                    smbPath,
                    EnumSet.of(AccessMask.GENERIC_READ),
                    null,
                    EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE, SMB2ShareAccess.FILE_SHARE_DELETE),
                    SMB2CreateDisposition.FILE_OPEN,
                    null
                )
            }
        } catch (e: Exception) {
            android.util.Log.e("SmbClient", "Failed to open file")
            throw SmbException("Failed to open file", e)
        }
    }

    /**
     * Get file size without opening the full file.
     */
    fun getFileSize(context: Context, host: String, shareName: String, filePath: String): Long {
        val smbPath = filePath.replace('/', '\\')
        return try {
            executeWithRetry(context, host, shareName) { share ->
                val info = share.getFileInformation(smbPath)
                info.standardInformation.endOfFile
            }
        } catch (e: Exception) {
            android.util.Log.e("SmbClient", "Failed to get file size")
            -1L
        }
    }

    /**
     * Rename a file on the SMB share.
     */
    fun rename(
        context: Context,
        host: String,
        shareName: String,
        oldPath: String,
        newPath: String
    ): Boolean {
        val oldSmbPath = oldPath.replace('/', '\\')
        val newSmbPath = newPath.replace('/', '\\')

        return try {
            // Do not replay a rename whose result may have been lost during disconnect.
            getOrCreateShare(context, host, shareName).let { share ->
                val file = share.openFile(
                    oldSmbPath,
                    EnumSet.of(AccessMask.GENERIC_ALL, AccessMask.DELETE),
                    null,
                    EnumSet.of(SMB2ShareAccess.FILE_SHARE_READ, SMB2ShareAccess.FILE_SHARE_WRITE, SMB2ShareAccess.FILE_SHARE_DELETE),
                    SMB2CreateDisposition.FILE_OPEN,
                    null
                )
                try {
                    file.rename(newSmbPath)
                } finally {
                    file.close()
                }
                true
            }
        } catch (e: Exception) {
            android.util.Log.e("SmbClient", "Failed to rename")
            false
        }
    }

    /**
     * Check if a file exists on the SMB share.
     */
    fun fileExists(context: Context, host: String, shareName: String, filePath: String): Boolean {
        val smbPath = filePath.replace('/', '\\')
        return try {
            executeWithRetry(context, host, shareName) { share ->
                share.fileExists(smbPath)
            }
        } catch (e: Exception) {
            false
        }
    }

    /**
     * Test connection to an SMB server, including share access when a share name is configured.
     * Returns true if authentication (and share connect, if configured) succeeds.
     */
    fun testConnection(config: NetworkServerConfig): Boolean {
        var connection: Connection? = null
        var session: Session? = null
        var share: com.hierynomus.smbj.share.Share? = null
        val password = config.connectionPassword()
        return try {
            connection = client.connect(config.host, config.port)
            val authContext = if (config.isGuest) {
                AuthenticationContext.guest()
            } else {
                AuthenticationContext(
                    config.username,
                    password.toCharArray(),
                    ""
                )
            }
            session = connection.authenticate(authContext)
            if (config.share.isNotBlank()) {
                share = session.connectShare(config.share)
            }
            true
        } catch (e: Exception) {
            android.util.Log.e("SmbClient", "Connection test failed")
            false
        } finally {
            try { share?.close() } catch (_: Exception) {}
            try { session?.close() } catch (_: Exception) {}
            try { connection?.close() } catch (_: Exception) {}
        }
    }

    /**
     * Disconnect all connections and clear caches.
     */
    fun disconnectAll() {
        NetworkConfigStore.endSession()
        val sharesToClose = shares.values.toList()
        shares.clear()

        val sessionsToClose = sessions.values.toList()
        sessions.clear()

        val connsToClose = connections.values.toList()
        connections.clear()

        Thread {
            sharesToClose.forEach { try { it.close() } catch (_: Exception) {} }
            sessionsToClose.forEach { try { it.close() } catch (_: Exception) {} }
            connsToClose.forEach { try { it.close() } catch (_: Exception) {} }
        }.start()
    }

    /**
     * Disconnect a specific host (case-insensitive).
     */
    fun disconnect(host: String) {
        NetworkConfigStore.endSession(host)
        val keysToRemove = shares.keys.filter { belongsToHost(it, host) }
        val sharesToClose = keysToRemove.mapNotNull { shares.remove(it) }

        val sessionKeysToRemove = sessions.keys.filter { belongsToHost(it, host) }
        val sessionsToClose = sessionKeysToRemove.mapNotNull { sessions.remove(it) }

        val connectionsToClose = connections.keys.filter { belongsToHost(it, host) }.mapNotNull { connections.remove(it) }

        Thread {
            sharesToClose.forEach { try { it.close() } catch (_: Exception) {} }
            sessionsToClose.forEach { try { it.close() } catch (_: Exception) {} }
            connectionsToClose.forEach { try { it.close() } catch (_: Exception) {} }
        }.start()
    }

    // --- Internal helpers ---

    private fun resolveConfig(context: Context, host: String): NetworkServerConfig? {
        return NetworkConfigStore.getServerByHost(context, host, NetworkServerConfig.PROTOCOL_SMB)
    }

    private fun resolveConfigForShare(
        context: Context,
        host: String,
        shareName: String
    ): NetworkServerConfig? {
        return NetworkConfigStore.getSmbServerForShare(context, host, shareName)
    }

    /**
     * Builds the credential-side cache key component for sessions and shares.
     * Guest entries get a dedicated sentinel so any leftover username text on a guest
     * config cannot share a session with an authenticated account.
     */
    internal fun sessionIdentityKey(config: NetworkServerConfig): String =
        if (config.isGuest) GUEST_IDENTITY else config.username

    internal fun normalizeHost(host: String): String = host.trim().lowercase(Locale.ROOT)

    internal fun connectionKey(host: String): String = normalizeHost(host)

    internal fun sessionKey(config: NetworkServerConfig): String =
        "${normalizeHost(config.host)}|${config.port}|${config.accessId}|${sessionIdentityKey(config)}"

    internal fun shareKey(config: NetworkServerConfig, shareName: String): String =
        "${sessionKey(config)}|${shareName.trim().lowercase(Locale.ROOT)}"

    internal fun belongsToHost(cacheKey: String, host: String): Boolean =
        cacheKey.startsWith("${normalizeHost(host)}|")

    @Synchronized
    private fun getOrCreateConnection(config: NetworkServerConfig): Connection {
        val key = "${connectionKey(config.host)}|${config.port}"
        val existing = connections[key]
        if (existing != null && existing.isConnected) {
            return existing
        }

        // Remove stale connection
        existing?.let {
            connections.remove(key)
            Thread { try { it.close() } catch (_: Exception) {} }.start()
        }

        val connection = client.connect(config.host, config.port)
        connections[key] = connection
        return connection
    }

    @Synchronized
    private fun getOrCreateSession(config: NetworkServerConfig): Session {
        val key = sessionKey(config)
        val existing = sessions[key]
        if (existing != null) {
            try {
                // Check if session is still valid
                if (existing.connection.isConnected) {
                    return existing
                }
            } catch (_: Exception) {
            }
            sessions.remove(key)
            Thread { try { existing.close() } catch (_: Exception) {} }.start()
        }

        val password = config.connectionPassword()
        val connection = getOrCreateConnection(config)
        val authContext = if (config.isGuest) {
            AuthenticationContext.guest()
        } else {
            AuthenticationContext(
                config.username,
                password.toCharArray(),
                ""
            )
        }
        val session = connection.authenticate(authContext)
        sessions[key] = session
        return session
    }

    @Synchronized
    private fun getOrCreateShare(context: Context, host: String, shareName: String): DiskShare {
        val config = resolveConfigForShare(context, host, shareName)
            ?: throw SmbException("No config for host: $host")
        return getOrCreateShareWithConfig(config, shareName)
    }

    @Synchronized
    private fun getOrCreateShareWithConfig(config: NetworkServerConfig, shareName: String): DiskShare {
        val key = shareKey(config, shareName)
        val existing = shares[key]
        if (existing != null) {
            try {
                // Check if share is still valid
                if (existing.isConnected) {
                    return existing
                }
            } catch (_: Exception) {
            }
            shares.remove(key)
            Thread { try { existing.close() } catch (_: Exception) {} }.start()
        }

        val session = getOrCreateSession(config)
        val share = session.connectShare(shareName) as DiskShare
        shares[key] = share
        return share
    }

    private fun <T> executeWithRetry(context: Context, host: String, shareName: String, block: (DiskShare) -> T): T {
        try {
            val share = getOrCreateShare(context, host, shareName)
            return block(share)
        } catch (e: Exception) {
            val msg = e.message ?: ""
            val causeMsg = e.cause?.message ?: ""
            if (msg.contains("closed", ignoreCase = true) || causeMsg.contains("closed", ignoreCase = true) ||
                msg.contains("Connection reset", ignoreCase = true) || causeMsg.contains("Connection reset", ignoreCase = true) ||
                msg.contains("Broken pipe", ignoreCase = true) || causeMsg.contains("Broken pipe", ignoreCase = true)) {
                
                android.util.Log.w("SmbClient", "SMB connection appears stale, retrying...")
                val oneTime = NetworkConfigStore.isTemporary(host, shareName)
                disconnect(host.substringAfterLast('@'))
                if (oneTime) throw e
                val newShare = getOrCreateShare(context, host, shareName)
                return block(newShare)
            }
            throw e
        }
    }

    class SmbException(message: String, cause: Throwable? = null) : Exception(message, cause)
}
