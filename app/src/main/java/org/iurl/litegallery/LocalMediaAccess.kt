package org.iurl.litegallery

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment

internal enum class LocalMediaAccess {
    ALL_FILES, MEDIA, LIMITED;

    companion object {
        fun scope(context: Context): LocalMediaAccess {
            fun granted(permission: String) =
                context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            if (Build.VERSION.SDK_INT >= 30 && Environment.isExternalStorageManager()) return ALL_FILES
            val full = if (Build.VERSION.SDK_INT >= 33) {
                granted(Manifest.permission.READ_MEDIA_IMAGES) && granted(Manifest.permission.READ_MEDIA_VIDEO)
            } else {
                granted(Manifest.permission.READ_EXTERNAL_STORAGE)
            }
            return if (full) MEDIA else LIMITED
        }
    }
}
