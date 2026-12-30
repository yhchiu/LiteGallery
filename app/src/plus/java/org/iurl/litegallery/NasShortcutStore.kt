package org.iurl.litegallery

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.io.IOException

/** Only opened on the network page. The order of the array is the display order. */
internal object NasShortcutStore {
    private const val FILE = "nas_shortcuts_v1"
    private const val KEY = "folders"
    private var blocked: SharedPreferences? = null

    private fun preferences(context: Context): SharedPreferences {
        val prefs = context.getSharedPreferences(FILE, Context.MODE_PRIVATE)
        if (prefs === blocked) throw IOException("Shortcut write failed")
        return prefs
    }

    private fun validate(rows: List<NasShortcut>) {
        val ids = HashSet<String>()
        val targets = HashSet<Pair<String, String>>()
        for (row in rows) {
            require(ids.add(row.id))
            require(targets.add(row.serverId to row.path))
        }
    }

    @Synchronized
    fun read(context: Context): List<NasShortcut> {
        val raw = preferences(context).getString(KEY, null) ?: return emptyList()
        val tokenizer = JSONTokener(raw)
        val array = tokenizer.nextValue() as JSONArray
        require(tokenizer.nextClean() == 0.toChar())
        return List(array.length()) { index ->
            val item = array.getJSONObject(index)
            NasShortcut(item.get("id") as String, item.get("serverId") as String,
                item.get("protocol") as String, item.get("location") as String,
                item.get("path") as String, item.get("label") as String)
        }.also(::validate)
    }

    @Synchronized
    fun replace(context: Context, previous: List<NasShortcut>, rows: List<NasShortcut>) {
        check(read(context) == previous)
        validate(rows)
        val encoded = JSONArray()
        rows.forEach { row ->
            encoded.put(JSONObject().apply {
                put("id", row.id)
                put("serverId", row.serverId)
                put("protocol", row.protocol)
                put("location", row.location)
                put("path", row.path)
                put("label", row.label)
            })
        }
        val prefs = preferences(context)
        val success = try {
            prefs.edit().putString(KEY, encoded.toString()).commit()
        } catch (_: Exception) {
            false
        }
        if (!success) {
            // A failed commit can still publish uncommitted data through SharedPreferences.
            blocked = prefs
            throw IOException("Shortcut write failed")
        }
    }
}
