package org.iurl.litegallery

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import java.util.UUID

/** All read/modify/commit operations are serialized. Only encrypted descriptors are cached. */
object NetworkConfigStore {
    private const val PREFS_NAME = "smb_servers"
    private const val KEY_SERVERS = "servers_json"

    private var cachedPreferences: SharedPreferences? = null
    private var cachedServers: List<NetworkServerConfig> = emptyList()
    private var blocked: SharedPreferences? = null
    @Volatile
    internal var imageCacheScope: String = ""
        private set

    private var selectedId: String? = null
    private var temporary: NetworkServerConfig? = null

    private fun preferences(context: Context): SharedPreferences {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        if (blocked === prefs) throw ServerStoreException.WriteFailed()
        return prefs
    }

    private fun read(prefs: SharedPreferences): String = try {
        prefs.getString(KEY_SERVERS, null) ?: "[]"
    } catch (_: ClassCastException) {
        throw ServerStoreException.Corrupt()
    }

    /** Home must not load the Keystore, migrate settings or retain legacy JSON. */
    @Synchronized
    fun serverCount(context: Context): Int = try {
        val prefs = preferences(context)
        when {
            prefs === cachedPreferences -> cachedServers.size
            !prefs.contains(KEY_SERVERS) -> 0
            else -> JSONArray(read(prefs)).length()
        }
    } catch (_: Exception) {
        0
    }

    /** Called on IO. A legacy migration must commit before callers can use its results. */
    @Synchronized
    fun getAllServers(context: Context): List<NetworkServerConfig> {
        val prefs = preferences(context)
        // The store is the sole writer. Share its descriptors between thumbnail requests.
        return if (prefs === cachedPreferences) cachedServers else reload(context)
    }

    /** Re-read and validate on entry and before mutations. Never cache the raw JSON. */
    @Synchronized
    internal fun reload(context: Context): List<NetworkServerConfig> {
        val prefs = preferences(context)
        cachedPreferences = null
        cachedServers = emptyList()
        val decoded = StoredServerRecord.decode(read(prefs))
        if (imageCacheScope.isEmpty()) imageCacheScope = UUID.randomUUID().toString()
        if (decoded.migrate) {
            commit(prefs, decoded.servers)
        } else {
            cachedPreferences = prefs
            cachedServers = decoded.servers
        }
        return cachedServers
    }

    @Synchronized
    internal fun clearMemoryCache() {
        cachedPreferences = null
        cachedServers = emptyList()
        endSession()
    }

    @Synchronized
    internal fun reset(context: Context) {
        commit(preferences(context), emptyList())
        endSession()
    }

    @Synchronized
    internal fun select(id: String?) {
        imageCacheScope = cachedServers.find { it.id == id }?.accessId ?: UUID.randomUUID().toString()
        selectedId = id
        temporary = null
    }

    @Synchronized
    internal fun useOnce(config: NetworkServerConfig) {
        require(!config.isNfs && config.share.isNotBlank())
        selectedId = null
        imageCacheScope = UUID.randomUUID().toString()
        temporary = config.copy(id = "", accessId = imageCacheScope,
            password = if (config.isGuest) "" else config.password)
    }

    @Synchronized
    internal fun endSession(host: String? = null): String? {
        val previous = temporary
        if (host != null && previous?.host?.equals(host, ignoreCase = true) != true) return null
        imageCacheScope = UUID.randomUUID().toString()
        temporary = null
        selectedId = null
        return previous?.host
    }

    @Synchronized
    internal fun isTemporary(host: String, share: String): Boolean =
        temporary?.let { it.host.equals(host, true) && it.share.equals(share, true) } == true

    @Synchronized
    fun getServerByHost(context: Context, host: String, protocol: String): NetworkServerConfig? {
        val entries = getAllServers(context).filter { it.protocol == protocol && it.host.equals(host, true) }
        return entries.find { it.id == selectedId } ?: entries.singleOrNull()
    }

    @Synchronized
    fun getSmbServerForShare(context: Context, host: String, share: String): NetworkServerConfig? {
        val entries = getAllServers(context)
        if (isTemporary(host, share)) return temporary
        val candidates = entries.filter { !it.isNfs && it.host.equals(host, true) }
        val matches = candidates.filter { it.share.equals(share, true) }
            .ifEmpty { candidates.filter { it.share.isBlank() } }
        return matches.find { it.id == selectedId }
            ?: matches.firstOrNull()?.takeIf { first -> matches.all { it.accessId == first.accessId } }
    }

    @Synchronized
    internal fun resolveExport(context: Context, host: String, fullPath: String): NetworkServerConfig? {
        val servers = getAllServers(context).filter { it.isNfs && it.host.equals(host, true) }
        val export = NfsPath.matchExport(servers.map { it.export }, fullPath) ?: return null
        val matches = servers.filter { it.export == export }
        return matches.find { it.id == selectedId } ?: matches.singleOrNull()
    }

    fun getServerById(context: Context, id: String): NetworkServerConfig? =
        getAllServers(context).find { it.id == id }

    @Synchronized
    fun addServer(context: Context, config: NetworkServerConfig): NetworkServerConfig {
        val servers = reload(context)
        val id = config.id.ifBlank { UUID.randomUUID().toString() }
        if (servers.any { it.id == id }) throw ServerStoreException.Conflict()
        val saved = StoredServerRecord.prepare(config.copy(id = id), null)
        commit(preferences(context), servers + saved)
        return saved
    }

    /** A bookmark may reuse opaque ciphertext only within the original login and share. */
    @Synchronized
    internal fun addBookmark(context: Context, source: NetworkServerConfig, name: String, path: String) {
        val servers = reload(context)
        val current = servers.singleOrNull { it == source } ?: throw ServerStoreException.Conflict()
        if (current.isNfs || current.credential == ServerCredentialState.Reenter) {
            throw ServerStoreException.Locked(current.id)
        }
        val saved = current.copy(id = UUID.randomUUID().toString(), displayName = name, path = path)
        commit(preferences(context), servers + saved)
    }

    @Synchronized
    fun updateServer(context: Context, config: NetworkServerConfig): NetworkServerConfig {
        val servers = reload(context).toMutableList()
        val index = servers.indexOfFirst { it.id == config.id }
        if (index < 0) throw ServerStoreException.Conflict()
        val existing = servers[index]
        if (config.accessId.isNotEmpty() && config.accessId != existing.accessId) {
            throw ServerStoreException.Conflict()
        }
        val saved = StoredServerRecord.prepare(config, existing)
        servers[index] = saved
        commit(preferences(context), servers)
        endSession(existing.host)
        return saved
    }

    @Synchronized
    fun deleteServer(context: Context, id: String) {
        val servers = reload(context).toMutableList()
        val index = servers.indexOfFirst { it.id == id }
        if (index < 0) throw ServerStoreException.Conflict()
        val removed = servers.removeAt(index)
        commit(preferences(context), servers)
        endSession(removed.host)
        if (selectedId == id) selectedId = null
    }

    private fun commit(prefs: SharedPreferences, servers: List<NetworkServerConfig>) {
        val raw = StoredServerRecord.encode(servers)
        val success = try {
            prefs.edit().putString(KEY_SERVERS, raw).commit()
        } catch (_: Exception) {
            false
        }
        if (!success) {
            // SharedPreferences may already serve the failed value from RAM. A cache
            // clear cannot restore disk truth. Block this instance until process restart.
            blocked = prefs
            clearMemoryCache()
            throw ServerStoreException.WriteFailed()
        }
        imageCacheScope = UUID.randomUUID().toString()
        cachedPreferences = prefs
        cachedServers = servers
    }
}
