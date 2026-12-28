package org.iurl.litegallery

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.util.UUID

/** Codec for smb_servers/servers_json. The legacy password field is input-only. */
internal object StoredServerRecord {
    private const val LEGACY = "password"
    private const val ENCRYPTED = "passwordEnc"
    private const val REENTER = "needsPassword"

    fun prepare(input: NetworkServerConfig, existing: NetworkServerConfig?): NetworkServerConfig {
        require(input.host.isNotBlank() && '@' !in input.host && '/' !in input.host)
        val credential = when {
            input.isGuest || input.isNfs -> ServerCredentialState.Empty
            input.password.isNotEmpty() -> encrypt(input.password) ?: throw ServerStoreException.Encryption()
            input.credential == ServerCredentialState.Empty -> ServerCredentialState.Empty
            existing != null && existing.sameLogin(input) && existing.credential == input.credential ->
                existing.credential
            else -> throw ServerStoreException.Locked(input.id)
        }
        return input.copy(password = "", credential = credential, accessId = UUID.randomUUID().toString())
    }

    private fun encrypt(password: String): ServerCredentialState.Encrypted? {
        val encoded = ServerPasswordCipher.encrypt(password) ?: return null
        if (ServerPasswordCipher.decrypt(encoded) != password) return null
        return ServerCredentialState.Encrypted(encoded)
    }

    fun encode(servers: List<NetworkServerConfig>): String = JSONArray().apply {
        for (server in servers) {
            check(server.password.isEmpty())
            put(JSONObject().apply {
                put("id", server.id)
                put("accessId", server.accessId)
                put("displayName", server.displayName)
                put("host", server.host)
                put("protocol", server.protocol)
                put("share", server.share)
                put("path", server.path)
                put("port", server.port)
                put("username", server.username)
                when (val state = server.credential) {
                    ServerCredentialState.Empty -> put(ENCRYPTED, "")
                    is ServerCredentialState.Encrypted -> put(ENCRYPTED, state.payload)
                    ServerCredentialState.Reenter -> put(REENTER, true)
                }
                put("isGuest", server.isGuest)
                put("export", server.export)
                put("uid", server.uid)
                put("gid", server.gid)
            })
        }
    }.toString()

    data class Decoded(val servers: List<NetworkServerConfig>, val migrate: Boolean)

    fun decode(raw: String): Decoded {
        try {
            val tokenizer = JSONTokener(raw)
            val rows = tokenizer.nextValue() as JSONArray
            require(tokenizer.nextClean() == 0.toChar())
            val ids = HashSet<String>()
            var migrate = false
            val servers = List(rows.length()) { index ->
                val row = rows.getJSONObject(index)
                val id = row.string("id", UUID.randomUUID().toString())
                require(id.isNotBlank() && ids.add(id))
                val host = row.string("host")
                require(host.isNotBlank() && '@' !in host && '/' !in host)
                val protocol = row.string("protocol", NetworkServerConfig.PROTOCOL_SMB)
                require(protocol == NetworkServerConfig.PROTOCOL_NFS || protocol == NetworkServerConfig.PROTOCOL_SMB)
                val guest = row.boolean("isGuest")
                val ignored = guest || protocol == NetworkServerConfig.PROTOCOL_NFS
                val old = row.string(LEGACY)
                val encoded = row.string(ENCRYPTED)
                val needsPassword = row.boolean(REENTER)
                if (row.has(LEGACY) || !row.has("id") || ignored && encoded.isNotEmpty()) migrate = true
                val credential = when {
                    ignored -> ServerCredentialState.Empty
                    encoded.isNotEmpty() -> ServerCredentialState.Encrypted(encoded)
                    needsPassword || (row.has(ENCRYPTED) && old.isNotEmpty()) -> ServerCredentialState.Reenter
                    old.isNotEmpty() -> encrypt(old) ?: ServerCredentialState.Reenter
                    row.has(ENCRYPTED) || row.has(LEGACY) -> ServerCredentialState.Empty
                    else -> ServerCredentialState.Reenter
                }
                NetworkServerConfig(
                    id = id, displayName = row.string("displayName"), host = host, protocol = protocol,
                    share = row.string("share"), path = row.string("path"),
                    port = row.integer("port", 445).also { require(it in 1..65535) },
                    username = row.string("username"), isGuest = guest, export = row.string("export"),
                    uid = row.integer("uid"), gid = row.integer("gid"), credential = credential,
                    accessId = row.string("accessId", id).also { require(it.isNotBlank()) }
                )
            }
            return Decoded(servers, migrate)
        } catch (_: Exception) {
            throw ServerStoreException.Corrupt()
        }
    }

    // JSONObject.optString would silently coerce a damaged credential to "null" or a number.
    private fun JSONObject.string(key: String, fallback: String = "") =
        if (has(key)) get(key) as String else fallback

    private fun JSONObject.boolean(key: String) = has(key) && get(key) as Boolean

    private fun JSONObject.integer(key: String, fallback: Int = 0) =
        if (has(key)) get(key) as Int else fallback
}
