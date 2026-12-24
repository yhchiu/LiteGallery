package org.iurl.litegallery

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * Manages persistent storage of network server configurations using SharedPreferences.
 */
object NetworkConfigStore {

    // Legacy name kept on purpose so existing SMB bookmarks survive the rename.
    private const val PREFS_NAME = "smb_servers"
    private const val KEY_SERVERS = "servers_json"
    private const val FIELD_PASSWORD_ENCRYPTED = "passwordEnc"
    private const val FIELD_PASSWORD_LEGACY = "password"

    // Parsed list cache keyed by the raw SharedPreferences JSON string so hot-path
    // lookups (such as SMB thumbnail loads) avoid re-parsing JSON and invoking Keystore.
    private var cachedJson: String? = null
    private var cachedServers: List<NetworkServerConfig> = emptyList()

    @Synchronized
    fun getAllServers(context: Context): List<NetworkServerConfig> {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val rawJson = prefs.getString(KEY_SERVERS, null)
        if (rawJson == null) {
            cachedJson = null
            cachedServers = emptyList()
            return emptyList()
        }
        if (rawJson == cachedJson) {
            return cachedServers
        }

        return try {
            val array = JSONArray(rawJson)
            var foundLegacyPlaintext = false
            val parsed = buildList(array.length()) {
                for (i in 0 until array.length()) {
                    val obj = array.getJSONObject(i)
                    if (obj.optString(FIELD_PASSWORD_LEGACY, "").isNotEmpty()) {
                        foundLegacyPlaintext = true
                    }
                    parseServer(obj)?.let { add(it) }
                }
            }
            cachedJson = rawJson
            cachedServers = parsed
            if (foundLegacyPlaintext) {
                saveServers(context, parsed)
            }
            parsed
        } catch (e: Exception) {
            android.util.Log.e("NetworkConfigStore", "Failed to parse servers", e)
            emptyList()
        }
    }

    @Synchronized
    internal fun clearMemoryCache() {
        cachedJson = null
        cachedServers = emptyList()
    }

    /**
     * The saved server for [host] that uses [protocol], or null. Filtering by protocol
     * matters when a host has both an SMB and an NFS entry: an SMB caller must not
     * receive the NFS config (which carries no share/credentials) or vice versa.
     */
    fun getServerByHost(context: Context, host: String, protocol: String): NetworkServerConfig? {
        return getAllServers(context).find {
            it.protocol == protocol && it.host.equals(host, ignoreCase = true)
        }
    }

    /**
     * Resolves the SMB configuration for [share] on [host]. When multiple saved logins
     * target the same host (for example distinct user accounts and a guest public share),
     * prefer the entry matching [share]; otherwise fall back to any SMB entry for [host].
     */
    fun getSmbServerForShare(context: Context, host: String, share: String): NetworkServerConfig? {
        val smbServersOnHost = getAllServers(context).filter {
            it.protocol == NetworkServerConfig.PROTOCOL_SMB &&
                it.host.equals(host, ignoreCase = true)
        }
        val exactShareMatch = if (share.isNotBlank()) {
            smbServersOnHost.firstOrNull { it.share.equals(share, ignoreCase = true) }
        } else {
            null
        }
        return exactShareMatch ?: smbServersOnHost.firstOrNull()
    }

    fun getServerById(context: Context, id: String): NetworkServerConfig? {
        return getAllServers(context).find { it.id == id }
    }

    fun addServer(context: Context, config: NetworkServerConfig): NetworkServerConfig {
        val configWithId = if (config.id.isBlank()) {
            config.copy(id = UUID.randomUUID().toString())
        } else {
            config
        }
        val servers = getAllServers(context).toMutableList()
        servers.add(configWithId)
        saveServers(context, servers)
        return configWithId
    }

    fun updateServer(context: Context, config: NetworkServerConfig) {
        val servers = getAllServers(context).toMutableList()
        val index = servers.indexOfFirst { it.id == config.id }
        if (index >= 0) {
            servers[index] = config
            saveServers(context, servers)
        }
    }

    fun deleteServer(context: Context, id: String) {
        val servers = getAllServers(context).toMutableList()
        servers.removeAll { it.id == id }
        saveServers(context, servers)
    }

    @Synchronized
    private fun saveServers(context: Context, servers: List<NetworkServerConfig>) {
        val array = JSONArray()
        servers.forEach { config ->
            array.put(serializeServer(config))
        }
        val serialized = array.toString()
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SERVERS, serialized)
            .apply()
        cachedJson = serialized
        cachedServers = servers.toList()
    }

    private fun serializeServer(config: NetworkServerConfig): JSONObject {
        return JSONObject().apply {
            put("id", config.id)
            put("displayName", config.displayName)
            put("host", config.host)
            put("protocol", config.protocol)
            put("share", config.share)
            put("path", config.path)
            put("port", config.port)
            put("username", config.username)
            if (config.password.isEmpty()) {
                put(FIELD_PASSWORD_ENCRYPTED, "")
            } else {
                val encrypted = ServerPasswordCipher.encrypt(config.password)
                if (encrypted != null) {
                    put(FIELD_PASSWORD_ENCRYPTED, encrypted)
                } else {
                    // Preserve credentials if Keystore encryption is unavailable on the device.
                    put(FIELD_PASSWORD_LEGACY, config.password)
                }
            }
            put("isGuest", config.isGuest)
            put("export", config.export)
            put("uid", config.uid)
            put("gid", config.gid)
        }
    }

    private fun parseServer(json: JSONObject): NetworkServerConfig? {
        return try {
            NetworkServerConfig(
                id = json.optString("id", UUID.randomUUID().toString()),
                displayName = json.optString("displayName", ""),
                host = json.optString("host", ""),
                // Entries saved before the NFS feature have no protocol field: they are SMB.
                protocol = json.optString("protocol", NetworkServerConfig.PROTOCOL_SMB),
                share = json.optString("share", ""),
                path = json.optString("path", ""),
                port = json.optInt("port", 445),
                username = json.optString("username", ""),
                password = extractPassword(json),
                isGuest = json.optBoolean("isGuest", false),
                export = json.optString("export", ""),
                uid = json.optInt("uid", 0),
                gid = json.optInt("gid", 0)
            )
        } catch (e: Exception) {
            null
        }
    }

    private fun extractPassword(json: JSONObject): String {
        val encrypted = json.optString(FIELD_PASSWORD_ENCRYPTED, "")
        if (encrypted.isNotEmpty()) {
            return ServerPasswordCipher.decrypt(encrypted).orEmpty()
        }
        return json.optString(FIELD_PASSWORD_LEGACY, "")
    }
}
