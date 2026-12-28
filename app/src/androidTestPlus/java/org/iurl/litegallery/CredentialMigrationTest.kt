package org.iurl.litegallery

import android.content.Context
import android.content.ContextWrapper
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Uses the real Android Keystore and a private fixture, never real server preferences. */
class CredentialMigrationTest {
    private val base = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs = base.getSharedPreferences("test_nas_migration", Context.MODE_PRIVATE)
    private val context = object : ContextWrapper(base) {
        override fun getSharedPreferences(name: String?, mode: Int) = prefs
    }
    private val key = "servers_json"
    private val secret = "fixture-only-測試-1"

    @After
    fun release() {
        NetworkConfigStore.clearMemoryCache()
    }

    @Test
    fun legacyMigrationAndReopen() {
        // Run twice with -e credentials seed / reopen to also verify a fresh process.
        val phase = InstrumentationRegistry.getArguments().getString("credentials")
        if (phase != "reopen") {
            val raw = """[{"id":"fixture","host":"fixture.invalid","username":"test","password":"$secret"}]"""
            check(prefs.edit().putString(key, raw).commit())
            assertEquals(1, NetworkConfigStore.serverCount(context))
            check(prefs.getString(key, null) == raw)
            NetworkConfigStore.getAllServers(context)
        }
        val stored = checkNotNull(prefs.getString(key, null))
        val obj = JSONArray(stored).getJSONObject(0)
        assertFalse(obj.has("password"))
        assertTrue(obj.getString("passwordEnc").isNotEmpty())
        assertFalse(stored.contains(secret))
        NetworkConfigStore.clearMemoryCache()
        val server = NetworkConfigStore.getAllServers(context).single()
        check(server.password.isEmpty() && server.connectionPassword() == secret)
        check(stored == prefs.getString(key, null))
        if (phase != "seed") check(prefs.edit().clear().commit())
    }
}
