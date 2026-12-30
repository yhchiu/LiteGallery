package org.iurl.litegallery

import java.util.UUID

/** Relative to the SMB share or the selected NFS export, including the empty root. */
internal data class NasShortcut(
    val id: String,
    val serverId: String,
    val protocol: String,
    val location: String,
    val path: String,
    val label: String
) {
    init {
        require(id.isNotBlank() && serverId.isNotBlank() && location.isNotBlank())
        require(protocol == NetworkServerConfig.PROTOCOL_NFS || protocol == NetworkServerConfig.PROTOCOL_SMB)
        require(validRelative(path) && label.isNotBlank())
    }

    fun matches(server: NetworkServerConfig) = server.id == serverId && server.protocol == protocol &&
        server.locationKey == location && server.hasRoot()

    fun url(server: NetworkServerConfig): String {
        require(matches(server))
        return if (server.isNfs) NfsPath.toUrl(server.host, server.export + if (path.isEmpty()) "" else "/$path")
        else SmbPath.toUrl(server.host, server.share, path)
    }

    fun reassign(server: NetworkServerConfig): NasShortcut {
        require(server.hasRoot() && protocol == server.protocol)
        return copy(serverId = server.id, location = server.locationKey)
    }

    override fun toString() = "NasShortcut(protocol=$protocol)"

    companion object {
        fun validRelative(value: String): Boolean = value.isEmpty() ||
            ('\\' !in value && '\u0000' !in value && value.split('/').none { it.isEmpty() || it == "." || it == ".." })

        fun relative(server: NetworkServerConfig, url: String): String? {
            if (!server.hasRoot()) return null
            val value = if (server.isNfs) {
                val nfs = NfsPath.parse(url) ?: return null
                if (!nfs.host.equals(server.host, true)) return null
                nfs.innerPath(server.export)?.removePrefix("/") ?: return null
            } else {
                val smb = SmbPath.parse(url) ?: return null
                if (!smb.host.equals(server.host, true) || !smb.share.equals(server.share, true)) return null
                smb.path
            }
            return value.takeIf(::validRelative)
        }

        fun create(server: NetworkServerConfig, url: String, label: String) = NasShortcut(
            UUID.randomUUID().toString(), server.id, server.protocol, server.locationKey,
            requireNotNull(relative(server, url)), label.trim()
        )
    }
}

internal fun NetworkServerConfig.hasRoot(): Boolean {
    if (id.isBlank() || host.isBlank() || '@' in host || '/' in host) return false
    return if (isNfs) export.startsWith("/") && NasShortcut.validRelative(export.removePrefix("/"))
    else share.isNotBlank() && '/' !in share && NasShortcut.validRelative(share)
}
