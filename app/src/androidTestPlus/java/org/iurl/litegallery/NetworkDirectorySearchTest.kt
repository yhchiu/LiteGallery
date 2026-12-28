package org.iurl.litegallery

import android.content.Context
import android.content.Intent
import android.os.SystemClock
import android.widget.TextView
import androidx.appcompat.widget.SearchView
import androidx.appcompat.widget.Toolbar
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ActivityScenario
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class NetworkDirectorySearchTest {
    /** Uses the same disposable share and six images as NetworkPlaybackTest. */
    @Test
    fun submitAndClearOnlyFilterTheCurrentDirectory() {
        val protocol = InstrumentationRegistry.getArguments().getString("share")
        assumeTrue(protocol == "smb" || protocol == "nfs")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val config = NetworkServerConfig(
            id = "", displayName = "Search fixture", host = "10.0.2.2",
            protocol = protocol!!, share = "lg", isGuest = true, export = "/srv/lg"
        )
        check(NetworkConfigStore.getServerByHost(context, config.host, protocol) == null)
        val saved = NetworkConfigStore.addServer(context, config)
        try {
            checkDirectory(context, saved.rootUrl() + "/photos", 6)
        } finally {
            NetworkConfigStore.deleteServer(context, saved.id)
        }
    }

    @Test
    fun uncachedMatchDoesNotTriggerAnyExtraRemoteReads() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        for (protocol in listOf("smb", "nfs")) {
            val lists = AtomicInteger()
            val reads = AtomicInteger()
            val directory = "$protocol://fixture.invalid/share"
            val client = checkNotNull(RemoteClients.forProtocol(protocol))
            RemoteClients.testClient = object : RemoteFileClient by client {
                override fun listFiles(context: Context, folderUrl: String): List<RemoteFileInfo> {
                    lists.incrementAndGet()
                    // Initially only folders are visible. The search reveals an uncached image.
                    return (1..40).map { i ->
                        RemoteFileInfo("dir$i", "$directory/dir$i", true, 0, 0, false, false)
                    } + RemoteFileInfo("photo 2.jpg", "$directory/photo 2.jpg", false, 100, 0, true, false)
                }
                private fun unexpectedRead(): Nothing {
                    reads.incrementAndGet()
                    throw java.io.IOException("Unexpected remote read")
                }
                override fun openInputStream(context: Context, fileUrl: String) = unexpectedRead()
                override fun openRandomAccess(context: Context, fileUrl: String) = unexpectedRead()
                override fun getFileSize(context: Context, fileUrl: String) = unexpectedRead()
            }
            try {
                checkDirectory(context, directory, 41)
                check(lists.get() == 1 && reads.get() == 0)
            } finally {
                RemoteClients.testClient = null
            }
        }
    }

    private fun checkDirectory(context: Context, directory: String, total: Int) {
        val intent = Intent(context, NetworkBrowseActivity::class.java)
            .putExtra(NetworkBrowseActivity.EXTRA_START_PATH, directory)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        ActivityScenario.launch<NetworkBrowseActivity>(intent).use { scenario ->
            fun awaitRows(count: Int, first: String? = null) {
                val start = SystemClock.elapsedRealtime()
                while (true) {
                    var ready = false
                    scenario.onActivity { activity ->
                        val grid = activity.findViewById<RecyclerView>(R.id.recyclerView)
                        val row = grid.findViewHolderForAdapterPosition(0)?.itemView
                        ready = grid.adapter?.itemCount == count &&
                            if (count == 0) activity.findViewById<TextView>(R.id.emptyView).isShown
                            else grid.isShown && row != null && (first == null ||
                                row.findViewById<TextView>(R.id.fileNameText).text.toString() == first)
                    }
                    if (ready) return
                    check(SystemClock.elapsedRealtime() - start < 20_000) { "Expected $count rows" }
                    SystemClock.sleep(32)
                }
            }
            awaitRows(total)
            lateinit var search: SearchView
            scenario.onActivity { activity ->
                val menu = activity.findViewById<Toolbar>(R.id.toolbar).menu
                val action = (0 until menu.size()).map { menu.getItem(it) }.single { it.actionView is SearchView }
                check(action.expandActionView())
                search = action.actionView as SearchView
                search.setQuery("*2.JPG", false)
            }
            awaitRows(total)
            scenario.onActivity { search.setQuery("*2.JPG", true) }
            awaitRows(1, "photo 2.jpg")
            scenario.onActivity { search.setQuery("nonexistent", true) }
            awaitRows(0)
            scenario.onActivity { search.setQuery("", false) }
            awaitRows(total)
        }
    }
}
