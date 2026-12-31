package org.iurl.litegallery

import android.app.AlertDialog
import android.os.Build
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Reads album metadata on demand. Never resolve a target by title or list position. */
internal class AlbumDialogs(private val owner: AppCompatActivity) {
    val canCreate get() = AlbumFeatures.MANUAL_EDITS && Build.VERSION.SDK_INT >= 30
    private val db by lazy { MediaIndexDatabase.getInstance(owner.applicationContext) }
    private val store by lazy { VirtualAlbumRepository(db) }

    private fun foreground() = owner.lifecycle.currentState == Lifecycle.State.RESUMED && !owner.isFinishing
    private fun AlertDialog.Builder.present() = show().also { ThemeHelper.applyRuntimeCustomColors(it) }
    private fun perform(block: suspend () -> Unit) {
        owner.lifecycleScope.launch {
            try {
                block()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (foreground()) Toast.makeText(owner, R.string.manual_album_error, Toast.LENGTH_LONG).show()
            }
        }
    }

    fun newAlbum(saved: () -> Unit) {
        if (!canCreate) {
            if (AlbumFeatures.SMART_SHORTCUTS) saved()
            return
        }
        if (!AlbumFeatures.SMART_SHORTCUTS) return edit(null) {}
        AlertDialog.Builder(owner).setTitle(R.string.album_library_new)
            .setItems(arrayOf(owner.getString(R.string.manual_album_create),
                owner.getString(R.string.album_library_add))) { _, which ->
                if (which == 0) edit(null) {} else saved()
            }.setNegativeButton(R.string.cancel, null).present()
    }

    fun choose(offset: Int = 0, selected: (VirtualAlbum) -> Unit): Unit = perform {
        val size = 32
        val page = db.albumDao().choices(size + 1, offset)
        if (!foreground()) return@perform
        val labels = listOf(owner.getString(R.string.manual_album_create)) + page.take(size).map { it.name }
        val dialog = AlertDialog.Builder(owner).setTitle(R.string.manual_album_add)
            .setItems(labels.toTypedArray()) { _, which ->
                if (which == 0) edit(null, selected) else selected(page[which - 1])
            }.setNegativeButton(R.string.cancel, null)
        if (offset > 0) dialog.setNeutralButton(R.string.playback_history_prev) { _, _ ->
            choose(offset - size, selected)
        }
        if (page.size > size) dialog.setPositiveButton(R.string.playback_history_next) { _, _ ->
            choose(offset + size, selected)
        }
        dialog.present()
    }

    fun get(id: Long, revision: Long? = null, action: (VirtualAlbum) -> Unit) = perform {
        val album = checkNotNull(db.albumDao().get(id))
        check(revision == null || revision == album.updatedAt)
        if (foreground()) action(album)
    }

    fun manage(album: VirtualAlbum) {
        AlertDialog.Builder(owner).setTitle(album.name)
            .setItems(arrayOf(owner.getString(R.string.rename), owner.getString(R.string.delete))) { _, which ->
                if (which == 0) edit(album) {} else {
                    AlertDialog.Builder(owner)
                        .setMessage(owner.getString(R.string.manual_album_delete, album.name))
                        .setNegativeButton(R.string.cancel, null)
                        .setPositiveButton(R.string.delete) { _, _ -> perform { store.delete(album) } }
                        .present()
                }
            }.setNegativeButton(R.string.cancel, null).present()
    }

    private fun edit(album: VirtualAlbum?, saved: (VirtualAlbum) -> Unit) {
        val input = EditText(owner).apply {
            id = android.R.id.edit
            setHint(R.string.manual_album_name)
            setSingleLine()
            setText(album?.name.orEmpty())
            selectAll()
        }
        val inset = (20 * owner.resources.displayMetrics.density).toInt()
        val panel = FrameLayout(owner).apply {
            setPadding(inset, 0, inset, 0)
            addView(input)
        }
        val dialog = AlertDialog.Builder(owner)
            .setTitle(if (album == null) R.string.manual_album_create else R.string.rename)
            .setView(panel).setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.ok, null).present()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { button ->
            val title = try {
                SavedSearchStore.clean(input.text.toString())
            } catch (_: IllegalArgumentException) {
                input.error = owner.getString(R.string.saved_search_invalid_name, SavedSearchStore.NAME_LIMIT)
                return@setOnClickListener
            }
            button.isEnabled = false
            perform {
                try {
                    val row = store.save(title, album)
                    if (dialog.isShowing && foreground()) {
                        if (row == null) input.error = owner.getString(R.string.manual_album_duplicate)
                        else {
                            dialog.dismiss()
                            saved(row)
                        }
                    }
                } finally {
                    button.isEnabled = true
                }
            }
        }
    }
}
