package org.iurl.litegallery

import android.app.Activity
import android.view.View
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import java.lang.ref.WeakReference

/** One shared decoder owner per Viewer visit, with playback checked on three consecutive pages. */
internal class LocalVideoSoak {
    private val players = mutableListOf<WeakReference<ExoPlayer>>()
    private var plays = 0

    fun sample(): String {
        players.removeAll { it.get() == null }
        return " plays=$plays livePlayers=${players.size}"
    }

    fun play(
        target: String,
        count: Int,
        await: (String, (Activity) -> Boolean) -> Unit
    ): Thread {
        var shared: ExoPlayer? = null
        var playbackThread: Thread? = null
        val positions = listOf(1, 2, 1)
        for ((index, position) in positions.withIndex()) {
            var seekRendered = false
            val listener = object : Player.Listener {
                override fun onRenderedFirstFrame() { seekRendered = true }
            }
            await("video $index ready") { screen ->
                if (screen !is MediaViewerActivity) return@await false
                val pager = screen.findViewById<ViewPager2>(R.id.viewPager)
                if (pager.scrollState != ViewPager2.SCROLL_STATE_IDLE ||
                    pager.currentItem != position) return@await false
                val adapter = pager.adapter as? MediaViewerAdapter ?: return@await false
                if (adapter.itemCount != count) return@await false
                val item = adapter.currentList[position]
                check(item.isVideo && item.path.substringBeforeLast('/') == target.substringBeforeLast('/'))
                check((item.path == target) == (position == 1))
                val holder = (pager.getChildAt(0) as RecyclerView)
                    .findViewHolderForAdapterPosition(position) as? MediaViewerAdapter.MediaViewHolder
                val player = holder?.videoViewHolder?.exoPlayer ?: return@await false
                check(player.playerError == null)
                if (player.playbackState != Player.STATE_READY ||
                    (player.videoDecoderCounters?.renderedOutputBufferCount ?: 0) == 0) return@await false
                check(player.currentMediaItem?.localConfiguration?.uri?.path == item.path)
                check(player.duration >= 8000 && !player.playWhenReady)
                if (shared == null) {
                    shared = player
                    players.add(WeakReference(player))
                    playbackThread = player.playbackLooper.thread
                } else {
                    check(shared === player)
                }
                screen.findViewById<View>(R.id.playPauseButton).performClick()
            }
            val player = checkNotNull(shared)
            await("video $index playing") {
                if (!player.isPlaying || player.currentPosition < 500) return@await false
                player.addListener(listener)
                player.seekTo(5000)
                true
            }
            await("video $index frame after seek") { screen ->
                check(player.playerError == null)
                if (!seekRendered || !player.isPlaying || player.currentPosition < 5500) return@await false
                player.removeListener(listener)
                plays++
                if (index < positions.lastIndex) {
                    check(screen.findViewById<View>(R.id.playPauseButton).performClick())
                    check(!player.playWhenReady)
                    screen.findViewById<ViewPager2>(R.id.viewPager).setCurrentItem(positions[index + 1], true)
                }
                true
            }
        }
        // Leave the last page playing to exercise onPause/onStop. Keep only its thread for the check.
        return checkNotNull(playbackThread)
    }
}
