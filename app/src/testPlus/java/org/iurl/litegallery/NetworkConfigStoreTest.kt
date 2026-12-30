package org.iurl.litegallery

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.assertThrows
import org.json.JSONArray
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class NetworkConfigStoreTest {

    private lateinit var context: Context
    private val defaultKeySupplier = ServerPasswordCipher.secretKeySupplier

    private fun testKey(seed: Int) =
        SecretKeySpec(ByteArray(32) { idx -> (idx + seed).toByte() }, "AES")

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        ServerPasswordCipher.secretKeySupplier = { testKey(0) }
        clearStore()
    }

    @After
    fun tearDown() {
        clearStore()
        ServerPasswordCipher.secretKeySupplier = defaultKeySupplier
    }

    private fun rawStoredJson(): String =
        context.getSharedPreferences("smb_servers", Context.MODE_PRIVATE)
            .getString("servers_json", "")
            .orEmpty()

    @Test
    fun addServer_generatesIdAndPersistsFields() {
        val saved = NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "",
                displayName = "NAS",
                host = "nas.local",
                share = "Photos",
                path = "Trips",
                port = 1445,
                username = "arthur",
                password = "secret"
            )
        )

        assertNotEquals("", saved.id)
        assertTrue(saved.isAuthenticated)
        assertEquals(saved, NetworkConfigStore.getServerById(context, saved.id))
    }

    @Test
    fun getServerByHost_matchesIgnoringCase() {
        val saved = NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(id = "one", displayName = "NAS", host = "NAS.LOCAL", isGuest = true)
        )

        assertEquals(
            saved,
            NetworkConfigStore.getServerByHost(context, "nas.local", NetworkServerConfig.PROTOCOL_SMB)
        )
    }

    @Test
    fun getServerByHost_withProtocol_returnsConfigOfThatProtocolIgnoringCase() {
        // NFS entry saved first, SMB entry second, on the same host. The SMB-filtered
        // lookup must return the SMB config, not the NFS one that was stored earlier.
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "nfs", displayName = "NFS", host = "nas.local",
                protocol = NetworkServerConfig.PROTOCOL_NFS, export = "/volume1/photo"
            )
        )
        val smb = NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "smb", displayName = "SMB", host = "nas.local",
                share = "Photos", username = "bob", password = "pw"
            )
        )

        val resolved = NetworkConfigStore.getServerByHost(
            context, "NAS.LOCAL", NetworkServerConfig.PROTOCOL_SMB
        )

        assertEquals(smb, resolved)
        assertEquals(NetworkServerConfig.PROTOCOL_SMB, resolved?.protocol)
    }

    @Test
    fun getServerByHost_withProtocol_returnsNullWhenNoConfigOfThatProtocol() {
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "nfs", displayName = "NFS", host = "nas.local",
                protocol = NetworkServerConfig.PROTOCOL_NFS, export = "/volume1/photo"
            )
        )

        assertNull(
            NetworkConfigStore.getServerByHost(
                context, "nas.local", NetworkServerConfig.PROTOCOL_SMB
            )
        )
    }

    @Test
    fun updateServer_replacesMatchingIdOnly() {
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(id = "one", displayName = "Old", host = "one.local")
        )
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(id = "two", displayName = "Other", host = "two.local")
        )

        NetworkConfigStore.updateServer(
            context,
            NetworkServerConfig(id = "one", displayName = "New", host = "one.local", share = "Media")
        )

        assertEquals("New", NetworkConfigStore.getServerById(context, "one")?.displayName)
        assertEquals("Media", NetworkConfigStore.getServerById(context, "one")?.share)
        assertEquals("Other", NetworkConfigStore.getServerById(context, "two")?.displayName)
    }

    @Test
    fun deleteServer_removesMatchingIdOnly() {
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(id = "one", displayName = "One", host = "one.local")
        )
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(id = "two", displayName = "Two", host = "two.local")
        )

        NetworkConfigStore.deleteServer(context, "one")

        assertNull(NetworkConfigStore.getServerById(context, "one"))
        assertNotNull(NetworkConfigStore.getServerById(context, "two"))
    }

    @Test
    fun malformedJsonBlocksReadingAndWritingUntilExplicitReset() {
        context.getSharedPreferences("smb_servers", Context.MODE_PRIVATE)
            .edit()
            .putString("servers_json", "{not json")
            .commit()

        assertThrows(ServerStoreException.Corrupt::class.java) { NetworkConfigStore.getAllServers(context) }
        assertThrows(ServerStoreException.Corrupt::class.java) { NetworkConfigStore.addServer(context, login) }
        assertEquals("{not json", rawStoredJson())
        NetworkConfigStore.reset(context)
        assertTrue(NetworkConfigStore.getAllServers(context).isEmpty())
    }

    @Test
    fun getAllServers_parsesLegacyEntriesWithoutProtocolAsSmb() {
        context.getSharedPreferences("smb_servers", Context.MODE_PRIVATE)
            .edit()
            .putString(
                "servers_json",
                """[{"id":"legacy","displayName":"NAS","host":"nas.local","share":"Photos",""" +
                    """"path":"","port":445,"username":"u","password":"p","isGuest":false}]"""
            )
            .commit()

        val servers = NetworkConfigStore.getAllServers(context)

        assertEquals(1, servers.size)
        assertEquals(NetworkServerConfig.PROTOCOL_SMB, servers[0].protocol)
        assertEquals("", servers[0].export)
        assertEquals(0, servers[0].uid)
        assertEquals(0, servers[0].gid)
    }

    @Test
    fun addServer_roundTripsNfsFields() {
        val saved = NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "",
                displayName = "NAS NFS",
                host = "nas.local",
                protocol = NetworkServerConfig.PROTOCOL_NFS,
                export = "/volume1/photo",
                uid = 1000,
                gid = 100
            )
        )

        val loaded = NetworkConfigStore.getServerById(context, saved.id)

        assertEquals(NetworkServerConfig.PROTOCOL_NFS, loaded?.protocol)
        assertEquals("/volume1/photo", loaded?.export)
        assertEquals(1000, loaded?.uid)
        assertEquals(100, loaded?.gid)
        assertEquals(true, loaded?.isNfs)
    }

    @Test
    fun rootUrl_buildsProtocolSpecificRoot() {
        assertEquals(
            "nfs://nas.local/volume1/photo",
            NetworkServerConfig(
                id = "a", displayName = "", host = "nas.local",
                protocol = NetworkServerConfig.PROTOCOL_NFS, export = "/volume1/photo"
            ).rootUrl()
        )
        assertEquals(
            "smb://nas.local/Photos/Trips",
            NetworkServerConfig(
                id = "b", displayName = "", host = "nas.local", share = "Photos", path = "Trips"
            ).rootUrl()
        )
        assertEquals(
            "smb://nas.local",
            NetworkServerConfig(id = "c", displayName = "", host = "nas.local").rootUrl()
        )
    }

    @Test
    fun addServer_encryptsPasswordAtRestAndRestoresAfterCacheClear() {
        val saved = NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "enc-1",
                displayName = "NAS",
                host = "nas.example",
                share = "Photos",
                username = "alice",
                password = "top-secret-value"
            )
        )

        assertFalse(rawStoredJson().contains("top-secret-value"))

        NetworkConfigStore.clearMemoryCache()
        assertEquals("top-secret-value", NetworkConfigStore.getServerById(context, saved.id)?.connectionPassword())
    }

    @Test
    fun getAllServers_migratesLegacyPlaintextPasswordsToEncryptedStorage() {
        context.getSharedPreferences("smb_servers", Context.MODE_PRIVATE)
            .edit()
            .putString(
                "servers_json",
                """[{"id":"old","displayName":"NAS","host":"nas.example","share":"Photos",""" +
                    """"path":"","port":445,"username":"alice","password":"legacy-pass","isGuest":false}]"""
            )
            .commit()

        val loaded = NetworkConfigStore.getAllServers(context)

        assertEquals("", loaded.single().password)
        assertEquals("legacy-pass", loaded.single().connectionPassword())
        assertFalse(rawStoredJson().contains("legacy-pass"))

        NetworkConfigStore.clearMemoryCache()
        assertEquals("legacy-pass", NetworkConfigStore.getServerById(context, "old")?.connectionPassword())
    }

    @Test
    fun encryptionFailureNeverWritesOrOverwritesAPassword() {
        val saved = NetworkConfigStore.addServer(context, login)
        val before = rawStoredJson()
        ServerPasswordCipher.secretKeySupplier = { error("unavailable") }
        assertThrows(ServerStoreException.Encryption::class.java) {
            NetworkConfigStore.addServer(context, login.copy(id = "new"))
        }
        assertThrows(ServerStoreException.Encryption::class.java) {
            NetworkConfigStore.updateServer(context, saved.copy(password = "replacement"))
        }
        assertEquals(before, rawStoredJson())
        assertFalse(before.contains("private-test"))
    }

    @Test
    fun failedDecryptionNeverBecomesAnEmptyPassword() {
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "restored",
                displayName = "NAS",
                host = "nas.example",
                username = "alice",
                password = "secret"
            )
        )
        ServerPasswordCipher.secretKeySupplier = { testKey(9) }
        NetworkConfigStore.clearMemoryCache()

        val loaded = NetworkConfigStore.getServerById(context, "restored")

        assertEquals("nas.example", loaded?.host)
        assertThrows(ServerStoreException.Locked::class.java) { loaded!!.connectionPassword() }
        val cipher = JSONArray(rawStoredJson()).getJSONObject(0).getString("passwordEnc")
        NetworkConfigStore.addServer(context, login.copy(id = "other", isGuest = true))
        assertEquals(cipher, JSONArray(rawStoredJson()).getJSONObject(0).getString("passwordEnc"))
        ServerPasswordCipher.secretKeySupplier = { testKey(0) }
        assertEquals("secret", NetworkConfigStore.getServerById(context, "restored")!!.connectionPassword())
    }

    @Test
    fun getAllServers_reusesCachedListWithoutReinvokingCipher() {
        var keyLoads = 0
        ServerPasswordCipher.secretKeySupplier = {
            keyLoads++
            testKey(0)
        }
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "cached",
                displayName = "NAS",
                host = "nas.example",
                username = "alice",
                password = "secret"
            )
        )
        val loadsAfterSave = keyLoads

        repeat(5) {
            assertEquals("", NetworkConfigStore.getAllServers(context).single().password)
        }

        assertEquals(loadsAfterSave, keyLoads)
    }

    @Test
    fun getSmbServerForShareNeverGuessesAnotherAccount() {
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "nfs",
                displayName = "NFS",
                host = "192.0.2.10",
                protocol = NetworkServerConfig.PROTOCOL_NFS,
                export = "/export/media"
            )
        )
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "alice",
                displayName = "Alice",
                host = "192.0.2.10",
                share = "Alice",
                username = "alice",
                password = "pw1"
            )
        )
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "bob",
                displayName = "Bob",
                host = "192.0.2.10",
                share = "Bob",
                username = "bob",
                password = "pw2"
            )
        )
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "pub",
                displayName = "Public",
                host = "192.0.2.10",
                share = "Public",
                isGuest = true
            )
        )

        assertEquals("alice", NetworkConfigStore.getSmbServerForShare(context, "192.0.2.10", "Alice")?.id)
        assertEquals("bob", NetworkConfigStore.getSmbServerForShare(context, "192.0.2.10", "bob")?.id)
        assertEquals("pub", NetworkConfigStore.getSmbServerForShare(context, "192.0.2.10", "PUBLIC")?.id)
        assertNull(NetworkConfigStore.getSmbServerForShare(context, "192.0.2.10", "OtherShare"))
        assertNull(NetworkConfigStore.getSmbServerForShare(context, "other.example", "Photos"))
    }

    @Test
    fun sessionIdentityKey_isolatesGuestFromLeftoverUsername() {
        val named = NetworkServerConfig(id = "u", displayName = "", host = "nas.example", username = "alice")
        val guest = named.copy(id = "g", isGuest = true)

        assertEquals("alice", SmbClient.sessionIdentityKey(named))
        assertNotEquals(SmbClient.sessionIdentityKey(named), SmbClient.sessionIdentityKey(guest))
    }

    private val login = NetworkServerConfig("one", "test", "nas.local", share = "photos",
        username = "user", password = "private-test")

    private fun seed(rows: String) {
        context.getSharedPreferences("smb_servers", Context.MODE_PRIVATE)
            .edit().putString("servers_json", rows).commit()
    }

    @Test
    fun homeCountNeverMigratesAndUnavailableKeyRemovesLegacySecretOnlyOnOpen() {
        val old = """[{"id":"a","host":"nas","password":"private-test"}]"""
        seed(old)
        var loads = 0
        ServerPasswordCipher.secretKeySupplier = { loads++; null }
        assertEquals(1, NetworkConfigStore.serverCount(context))
        assertEquals(0, loads)
        assertEquals(old, rawStoredJson())
        val saved = NetworkConfigStore.getAllServers(context).single()
        assertEquals("nas", saved.host)
        assertEquals(ServerCredentialState.Reenter, saved.credential)
        assertFalse(rawStoredJson().contains("private-test"))
        assertFalse(JSONArray(rawStoredJson()).getJSONObject(0).has("password"))
        NetworkConfigStore.clearMemoryCache()
        assertThrows(ServerStoreException.Locked::class.java) {
            NetworkConfigStore.getAllServers(context).single().connectionPassword()
        }
    }

    @Test
    fun ciphertextWinsEvenIfDamagedAndPlaintextIsPresent() {
        seed("""[{"id":"one","host":"nas","password":"private-test","passwordEnc":"bad"}]""")
        val config = NetworkConfigStore.getAllServers(context).single()
        assertThrows(ServerStoreException.Locked::class.java) { config.connectionPassword() }
        assertFalse(rawStoredJson().contains("private-test"))
        assertEquals("bad", JSONArray(rawStoredJson()).getJSONObject(0).getString("passwordEnc"))
    }

    @Test
    fun invalidRowsAreNotDroppedDuringMigration() {
        val legacy = """{"id":"one","host":"nas","password":"private-test"}"""
        for (bad in listOf(legacy, "null", """{"host":""}""", """{"host":"nas","passwordEnc":42}""")) {
            val raw = "[$legacy,$bad]"
            seed(raw)
            assertThrows(ServerStoreException.Corrupt::class.java) { NetworkConfigStore.getAllServers(context) }
            assertEquals(raw, rawStoredJson())
        }
    }

    @Test
    fun editsKeepTheCiphertextUnlessExplicitlyReplacedOrCleared() {
        val saved = NetworkConfigStore.addServer(context, login)
        val before = JSONArray(rawStoredJson()).getJSONObject(0).getString("passwordEnc")
        ServerPasswordCipher.secretKeySupplier = { throw AssertionError("no encryption needed") }
        val edited = NetworkConfigStore.updateServer(context, saved.copy(displayName = "changed"))
        assertEquals(before, JSONArray(rawStoredJson()).getJSONObject(0).getString("passwordEnc"))
        assertThrows(ServerStoreException.Locked::class.java) {
            NetworkConfigStore.updateServer(context, edited.copy(host = "other"))
        }
        NetworkConfigStore.updateServer(context, edited.copy(credential = ServerCredentialState.Empty))
        assertEquals("", NetworkConfigStore.getAllServers(context).single().connectionPassword())
        assertFalse(rawStoredJson().contains(before))
    }

    @Test
    fun guestAndNfsDoNotKeepStrayPasswords() {
        ServerPasswordCipher.secretKeySupplier = { throw AssertionError("no key required") }
        NetworkConfigStore.addServer(context, login.copy(isGuest = true))
        NetworkConfigStore.addServer(context, login.copy(id = "two", protocol = "nfs", export = "/share"))
        assertTrue(NetworkConfigStore.getAllServers(context).all { it.connectionPassword().isEmpty() })
        assertFalse(rawStoredJson().contains("private-test"))
    }

    @Test
    fun concurrentAddsDoNotLoseRecords() {
        val pool = java.util.concurrent.Executors.newFixedThreadPool(4)
        try {
            (1..12).map { i -> pool.submit {
                NetworkConfigStore.addServer(context, login.copy(id = i.toString(), isGuest = true))
            } }.forEach { it.get() }
            NetworkConfigStore.clearMemoryCache()
            assertEquals(12, NetworkConfigStore.getAllServers(context).map { it.id }.toSet().size)
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun commitReturningFalseBlocksEvenAfterMemoryCacheClear() {
        val prefs = context.getSharedPreferences("smb_servers", Context.MODE_PRIVATE)
        val failing = object : SharedPreferences by prefs {
            override fun edit(): SharedPreferences.Editor {
                val real = prefs.edit()
                return object : SharedPreferences.Editor by real {
                    override fun putString(key: String?, value: String?): SharedPreferences.Editor {
                        real.putString(key, value)
                        return this
                    }
                    override fun commit(): Boolean {
                        // Model a failed commit whose changed value is still visible in memory.
                        real.apply()
                        return false
                    }
                }
            }
        }
        val wrapped = object : ContextWrapper(context) {
            override fun getSharedPreferences(name: String?, mode: Int) = failing
        }
        seed("""[{"id":"old","host":"nas","password":"private-test"}]""")
        assertThrows(ServerStoreException.WriteFailed::class.java) {
            NetworkConfigStore.getAllServers(wrapped)
        }
        NetworkConfigStore.clearMemoryCache()
        assertThrows(ServerStoreException.WriteFailed::class.java) { NetworkConfigStore.getAllServers(wrapped) }
        assertThrows(ServerStoreException.WriteFailed::class.java) { NetworkConfigStore.addServer(wrapped, login) }
        assertEquals(0, NetworkConfigStore.serverCount(wrapped))
    }

    @Test
    fun temporaryLoginIsBoundToShareAndNeverPersisted() {
        NetworkConfigStore.useOnce(login)
        val temporary = NetworkConfigStore.getSmbServerForShare(context, "nas.local", "PHOTOS")
        assertEquals("private-test", temporary?.connectionPassword())
        assertNull(NetworkConfigStore.getSmbServerForShare(context, "nas.local", "other"))
        assertFalse(temporary.toString().contains("private-test"))
        assertTrue(rawStoredJson().isBlank())
        SmbClient.disconnect(login.host)
        assertNull(NetworkConfigStore.getSmbServerForShare(context, "nas.local", "photos"))
    }

    @Test
    fun ambiguityRequiresExplicitSelectionAndChangesCacheKeys() {
        val a = NetworkConfigStore.addServer(context, login)
        val b = NetworkConfigStore.addServer(context, login.copy(id = "two", username = "second"))
        assertNull(NetworkConfigStore.getSmbServerForShare(context, a.host, a.share))
        NetworkConfigStore.select(b.id)
        assertEquals(b, NetworkConfigStore.getSmbServerForShare(context, a.host, a.share))
        val scope = NetworkConfigStore.imageCacheScope
        NetworkConfigStore.select(a.id)
        assertNotEquals(scope, NetworkConfigStore.imageCacheScope)
        val updated = NetworkConfigStore.updateServer(context, a.copy(password = "new"))
        assertNotEquals(SmbClient.sessionKey(a), SmbClient.sessionKey(updated))
    }

    @Test
    fun legacyBookmarksLoadWithoutRewritingCredentialsOrMergingConnections() {
        val server = NetworkConfigStore.addServer(context, login)
        val legacy = server.copy(id = "bookmark", displayName = "Trips", path = "Trips")
        val encoded = StoredServerRecord.encode(listOf(server, legacy))
        context.getSharedPreferences("smb_servers", Context.MODE_PRIVATE)
            .edit().putString("servers_json", encoded).commit()
        ServerPasswordCipher.secretKeySupplier = { throw AssertionError("no key access") }
        assertEquals(listOf(server, legacy), NetworkConfigStore.reload(context))
        assertEquals(encoded, rawStoredJson())
        assertNotEquals(server.requestHost, legacy.requestHost)
        assertEquals(legacy, NetworkConfigStore.getSmbServerForShare(context, legacy.requestHost, legacy.share))
    }

    @Test
    fun settingsExportDoesNotIncludeSavedServersOrCredentials() {
        NetworkConfigStore.addServer(context, login)
        val stream = java.io.ByteArrayOutputStream()
        assertTrue(SettingsExportImportHelper(context).exportSettings(stream))
        val output = stream.toString("UTF-8")
        assertFalse(output.contains("private-test"))
        assertFalse(output.contains("nas.local"))
        assertFalse(output.contains("passwordEnc"))
        assertFalse(output.contains("servers_json"))
    }

    @Test
    fun interruptedUpdateCannotEraseAnotherEditorsPassword() {
        val original = NetworkConfigStore.addServer(context, login)
        val replacement = NetworkConfigStore.updateServer(context, original.copy(password = "replacement"))
        assertThrows(ServerStoreException.Conflict::class.java) {
            NetworkConfigStore.updateServer(context, original.copy(displayName = "old edit"))
        }
        NetworkConfigStore.clearMemoryCache()
        assertEquals(replacement, NetworkConfigStore.getAllServers(context).single())
        assertEquals("replacement", replacement.connectionPassword())
    }

    private fun clearStore() {
        NetworkConfigStore.clearMemoryCache()
        context.getSharedPreferences("smb_servers", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }
}
