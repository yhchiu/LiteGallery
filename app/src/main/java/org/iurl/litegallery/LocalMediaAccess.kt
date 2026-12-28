package org.iurl.litegallery

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment

internal enum class LocalMediaAccess {
    ALL_FILES, MEDIA, IMAGES, VIDEOS, LIMITED, NONE;

    // A partial selection can change without either flags or MediaStore generation changing.
    val mustRefresh get() = this == LIMITED || this == NONE
    val fullLibrary get() = this == ALL_FILES || this == MEDIA

    companion object {
        fun hasAllFilesAccess(): Boolean {
            if (Build.VERSION.SDK_INT < 30) return false
            return try {
                Environment.isExternalStorageManager()
            } catch (_: RuntimeException) {
                // A volume can be absent. Only use the explicitly granted media permissions.
                false
            }
        }

        fun scope(context: Context): LocalMediaAccess {
            fun granted(permission: String) =
                context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            if (hasAllFilesAccess()) return ALL_FILES
            if (Build.VERSION.SDK_INT < 33) {
                return if (granted(Manifest.permission.READ_EXTERNAL_STORAGE)) MEDIA else NONE
            }
            val images = granted(Manifest.permission.READ_MEDIA_IMAGES)
            val videos = granted(Manifest.permission.READ_MEDIA_VIDEO)
            return when {
                images && videos -> MEDIA
                Build.VERSION.SDK_INT >= 34 && granted(Manifest.permission.READ_MEDIA_VISUAL_USER_SELECTED) -> LIMITED
                images -> IMAGES
                videos -> VIDEOS
                else -> NONE
            }
        }
    }
}
