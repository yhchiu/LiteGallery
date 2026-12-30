package org.iurl.litegallery

import android.graphics.drawable.BitmapDrawable
import android.os.Build
import android.os.SystemClock
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import androidx.media3.common.Player
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.viewpager2.widget.ViewPager2
import org.junit.Assume.assumeTrue
import org.junit.Test

/** End-to-end taps on the two read-only shares from docs/network-playback.md. */
class NasShortcutBrowseTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun await(label: String, ready: () -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 20_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var done = false
            instrumentation.runOnMainSync { done = ready() }
            if (done) return
            SystemClock.sleep(50)
        }
        error("Timeout waiting for $label")
    }

    @Test fun openFromShortcut() {
        val protocol = InstrumentationRegistry.getArguments().getString("shortcutBrowse")
        assumeTrue(Build.PRODUCT.startsWith("sdk_") && protocol in listOf("smb", "nfs"))
        check(NetworkConfigStore.getAllServers(context).isEmpty())
        check(NasShortcutStore.read(context).isEmpty())
        val config = NetworkServerConfig("", "Fixture", "10.0.2.2", protocol = checkNotNull(protocol),
            share = "lg", isGuest = true, export = "/srv/lg")
        val saved = NetworkConfigStore.addServer(context, config)
        try {
            // A second login on SMB or a nested export on NFS must not capture a late request.
            val other = NetworkConfigStore.addServer(context, config.copy(
                displayName = "Other", uid = 1010, export = "/srv/lg/photos"))
            val rows = listOf("photos", "videos").map {
                NasShortcut.create(saved, saved.rootUrl() + "/" + it, it)
            }
            NasShortcutStore.replace(context, emptyList(), rows)
            for ((index, row) in rows.withIndex()) {
                val url = row.url(saved)
                val bound = saved.requestUrl(url)
                ActivityScenario.launch(NetworkBrowseActivity::class.java).use { scenario ->
                    lateinit var browser: NetworkBrowseActivity
                    scenario.onActivity { browser = it }
                    await("shortcut") {
                        val list = browser.findViewById<LinearLayout>(R.id.shortcutList)
                        list.childCount == 2 && list.getChildAt(index).performClick()
                    }
                    await("listing") {
                        val grid = browser.findViewById<RecyclerView>(R.id.recyclerView)
                        val first = grid.findViewHolderForAdapterPosition(0)?.itemView ?: return@await false
                        if (!grid.isShown || grid.adapter?.itemCount != (if (index == 0) 6 else 2)) return@await false
                        check(browser.findViewById<EditText>(R.id.addressEditText).text.toString() == url)
                        if (index == 0 && first.findViewById<ImageView>(R.id.thumbnailView).drawable !is BitmapDrawable) {
                            return@await false
                        }
                        NetworkConfigStore.select(other.id)
                        first.performClick()
                    }
                    await("Viewer $index") {
                        val viewer = ActivityLifecycleMonitorRegistry.getInstance()
                            .getActivitiesInStage(Stage.RESUMED).filterIsInstance<MediaViewerActivity>()
                            .singleOrNull() ?: return@await false
                        check(viewer.intent.getStringExtra(MediaViewerActivity.EXTRA_FOLDER_PATH) == bound)
                        val target = checkNotNull(viewer.intent.getStringExtra(MediaViewerActivity.EXTRA_MEDIA_PATH))
                        check(target.substringBeforeLast('/') == bound)
                        val pager = viewer.findViewById<ViewPager2>(R.id.viewPager)
                        val holder = (pager.getChildAt(0) as RecyclerView)
                            .findViewHolderForAdapterPosition(pager.currentItem) as? MediaViewerAdapter.MediaViewHolder
                            ?: return@await false
                        if (index == 0) {
                            if (holder.getZoomImageView()?.drawable !is BitmapDrawable) return@await false
                        } else {
                            val player = holder.videoViewHolder?.exoPlayer ?: return@await false
                            check(player.playerError == null)
                            if (player.playbackState != Player.STATE_READY ||
                                (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) == 0) return@await false
                            check(player.currentMediaItem?.localConfiguration?.uri.toString() == target)
                        }
                        viewer.finish()
                        true
                    }
                    await("back to listing") {
                        ActivityLifecycleMonitorRegistry.getInstance().getActivitiesInStage(Stage.RESUMED).contains(browser)
                    }
                }
            }
        } finally {
            NasShortcutStore.replace(context, NasShortcutStore.read(context), emptyList())
            NetworkConfigStore.getAllServers(context).filter { it.host == config.host }.forEach {
                NetworkConfigStore.deleteServer(context, it.id)
            }
            NetworkConfigStore.clearMemoryCache()
        }
    }
}
