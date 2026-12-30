package org.iurl.litegallery

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.ByteArrayOutputStream
import javax.crypto.spec.SecretKeySpec

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class NasShortcutTest {
    private val app: Context get() = ApplicationProvider.getApplicationContext()
    private val prefs get() = app.getSharedPreferences("nas_shortcuts_v1", Context.MODE_PRIVATE)
    private val smb = NetworkServerConfig("a", "First", "nas.local", share = "Photos",
        username = "fixture-user", password = "fixture-password", path = "Old")
    private val nfs = NetworkServerConfig("n", "NAS", "nas.local", protocol = "nfs",
        export = "/volume/Photos", uid = 1010, gid = 100)
    private val originalKey = ServerPasswordCipher.secretKeySupplier

    @Before fun prepare() {
        clear()
        ServerPasswordCipher.secretKeySupplier = { SecretKeySpec(ByteArray(32) { 17 }, "AES") }
    }

    @After fun clear() {
        NetworkConfigStore.clearMemoryCache()
        app.getSharedPreferences("smb_servers", Context.MODE_PRIVATE).edit().clear().commit()
        prefs.edit().clear().commit()
        ServerPasswordCipher.secretKeySupplier = originalKey
    }

    @Test fun onlyExplicitChangesWriteAndOrderSurvivesReload() {
        assertTrue(NasShortcutStore.read(app).isEmpty())
        assertTrue(prefs.all.isEmpty())
        val a = NasShortcut.create(smb, smb.rootUrl(), "Shortcut A")
        val b = NasShortcut.create(nfs, nfs.rootUrl(), "Shortcut B")
        val list = listOf(a, b)
        NasShortcutStore.replace(app, emptyList(), list)
        val edited = listOf(b, a.copy(label = "Edited shortcut"))
        NasShortcutStore.replace(app, list, edited)
        assertEquals(edited, NasShortcutStore.read(app))
        assertEquals("Old", a.path)
        assertEquals("", b.path)
        assertThrows(IllegalStateException::class.java) { NasShortcutStore.replace(app, list, emptyList()) }
        assertThrows(IllegalArgumentException::class.java) {
            NasShortcutStore.replace(app, edited, edited + a.copy(id = "duplicate"))
        }
        val raw = prefs.all.toString()
        for (secret in listOf("nas.local", "fixture-user", "fixture-password", "passwordEnc", "://")) {
            assertFalse(raw.contains(secret))
        }
        val output = ByteArrayOutputStream()
        assertTrue(SettingsExportImportHelper(app).exportSettings(output))
        assertFalse(output.toString("UTF-8").contains("Edited shortcut"))
    }

    @Test fun damagedRecordCannotBeSilentlyOverwritten() {
        prefs.edit().putString("folders", "[{}]").commit()
        assertThrows(Exception::class.java) { NasShortcutStore.replace(app, emptyList(), emptyList()) }
        assertEquals("[{}]", prefs.getString("folders", null))
    }

    @Test fun shareRelativePathsRejectTraversalAndCrossProtocolReassignment() {
        val folder = NasShortcut.create(smb, "smb://NAS.local/Photos/Trip #1/Day 2", "Trip")
        assertEquals("Trip #1/Day 2", folder.path)
        assertEquals("smb://nas.local/Photos/Trip #1/Day 2", folder.url(smb))
        assertNull(NasShortcut.relative(smb, "smb://nas.local/Photos2/Trip"))
        assertNull(NasShortcut.relative(smb.copy(id = ""), smb.rootUrl()))
        assertNull(NasShortcut.relative(smb.copy(share = ""), smb.rootUrl()))
        assertThrows(IllegalArgumentException::class.java) { folder.reassign(nfs) }
        for (path in listOf("/absolute", "a//b", "a/..", "../x", "a/./b", "a\\..\\b", "\u0000")) {
            assertThrows(IllegalArgumentException::class.java) { folder.copy(path = path) }
        }
    }

    @Test fun nfsCaseRootAndSegmentBoundariesArePreserved() {
        assertNull(NasShortcut.relative(nfs, "nfs://nas.local/volume/photos"))
        assertNull(NasShortcut.relative(nfs, "nfs://nas.local/volume/Photos2"))
        assertNull(NasShortcut.relative(nfs, "nfs://nas.local/volume/Photos/../elsewhere"))
        val root = nfs.copy(export = "/")
        assertEquals("", NasShortcut.relative(root, root.rootUrl()))
        assertEquals(root.requestUrl(root.rootUrl()), root.requestUrl("nfs://nas.local"))
        val row = NasShortcut.create(root, "nfs://nas.local/Photos/Day", "Day")
        assertEquals("nfs://nas.local/Photos/Day", row.url(root))
        assertFalse(row.matches(root.copy(uid = 999)))
        assertFalse(row.matches(root.copy(gid = 999)))
    }

    @Test fun sameShareIsBoundToOriginalAccountEvenAfterAnotherSelection() {
        val first = NetworkConfigStore.addServer(app, smb)
        val other = NetworkConfigStore.addServer(app, smb.copy(id = "b", username = "other"))
        val url = first.requestUrl(first.rootUrl())
        val authority = SmbPath.parse(url)!!.host
        assertEquals(first.rootUrl(), first.displayUrl(url))
        assertNotEquals(other.requestHost, authority)
        assertFalse(url.contains(smb.username) || url.contains(smb.password))
        NetworkConfigStore.select(other.id)
        assertEquals(first, NetworkConfigStore.getSmbServerForShare(app, authority, "Photos"))
        assertNull(NetworkConfigStore.getSmbServerForShare(app, authority, "Other"))
        NetworkConfigStore.clearMemoryCache()
        assertEquals(first, NetworkConfigStore.getSmbServerForShare(app, authority, "Photos"))
        NetworkConfigStore.deleteServer(app, first.id)
        assertNull(NetworkConfigStore.getSmbServerForShare(app, authority, "Photos"))
        val row = NasShortcut.create(first, first.rootUrl(), "Shortcut")
        assertFalse(row.matches(other))
        assertEquals("Old", row.reassign(other).path)
        assertTrue(row.reassign(other).matches(other))
    }

    @Test fun passwordRotationReusesShortcutButRetiresInFlightRequests() {
        val first = NetworkConfigStore.addServer(app, smb)
        val row = NasShortcut.create(first, first.rootUrl(), "Shortcut")
        val edited = NetworkConfigStore.updateServer(app, first.copy(displayName = "New", password = "new"))
        assertTrue(row.matches(edited))
        assertFalse(row.matches(edited.copy(username = "other")))
        assertFalse(row.matches(edited.copy(host = "other")))
        assertFalse(row.matches(edited.copy(port = 1445)))
        assertFalse(row.matches(edited.copy(share = "other")))
        assertNull(NetworkConfigStore.getSmbServerForShare(app, first.requestHost, "Photos"))
        assertEquals(edited, NetworkConfigStore.getSmbServerForShare(app, edited.requestHost, "Photos"))
    }

    @Test fun nestedExportNeverReplacesExplicitParent() {
        val parent = NetworkConfigStore.addServer(app, nfs)
        val child = NetworkConfigStore.addServer(app, nfs.copy(id = "child", uid = 999, export = nfs.export + "/Day"))
        val path = child.rootUrl() + "/Trip"
        NetworkConfigStore.select(child.id)
        assertEquals(child.id, NfsFileClient.resolveTarget(app, path).config.id)
        val bound = parent.requestUrl(path)
        val resolved = NfsFileClient.resolveTarget(app, bound)
        assertEquals(parent.id, resolved.config.id)
        assertEquals("/Day/Trip", resolved.innerPath)
        assertEquals(parent.requestHost, resolved.requestHost)
        NetworkConfigStore.deleteServer(app, parent.id)
        assertThrows(NfsFileClient.NfsException::class.java) { NfsFileClient.resolveTarget(app, bound) }
    }
}
