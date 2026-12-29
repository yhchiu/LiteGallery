package org.iurl.litegallery

import android.app.AlertDialog
import android.view.View
import android.widget.Toast
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.snackbar.Snackbar
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Created only when the user edits the home grid. No folder lookup outside the supplied snapshot. */
internal class HomeFolderActions(
    private val home: MainActivity,
    private val root: View,
    private val save: (FolderEdit) -> Unit,
    private val retry: () -> Unit
) {
    private var dialog: AlertDialog? = null
    private var undo: Snackbar? = null
    private var listJob: Job? = null

    fun dismiss() {
        listJob?.cancel()
        dialog?.dismiss()
        undo?.dismiss()
    }

    private fun AlertDialog.Builder.open() {
        dialog = create().apply {
            setOnDismissListener { if (dialog === it) dialog = null }
            show()
            ThemeHelper.applyRuntimeCustomColors(this)
        }
    }

    fun show(folder: MediaFolder) {
        dismiss()
        val pin = if (folder.pinned) R.string.folder_unpin else R.string.folder_pin
        AlertDialog.Builder(home)
            .setTitle(folder.name)
            .setItems(arrayOf(home.getString(pin), home.getString(R.string.folder_hide))) { _, which ->
                if (which == 0) save(FolderEdit.Pin(folder.path, !folder.pinned))
                else confirmHide(folder)
            }
            .setNegativeButton(R.string.cancel, null)
            .open()
    }

    private fun confirmHide(folder: MediaFolder) {
        AlertDialog.Builder(home)
            .setTitle(home.getString(R.string.folder_hide_title, folder.name))
            .setMessage(R.string.folder_hide_message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.folder_hide) { _, _ -> save(FolderEdit.Hide(folder.path, true)) }
            .open()
    }

    fun offerUndo(path: String) {
        undo = Snackbar.make(root, R.string.folder_hidden, Snackbar.LENGTH_LONG)
            .setAction(R.string.folder_undo) { save(FolderEdit.Hide(path, false)) }
            .also { it.show() }
    }

    fun manage(folders: List<MediaFolder>, rules: HomeFolderRules) {
        dismiss()
        if (rules.hiddenUnavailable) {
            showReadError()
            return
        }
        listJob = home.lifecycleScope.launch {
            val paths = withContext(Dispatchers.Default) {
                rules.restorable(folders).map { it.path }.sorted().toTypedArray()
            }
            if (paths.isEmpty()) {
                Toast.makeText(home, R.string.folder_hidden_none, Toast.LENGTH_SHORT).show()
                return@launch
            }
            AlertDialog.Builder(home)
                .setTitle(R.string.folder_show_prompt)
                .setItems(paths) { _, which -> save(FolderEdit.Hide(paths[which], false)) }
                .setNegativeButton(R.string.cancel, null)
                .open()
        }
    }

    fun arrange(
        folders: List<MediaFolder>,
        order: String,
        stillCurrent: () -> Boolean,
        confirm: (FolderOrderDraft) -> Unit
    ) {
        dismiss()
        listJob = home.lifecycleScope.launch {
            val draft = try {
                val rules = withContext(Dispatchers.IO) {
                    HomeFolderPreferences.load(home.applicationContext, custom = true)
                }
                withContext(Dispatchers.Default) { FolderOrderDraft(folders, rules, order) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                Toast.makeText(home, R.string.folder_order_read_failed, Toast.LENGTH_SHORT).show()
                return@launch
            }
            if (!stillCurrent()) return@launch
            if (draft.size == 0) {
                Toast.makeText(home, R.string.home_no_folders, Toast.LENGTH_SHORT).show()
                return@launch
            }
            val list = RecyclerView(home).apply {
                layoutManager = LinearLayoutManager(home)
                adapter = FolderOrderAdapter(draft)
            }
            AlertDialog.Builder(home)
                .setTitle(R.string.folder_order_custom)
                .setView(list)
                .setNegativeButton(R.string.cancel, null)
                .setPositiveButton(R.string.done) { _, _ -> if (stillCurrent()) confirm(draft) }
                .open()
        }
    }

    private fun showReadError() {
        AlertDialog.Builder(home)
            .setTitle(R.string.folder_hidden_unavailable)
            .setMessage(R.string.folder_hidden_read_failed)
            .setPositiveButton(R.string.retry) { _, _ -> retry() }
            .setNeutralButton(R.string.folder_reset_hidden) { _, _ ->
                AlertDialog.Builder(home)
                    .setTitle(R.string.folder_reset_hidden)
                    .setMessage(R.string.folder_reset_hidden_message)
                    .setPositiveButton(R.string.folder_reset_hidden) { _, _ -> save(FolderEdit.ResetHidden) }
                    .setNegativeButton(R.string.cancel, null)
                    .open()
            }
            .setNegativeButton(R.string.cancel, null)
            .open()
    }
}
