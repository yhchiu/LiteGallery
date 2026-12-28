package org.iurl.litegallery

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner

/** A single main-thread receiver while local screens exist. No service or media polling. */
internal object LocalVolumeChanges : BroadcastReceiver() {
    private val screens = mutableSetOf<(String, Boolean) -> Unit>()

    fun observe(activity: AppCompatActivity, changed: (root: String, mounted: Boolean, resumed: Boolean) -> Unit) {
        val app = activity.applicationContext
        if (screens.isEmpty()) {
            val filter = IntentFilter(Intent.ACTION_MEDIA_MOUNTED).apply {
                addAction(Intent.ACTION_MEDIA_UNMOUNTED)
                addDataScheme("file")
            }
            ContextCompat.registerReceiver(app, this, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        }
        val listener: (String, Boolean) -> Unit = { root, mounted ->
            if (!activity.isFinishing) {
                changed(root, mounted, activity.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
            }
        }
        screens.add(listener)
        activity.lifecycle.addObserver(object : DefaultLifecycleObserver {
            override fun onDestroy(owner: LifecycleOwner) {
                screens.remove(listener)
                if (screens.isEmpty()) app.unregisterReceiver(this@LocalVolumeChanges)
            }
        })
    }

    override fun onReceive(context: Context, intent: Intent) {
        val root = intent.data?.path?.trimEnd('/')?.takeIf { it.isNotBlank() } ?: return
        MediaMetadataCache.clear()
        FolderMediaRepository.clear()
        screens.toList().forEach { it(root, intent.action == Intent.ACTION_MEDIA_MOUNTED) }
    }

    fun contains(root: String, folder: String): Boolean {
        val volume = MediaRefResolver.splitFolder(folder)?.first
        if (volume != null) return volume.equals(root.substringAfterLast('/'), ignoreCase = true)
        return folder == root || folder.startsWith("$root/")
    }
}
