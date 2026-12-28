package org.iurl.litegallery

import android.Manifest.permission.READ_MEDIA_IMAGES
import android.Manifest.permission.READ_MEDIA_VIDEO
import android.Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED
import android.content.Context
import android.content.ContextWrapper
import android.content.pm.PackageManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class LocalMediaAccessTest {
    private fun access(vararg granted: String): LocalMediaAccess {
        val context = object : ContextWrapper(ApplicationProvider.getApplicationContext<Context>()) {
            override fun checkSelfPermission(permission: String): Int =
                if (permission in granted) PackageManager.PERMISSION_GRANTED else PackageManager.PERMISSION_DENIED
        }
        return LocalMediaAccess.scope(context)
    }

    @Test
    fun differentSingleTypesGetDifferentCheckpointsAndCannotReadUnverifiedFullCache() {
        assertEquals(LocalMediaAccess.IMAGES, access(READ_MEDIA_IMAGES))
        assertEquals(LocalMediaAccess.VIDEOS, access(READ_MEDIA_VIDEO))
        assertFalse(access(READ_MEDIA_VIDEO).fullLibrary)
        assertFalse(access(READ_MEDIA_IMAGES).fullLibrary)
        assertEquals(LocalMediaAccess.NONE, access())
        assertTrue(access().mustRefresh)
    }

    @Test
    fun selectedSetIsNeverReusableWhenOneOrBothTypesArePartial() {
        val selected = READ_MEDIA_VISUAL_USER_SELECTED
        assertEquals(LocalMediaAccess.LIMITED, access(selected))
        assertTrue(access(selected, READ_MEDIA_IMAGES).mustRefresh)
        assertTrue(access(selected, READ_MEDIA_VIDEO).mustRefresh)
        assertFalse(access(selected).fullLibrary)
        assertEquals(LocalMediaAccess.MEDIA, access(selected, READ_MEDIA_IMAGES, READ_MEDIA_VIDEO))
        assertFalse(access(READ_MEDIA_IMAGES, READ_MEDIA_VIDEO).mustRefresh)
    }
}
