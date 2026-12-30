package org.iurl.litegallery

import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.matcher.RootMatchers.isDialog
import androidx.test.espresso.matcher.ViewMatchers.isAssignableFrom
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

/** Opt-in on an empty disposable emulator. The fake covers all remote work before a tap. */
class NasShortcutDeviceTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val calls = CopyOnWriteArrayList<String>()
    private val reads = AtomicInteger()
    @Volatile private var offline = false

    private val client = object : RemoteFileClient by SmbFileClient {
        private fun unexpected(): Nothing {
            reads.incrementAndGet()
            throw IOException("Unexpected file or connection request")
        }
        override fun openInputStream(context: Context, fileUrl: String) = unexpected()
        override fun openRandomAccess(context: Context, fileUrl: String) = unexpected()
        override fun getFileSize(context: Context, fileUrl: String) = unexpected()
        override fun testConnection(config: NetworkServerConfig) = unexpected()
        override fun listFiles(context: Context, folderUrl: String): List<RemoteFileInfo> {
            calls.add(folderUrl)
            if (offline) throw IOException("Offline fixture")
            return emptyList()
        }
    }

    private fun ActivityScenario<NetworkBrowseActivity>.await(label: String, ready: (NetworkBrowseActivity) -> Boolean) {
        val deadline = SystemClock.elapsedRealtime() + 10_000
        while (SystemClock.elapsedRealtime() < deadline) {
            var done = false
            onActivity { done = ready(it) }
            if (done) return
            SystemClock.sleep(40)
        }
        error("Timeout $label, lists=${calls.size}, reads=${reads.get()}")
    }

    private fun NetworkBrowseActivity.row(index: Int, list: Int = R.id.shortcutList) =
        findViewById<LinearLayout>(list).getChildAt(index)

    private fun ActivityScenario<NetworkBrowseActivity>.home(vararg names: String) {
        await("home ${names.size}") { host ->
            val list = host.findViewById<LinearLayout>(R.id.shortcutList)
            host.findViewById<View>(R.id.addServerButton).hasOnClickListeners() &&
                host.findViewById<View>(R.id.savedServersLayout).isShown &&
                list.childCount == names.size && names.indices.all {
                    host.row(it).findViewById<TextView>(R.id.serverNameText).text.toString() == names[it]
                }
        }
    }

    private fun name(value: String) {
        onView(isAssignableFrom(EditText::class.java)).inRoot(isDialog()).perform(replaceText(value))
        onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
    }

    private fun ActivityScenario<NetworkBrowseActivity>.add(index: Int, label: String) {
        onActivity { check(it.row(index, R.id.savedServersList).performClick()) }
        await("listed") { it.findViewById<View>(R.id.saveServerButton).isEnabled }
        onActivity { check(it.findViewById<View>(R.id.saveServerButton).performClick()) }
        name(label)
        await("added") {
            it.findViewById<View>(R.id.saveServerButton).contentDescription == it.getString(R.string.nas_shortcut_remove)
        }
        onActivity { it.findViewById<View>(R.id.homeButton).performClick() }
    }

    @Test fun manage() {
        assumeTrue(Build.PRODUCT.startsWith("sdk_") &&
            InstrumentationRegistry.getArguments().getString("shortcutUi") == "true")
        check(NetworkConfigStore.getAllServers(context).isEmpty() && NasShortcutStore.read(context).isEmpty())
        RemoteClients.testClient = client
        val original = NetworkServerConfig("", "First", "fixture.invalid", share = "Media", path = "Trips", isGuest = true)
        try {
            val first = NetworkConfigStore.addServer(context, original)
            val second = NetworkConfigStore.addServer(context, original.copy(displayName = "Second"))
            val nfs = NetworkConfigStore.addServer(context, NetworkServerConfig(
                "", "Third", "fixture.invalid", protocol = "nfs", export = "/export/Photos"))
            ActivityScenario.launch(NetworkBrowseActivity::class.java).use { screen ->
                screen.home()
                check(calls.isEmpty() && reads.get() == 0)
                screen.add(0, "Trip")
                screen.home("Trip")
                screen.add(2, "NFS")
                screen.home("Trip", "NFS")
                check(calls == listOf(first.requestUrl(first.rootUrl()), nfs.requestUrl(nfs.rootUrl())))
                screen.onActivity { it.row(1).findViewById<View>(R.id.editServerButton).performClick() }
                onView(withText(R.string.nas_shortcut_up)).inRoot(isDialog()).perform(click())
                screen.home("NFS", "Trip")
                screen.onActivity { it.row(1).findViewById<View>(R.id.editServerButton).performClick() }
                onView(withText(R.string.rename)).inRoot(isDialog()).perform(click())
                name("Holiday")
                screen.home("NFS", "Holiday")
                screen.recreate()
                screen.home("NFS", "Holiday")
                check(calls.size == 2 && reads.get() == 0)
                screen.onActivity {
                    it.row(0, R.id.savedServersList).findViewById<View>(R.id.deleteServerButton).performClick()
                }
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                screen.await("missing connection") {
                    it.row(1).findViewById<TextView>(R.id.serverHostText).text == it.getString(R.string.nas_shortcut_missing)
                }
                screen.onActivity { it.row(1).performClick() }
                onView(withText(org.hamcrest.CoreMatchers.startsWith("Second"))).inRoot(isDialog()).perform(click())
                screen.await("explicit reassignment") {
                    it.row(1).findViewById<TextView>(R.id.serverHostText).text.startsWith("Second")
                }
                check(calls.size == 2 && reads.get() == 0)
                offline = true
                screen.onActivity { it.row(1).performClick() }
                screen.await("offline") { it.findViewById<View>(R.id.emptyView).run { isShown && hasOnClickListeners() } }
                check(calls.size == 3)
                offline = false
                screen.onActivity { it.findViewById<View>(R.id.emptyView).performClick() }
                screen.await("retry") { it.findViewById<View>(R.id.saveServerButton).isEnabled }
                check(calls.drop(2) == List(2) { second.requestUrl(second.rootUrl()) })
                screen.onActivity { it.findViewById<View>(R.id.saveServerButton).performClick() }
                onView(withId(android.R.id.button1)).inRoot(isDialog()).perform(click())
                screen.await("removed") {
                    it.findViewById<View>(R.id.saveServerButton).contentDescription == it.getString(R.string.nas_shortcut_add)
                }
                screen.onActivity { it.findViewById<View>(R.id.homeButton).performClick() }
                screen.home("NFS")
                check(NetworkConfigStore.getAllServers(context).map { it.id } == listOf(second.id, nfs.id))
                check(calls.size == 4 && reads.get() == 0)
            }
        } finally {
            RemoteClients.testClient = null
            NasShortcutStore.replace(context, NasShortcutStore.read(context), emptyList())
            NetworkConfigStore.getAllServers(context).filter { it.host == original.host }.forEach {
                NetworkConfigStore.deleteServer(context, it.id)
            }
            NetworkConfigStore.clearMemoryCache()
        }
    }
}
