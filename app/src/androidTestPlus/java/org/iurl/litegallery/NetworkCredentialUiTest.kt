package org.iurl.litegallery

import android.content.Context
import android.os.SystemClock
import androidx.test.core.app.ActivityScenario
import androidx.test.espresso.Espresso.onView
import androidx.test.espresso.action.ViewActions.click
import androidx.test.espresso.action.ViewActions.replaceText
import androidx.test.espresso.assertion.ViewAssertions.matches
import androidx.test.espresso.matcher.ViewMatchers.withId
import androidx.test.espresso.matcher.ViewMatchers.withText
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class NetworkCredentialUiTest {
    @Test
    fun encryptionFailureOffersOneTimeLoginWithoutSaving() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("smb_servers", Context.MODE_PRIVATE)
        val before = prefs.getString("servers_json", null)
        assumeTrue(before == null || before == "[]")
        val original = ServerPasswordCipher.secretKeySupplier
        val lists = AtomicInteger()
        val tests = AtomicInteger()
        val host = "fixture.invalid"
        RemoteClients.testClient = object : RemoteFileClient by SmbFileClient {
            override fun testConnection(config: NetworkServerConfig): Boolean {
                check(config.host == host && config.password.isNotBlank())
                tests.incrementAndGet()
                return true
            }

            override fun listFiles(context: Context, folderUrl: String): List<RemoteFileInfo> {
                check(NetworkConfigStore.isTemporary(host, "photos"))
                lists.incrementAndGet()
                return emptyList()
            }
        }
        ServerPasswordCipher.secretKeySupplier = { null }
        try {
            ActivityScenario.launch(NetworkBrowseActivity::class.java).use { scenario ->
                waitUntil {
                    var ready = false
                    scenario.onActivity { screen ->
                        ready = screen.findViewById<android.view.View>(R.id.addServerButton).hasOnClickListeners()
                    }
                    ready
                }
                onView(withId(R.id.addServerButton)).perform(click())
                onView(withId(R.id.hostEditText)).perform(replaceText("$host/photos"))
                onView(withId(R.id.usernameEditText)).perform(replaceText("fixture"))
                onView(withId(R.id.passwordEditText)).perform(replaceText("fixture-only"))
                onView(withId(android.R.id.button1)).perform(click())
                waitUntil { tests.get() == 1 }
                onView(withId(android.R.id.message)).check(matches(withText(R.string.smb_encryption_failed)))
                onView(withId(android.R.id.button3)).perform(click())
                waitUntil { lists.get() == 1 }
                check(before == prefs.getString("servers_json", null))
            }
            check(!NetworkConfigStore.isTemporary(host, "photos"))
        } finally {
            ServerPasswordCipher.secretKeySupplier = original
            RemoteClients.testClient = null
            NetworkConfigStore.clearMemoryCache()
        }
    }

    private fun waitUntil(checkState: () -> Boolean) {
        val until = SystemClock.elapsedRealtime() + 10_000L
        while (!checkState()) {
            check(SystemClock.elapsedRealtime() < until)
            SystemClock.sleep(30)
        }
    }
}
