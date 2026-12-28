package org.iurl.litegallery

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class NfsFileClientTest {

    private lateinit var context: Context

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        clearStore()
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "short", displayName = "vol", host = "nas.local",
                protocol = NetworkServerConfig.PROTOCOL_NFS, export = "/volume1"
            )
        )
        NetworkConfigStore.addServer(
            context,
            NetworkServerConfig(
                id = "long", displayName = "photo", host = "nas.local",
                protocol = NetworkServerConfig.PROTOCOL_NFS, export = "/volume1/photo",
                uid = 1000, gid = 100
            )
        )
    }

    @After
    fun tearDown() = clearStore()

    @Test
    fun resolveTarget_matchesLongestExportAndStripsInnerPath() {
        val target =
            NfsFileClient.resolveTarget(context, "nfs://nas.local/volume1/photo/Trips/a.jpg")

        assertEquals("/volume1/photo", target.export)
        assertEquals("/Trips/a.jpg", target.innerPath)
        assertEquals("long", target.config.id)
        assertEquals(1000, target.config.uid)
    }

    @Test
    fun resolveTarget_usesShorterExportWhenLongerDoesNotMatch() {
        val target =
            NfsFileClient.resolveTarget(context, "nfs://nas.local/volume1/music/b.mp4")

        assertEquals("/volume1", target.export)
        assertEquals("/music/b.mp4", target.innerPath)
    }

    @Test
    fun resolveTarget_throwsWhenHostHasNoNfsConfig() {
        assertThrows(NfsFileClient.NfsException::class.java) {
            NfsFileClient.resolveTarget(context, "nfs://unknown.host/volume1/a.jpg")
        }
    }

    @Test
    fun resolveTarget_throwsWhenNoExportMatchesPath() {
        assertThrows(NfsFileClient.NfsException::class.java) {
            NfsFileClient.resolveTarget(context, "nfs://nas.local/volume9/a.jpg")
        }
    }

    @Test
    fun resolveTarget_throwsForInvalidUrl() {
        assertThrows(NfsFileClient.NfsException::class.java) {
            NfsFileClient.resolveTarget(context, "smb://nas.local/share/a.jpg")
        }
    }

    @Test
    fun mountKeyAndDisconnectMatchHostCaseInsensitively() {
        val upper = NetworkServerConfig(
            id = "u",
            displayName = "NAS",
            host = "NAS.EXAMPLE",
            protocol = NetworkServerConfig.PROTOCOL_NFS,
            export = "/export/photos",
            uid = 1000,
            gid = 100
        )
        val lower = upper.copy(host = "nas.example")

        assertEquals(NfsFileClient.mountKey(upper), NfsFileClient.mountKey(lower))
        assertTrue(NfsFileClient.belongsToHost(NfsFileClient.mountKey(upper), "nas.example"))
        assertFalse(NfsFileClient.belongsToHost(NfsFileClient.mountKey(upper), "nas"))
    }

    @Test
    fun overlappingLoginsForTheSameExportNeedAnExplicitChoice() {
        NetworkConfigStore.addServer(context, NetworkServerConfig(
            id = "second", displayName = "alt", host = "nas.local",
            protocol = NetworkServerConfig.PROTOCOL_NFS, export = "/volume1/photo", uid = 1010
        ))
        NetworkConfigStore.select(null)
        val url = "nfs://nas.local/volume1/photo/a.jpg"
        assertThrows(NfsFileClient.NfsException::class.java) { NfsFileClient.resolveTarget(context, url) }
        NetworkConfigStore.select("second")
        assertEquals(1010, NfsFileClient.resolveTarget(context, url).config.uid)
    }

    private fun clearStore() {
        NetworkConfigStore.clearMemoryCache()
        context.getSharedPreferences("smb_servers", Context.MODE_PRIVATE)
            .edit().clear().commit()
    }
}
