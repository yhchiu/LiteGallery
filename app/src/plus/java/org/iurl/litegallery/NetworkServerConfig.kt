package org.iurl.litegallery

/**
 * Data model for a saved network server connection (SMB or NFS).
 */
data class NetworkServerConfig(
    val id: String,           // Unique ID (UUID)
    val displayName: String,  // User-friendly display name
    val host: String,         // IP or hostname
    val protocol: String = PROTOCOL_SMB,
    val share: String = "",   // SMB: the share to connect to
    val path: String = "",    // SMB: the path within the share
    val port: Int = 445,      // SMB port; ignored for NFS (the portmapper decides ports)
    val username: String = "",
    val password: String = "",
    val isGuest: Boolean = false,
    val export: String = "",  // NFS: exported path, e.g. "/volume1/photo"
    val uid: Int = 0,         // NFS: AUTH_UNIX uid
    val gid: Int = 0,         // NFS: AUTH_UNIX gid
    val credential: ServerCredentialState = ServerCredentialState.Empty,
    val accessId: String = "" // Non-secret cache namespace, rotated on edits
) {
    override fun toString() = "NetworkServerConfig(protocol=$protocol)"

    internal fun sameLogin(other: NetworkServerConfig): Boolean =
        host.equals(other.host, ignoreCase = true) && port == other.port &&
            share.equals(other.share, ignoreCase = true) && protocol == other.protocol &&
            username == other.username && isGuest == other.isGuest

    /** Only called on IO when opening an authenticated session or testing an edit. */
    internal fun connectionPassword(): String {
        if (isGuest || isNfs) return ""
        if (password.isNotEmpty()) return password
        return when (val saved = credential) {
            ServerCredentialState.Empty -> ""
            ServerCredentialState.Reenter -> throw ServerStoreException.Locked(id)
            is ServerCredentialState.Encrypted -> ServerPasswordCipher.decrypt(saved.payload)
                ?.takeIf { it.isNotEmpty() } ?: throw ServerStoreException.Locked(id)
        }
    }

    val isAuthenticated: Boolean
        get() = !isGuest && username.isNotBlank()

    val isNfs: Boolean
        get() = protocol == PROTOCOL_NFS

    /** Root browse URL for this server entry. */
    fun rootUrl(): String = if (isNfs) {
        "nfs://$host$export"
    } else if (share.isNotBlank()) {
        "smb://$host/$share" + (if (path.isNotBlank()) "/$path" else "")
    } else {
        "smb://$host"
    }

    companion object {
        const val PROTOCOL_SMB = "smb"
        const val PROTOCOL_NFS = "nfs"
    }
}
