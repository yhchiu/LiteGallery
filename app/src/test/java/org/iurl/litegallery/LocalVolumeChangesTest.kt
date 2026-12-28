package org.iurl.litegallery

import android.content.Intent
import android.net.Uri
import androidx.appcompat.app.AppCompatActivity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class LocalVolumeChangesTest {
    @Test
    fun exactRootsAndVirtualFoldersDoNotConfuseMatchingRelativePaths() {
        val root = "/storage/ABCD-1234"
        assertTrue(LocalVolumeChanges.contains(root, root))
        assertTrue(LocalVolumeChanges.contains(root, "$root/DCIM/Camera"))
        assertTrue(LocalVolumeChanges.contains(root, "mediastore-folder://abcd-1234/DCIM/Camera"))
        assertFalse(LocalVolumeChanges.contains(root, "${root}0/DCIM/Camera"))
        assertFalse(LocalVolumeChanges.contains(root, "/storage/emulated/0/DCIM/Camera"))
        assertFalse(LocalVolumeChanges.contains(root, "mediastore-folder://external_primary/DCIM/Camera"))
    }

    @Test
    fun stoppedScreensInvalidateWithoutStartingLoadsAndDestroyedScreensAreDetached() {
        val controller = Robolectric.buildActivity(AppCompatActivity::class.java)
        controller.get().setTheme(R.style.Theme_LiteGallery_Pack_FirstLight_NoActionBar)
        controller.setup()
        val activity = controller.get()
        val callbacks = mutableListOf<Pair<Boolean, Boolean>>()
        LocalVolumeChanges.observe(activity) { _, mounted, visible -> callbacks.add(mounted to visible) }
        val unmount = Intent(Intent.ACTION_MEDIA_UNMOUNTED, Uri.parse("file:///storage/ABCD-1234"))
        val mount = Intent(Intent.ACTION_MEDIA_MOUNTED, unmount.data)
        LocalVolumeChanges.onReceive(activity, unmount)
        controller.pause().stop()
        LocalVolumeChanges.onReceive(activity, mount)
        controller.destroy()
        LocalVolumeChanges.onReceive(activity, unmount)
        assertEquals(listOf(false to true, true to false), callbacks)
    }
}
