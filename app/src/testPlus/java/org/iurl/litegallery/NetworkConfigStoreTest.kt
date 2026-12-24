package org.iurl.litegallery

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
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
    fun getAllServers_returnsEmptyListForMalformedJson() {
        context.getSharedPreferences("smb_servers", Context.MODE_PRIVATE)
            .edit()
            .putString("servers_json", "{not json")
            .commit()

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
        assertEquals("top-secret-value", NetworkConfigStore.getServerById(context, saved.id)?.password)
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

        assertEquals("legacy-pass", loaded.single().password)
        assertFalse(rawStoredJson().contains("legacy-pass"))

        NetworkConfigStore.clearMemoryCache()
        assertEquals("legacy-pass", NetworkConfigStore.getServerById(context, "old")?.password)
    }

    @Test
    fun addServer_fallsBackToLegacyStorageWhenKeystoreFails() {
        ServerPasswordCipher.secretKeySupplier = {
            throw IllegalStateException("Keystore unavailable")
        }

        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "fallback",
                displayName = "NAS",
                host = "nas.example",
                username = "alice",
                password = "keep-me"
            )
        )

        NetworkConfigStore.clearMemoryCache()
        assertEquals("keep-me", NetworkConfigStore.getServerById(context, "fallback")?.password)
    }

    @Test
    fun getAllServers_returnsEmptyPasswordWhenKeyCannotDecryptWithoutDroppingEntry() {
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
        assertEquals("", loaded?.password)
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
            assertEquals("secret", NetworkConfigStore.getAllServers(context).single().password)
        }

        assertEquals(loadsAfterSave, keyLoads)
    }

    @Test
    fun getSmbServerForShare_selectsShareSpecificLoginOrFallsBackToHost() {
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
        // Unknown share on the same host falls back to the first SMB config (skipping NFS).
        assertEquals("alice", NetworkConfigStore.getSmbServerForShare(context, "192.0.2.10", "OtherShare")?.id)
        assertNull(NetworkConfigStore.getSmbServerForShare(context, "other.example", "Photos"))
    }

    @Test
    fun sessionIdentityKey_isolatesGuestFromLeftoverUsername() {
        val named = NetworkServerConfig(id = "u", displayName = "", host = "nas.example", username = "alice")
        val guest = named.copy(id = "g", isGuest = true)

        assertEquals("alice", SmbClient.sessionIdentityKey(named))
        assertNotEquals(SmbClient.sessionIdentityKey(named), SmbClient.sessionIdentityKey(guest))
    }

    private fun clearStore() {
        NetworkConfigStore.clearMemoryCache()
        context.getSharedPreferences("smb_servers", Context.MODE_PRIVATE)
            .edit()
            .clear()
            .commit()
    }
}
