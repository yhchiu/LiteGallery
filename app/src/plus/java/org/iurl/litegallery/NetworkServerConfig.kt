package org.iurl.litegallery

import java.util.UUID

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

    // A saved request retains its connection and edit revision when passed through Glide,
    // the Viewer or Media3. Only the real host in the resolved config reaches the network.
    internal val requestHost by lazy {
        val key = UUID.nameUUIDFromBytes("${id.length}:$id$accessId".toByteArray())
        "lg-$key@$host"
    }

    // Stable across password and display-name edits. A new destination or principal
    // requires explicit reassignment. Neither identifier is an authentication token.
    internal val locationKey by lazy {
        val fields = if (isNfs) listOf(id, protocol, host.lowercase(), export, uid, gid)
            else listOf(id, protocol, host.lowercase(), port, share.lowercase(), isGuest, if (isGuest) "" else username)
        UUID.nameUUIDFromBytes(fields.joinToString("") { "${it.toString().length}:$it" }.toByteArray()).toString()
    }

    internal fun requestUrl(address: String): String {
        val prefix = "$protocol://$host/"
        if (isNfs && export == "/" && address.equals(prefix.dropLast(1), true)) {
            return "$protocol://$requestHost/"
        }
        require(address.startsWith(prefix, ignoreCase = true))
        return "$protocol://$requestHost/" + address.substring(prefix.length)
    }

    internal fun displayUrl(address: String): String {
        val prefix = "$protocol://$requestHost/"
        return if (address.startsWith(prefix)) "$protocol://$host/" + address.substring(prefix.length) else address
    }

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
