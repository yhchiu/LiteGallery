package org.iurl.litegallery

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Created only from a menu click. Never enumerate results or synchronize the library here. */
internal class SavedSearchUi(private val owner: AppCompatActivity) {
    private val db by lazy { MediaIndexDatabase.getInstance(owner.applicationContext) }
    private val store by lazy { SavedSearchStore(db) }

    fun save(
        name: String, filters: SearchFilterState, applied: SearchQueryKey?,
        sort: String, group: FolderGroupBy, folder: String? = null, suggestedName: String? = null
    ) {
        if (!HomeSearchQueryFactory.canSubmit(name, filters) ||
            SearchQueryKey(NameMatcher.normalizePattern(name), filters) != applied) {
            return toast(R.string.saved_search_submit)
        }
        if ((folder != null || filters.details.folderPath != null) && !LocalMediaAccess.scope(owner).fullLibrary) {
            return toast(R.string.saved_search_folder_help)
        }
        val rule = try {
            val current = SavedSearchDefinition(name, filters, sort, group)
            if (folder == null) current else current.inFolder(folder)
        } catch (_: IllegalArgumentException) {
            return toast(R.string.saved_search_unsupported)
        }
        editName(suggestedName.orEmpty(), rule)
    }

    fun browse(open: (SavedSearch, SavedSearchDefinition) -> Unit) {
        request({ db.savedSearchDao().labels() }) { rows ->
            if (rows.isEmpty()) return@request toast(R.string.saved_search_empty)
            AlertDialog.Builder(owner)
                .setTitle(R.string.saved_searches)
                .setItems(rows.map { it.name }.toTypedArray()) { _, which ->
                    preview(rows[which].id, open = open)
                }
                .setNegativeButton(R.string.cancel, null)
                .showThemed()
        }
    }

    /** Tap an album to run it. Its options button and unavailable rules use the same preview as Home. */
    fun preview(
        id: Long, albumRevision: Long? = null, runDirectly: Boolean = false,
        open: (SavedSearch, SavedSearchDefinition) -> Unit
    ) {
        request({
            val row = db.savedSearchDao().get(id) ?: return@request null
            if (albumRevision != null && (!row.showAsAlbum || row.updatedAt != albumRevision)) return@request null
            val rule = row.decode()
            val path = rule?.filters?.details?.folderPath
            Triple(row, rule, path == null || folderAvailable(path))
        }) { result ->
            val (row, rule, available) = result ?: return@request toast(R.string.saved_search_stale)
            val access = LocalMediaAccess.scope(owner)
            val scoped = rule?.filters?.details?.folderPath != null
            val missing = scoped && (!available || !access.fullLibrary)
            val warning = when {
                missing -> R.string.saved_search_folder_help
                access == LocalMediaAccess.NONE -> R.string.permission_required
                else -> null
            }
            if (runDirectly && rule != null && warning == null) return@request open(row, rule)

            val dialog = AlertDialog.Builder(owner)
                .setTitle(row.name)
                .setNegativeButton(R.string.delete) { _, _ -> confirmDelete(row) }
            if (rule == null) {
                dialog.setMessage(R.string.saved_search_invalid).setPositiveButton(R.string.cancel, null)
            } else {
                dialog.setMessage(summary(rule, !missing) + (warning?.let { "\n\n" + owner.getString(it) } ?: ""))
                dialog.setNeutralButton(R.string.rename) { _, _ -> editName(row.name, rule, row, !missing) }
                when {
                    missing && access.fullLibrary -> dialog.setPositiveButton(R.string.saved_search_reassign) { _, _ ->
                        chooseFolder(row, rule)
                    }
                    warning == null -> dialog.setPositiveButton(R.string.saved_search_open) { _, _ ->
                        val now = LocalMediaAccess.scope(owner)
                        if (now == LocalMediaAccess.NONE || (scoped && !now.fullLibrary)) {
                            toast(R.string.permission_required)
                        } else open(row, rule)
                    }
                    else -> dialog.setPositiveButton(R.string.cancel, null)
                }
            }
            if (AlbumFeatures.SMART_SHORTCUTS && (row.showAsAlbum || rule != null)) {
                showWithShortcut(dialog, row)
            } else dialog.showThemed()
        }
    }

    private fun showWithShortcut(dialog: AlertDialog.Builder, row: SavedSearch) {
        val button = MaterialButton(owner, null, com.google.android.material.R.attr.materialButtonOutlinedStyle)
        button.setText(if (row.showAsAlbum) R.string.smart_album_hide else R.string.smart_album_show)
        val shown = dialog.setView(padded(button)).showThemed()
        button.setOnClickListener {
            shown.dismiss()
            val visible = !row.showAsAlbum
            request({ store.setAlbum(row, visible) }) { changed ->
                toast(when {
                    !changed -> R.string.saved_search_stale
                    visible -> R.string.smart_album_added
                    else -> R.string.smart_album_removed
                })
            }
        }
    }

    private fun padded(child: android.view.View) = FrameLayout(owner).apply {
        val padding = (20 * resources.displayMetrics.density).toInt()
        setPadding(padding, 0, padding, 0)
        addView(child)
    }

    private suspend fun folderAvailable(path: String) =
        LocalMediaAccess.scope(owner).fullLibrary && db.mediaIndexDao().getFolder(path) != null

    private fun chooseFolder(row: SavedSearch, rule: SavedSearchDefinition) {
        request({ MediaIndexRepository(owner).getCachedFolders().map { it.path }.toTypedArray() }) { paths ->
            if (paths.isEmpty() || !LocalMediaAccess.scope(owner).fullLibrary) {
                return@request toast(R.string.saved_search_folder_help)
            }
            AlertDialog.Builder(owner)
                .setTitle(R.string.saved_search_reassign)
                .setItems(paths) { _, index ->
                    val path = paths[index]
                    confirm(owner.getString(R.string.saved_search_change_folder, row.name, path), R.string.ok) {
                        request({
                            if (folderAvailable(path)) store.save(row.name, rule.inFolder(path), row)
                            else SavedSearchStore.Result.Stale
                        }, done = ::report)
                    }
                }
                .setNegativeButton(R.string.cancel, null)
                .showThemed()
        }
    }

    private fun editName(
        initial: String, rule: SavedSearchDefinition, rename: SavedSearch? = null, available: Boolean = true
    ) {
        val input = EditText(owner).apply {
            id = android.R.id.edit
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            setSingleLine()
            setHint(R.string.saved_search_title)
            setText(initial)
            selectAll()
        }
        val dialog = AlertDialog.Builder(owner)
            .setTitle(if (rename == null) R.string.save_search else R.string.rename)
            .setMessage(summary(rule, available && LocalMediaAccess.scope(owner).fullLibrary))
            .setView(padded(input))
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.saved_search_save, null)
            .showThemed()
        val submit = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
        submit.setOnClickListener {
            val title = try {
                SavedSearchStore.clean(input.text.toString())
            } catch (_: IllegalArgumentException) {
                input.error = owner.getString(R.string.saved_search_invalid_name, SavedSearchStore.NAME_LIMIT)
                return@setOnClickListener
            }
            submit.isEnabled = false
            request({
                if (rename != null) store.rename(rename, title) else store.save(title, rule)
            }, onFailure = { submit.isEnabled = true }) { result ->
                submit.isEnabled = true
                if (result is SavedSearchStore.Result.Conflict) {
                    if (rename != null || result.existing.decode() == null) {
                        input.error = owner.getString(R.string.saved_search_exists)
                    } else if (dialog.isShowing) {
                        confirm(owner.getString(R.string.saved_search_overwrite, result.existing.name),
                            R.string.overwrite) {
                            dialog.dismiss()
                            request({ store.save(title, rule, result.existing) }, done = ::report)
                        }
                    }
                } else {
                    dialog.dismiss()
                    report(result)
                }
            }
        }
    }

    private fun report(result: SavedSearchStore.Result) {
        toast(if (result is SavedSearchStore.Result.Saved) R.string.saved_search_done else R.string.saved_search_stale)
    }

    private fun confirmDelete(row: SavedSearch) {
        val message = if (row.showAsAlbum) R.string.smart_album_delete else R.string.saved_search_delete
        confirm(owner.getString(message, row.name), R.string.delete) {
            request({ db.savedSearchDao().delete(row.id, row.updatedAt) }) {
                toast(if (it == 1) R.string.saved_search_deleted else R.string.saved_search_stale)
            }
        }
    }

    private fun confirm(message: String, action: Int, onConfirm: () -> Unit) {
        AlertDialog.Builder(owner).setMessage(message)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(action) { _, _ -> onConfirm() }
            .showThemed()
    }

    private fun summary(rule: SavedSearchDefinition, showFolder: Boolean): String =
        owner.savedSearchSummary(rule, if (showFolder) rule.filters.details.folderPath
            else owner.getString(R.string.saved_search_folder_missing))

    private fun AlertDialog.Builder.showThemed() = show().also { ThemeHelper.applyRuntimeCustomColors(it) }

    private fun toast(message: Int) = Toast.makeText(owner, message, Toast.LENGTH_SHORT).show()

    private fun <T> request(
        work: suspend () -> T, onFailure: () -> Unit = {}, done: (T) -> Unit
    ) {
        owner.lifecycleScope.launch {
            val result = try {
                withContext(Dispatchers.IO) { work() }
            } catch (cancel: CancellationException) {
                throw cancel
            } catch (_: Exception) {
                onFailure()
                toast(R.string.saved_search_error)
                return@launch
            }
            if (!owner.isFinishing && owner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                done(result)
            } else onFailure()
        }
    }
}

/** A list summary deliberately omits the path. Only a checked, individual preview may supply one. */
internal fun Context.savedSearchSummary(
    rule: SavedSearchDefinition, folderLabel: String? = null, separator: String = "\n"
): String {
    val owner = this
    val filters = rule.filters
    val details = filters.details
    return buildList {
        if (rule.nameQuery.isNotBlank()) add(getString(R.string.file_name) + " · " + rule.nameQuery)
        add(getString(when (filters.typeFilter) {
            MediaTypeFilter.ALL -> R.string.search_chip_type_all
            MediaTypeFilter.IMAGES -> R.string.search_chip_type_images
            MediaTypeFilter.VIDEOS -> R.string.search_chip_type_videos
        }) + if (details.extension.isEmpty()) "" else " · ." + details.extension)
        add(when {
            details.folderPath == null -> getString(R.string.search_all_folders)
            folderLabel == null -> getString(R.string.smart_album_scoped)
            else -> getString(R.string.search_folder_scope) + " · " + folderLabel
        })
        filters.dateRange?.let {
            add(getString(R.string.saved_search_dates, SearchFilterUi.formatDateRange(owner, it, filters.dateZoneId),
                filters.dateZoneId))
        }
        filters.sizeRangeBytes?.let { add(SearchFilterUi.formatSizeRange(owner, it)) }
        when (details.length) {
            VideoLength.SHORT -> add(getString(R.string.search_video_short))
            VideoLength.MEDIUM -> add(getString(R.string.search_video_medium))
            VideoLength.LONG -> add(getString(R.string.search_video_long))
            VideoLength.ANY -> Unit
        }
        if (details.minimumMegapixels > 0) add("≥ " + details.minimumMegapixels + " MP")
        when (details.orientation) {
            MediaOrientation.LANDSCAPE -> add(getString(R.string.search_landscape))
            MediaOrientation.PORTRAIT -> add(getString(R.string.search_portrait))
            MediaOrientation.SQUARE -> add(getString(R.string.search_square))
            MediaOrientation.ANY -> Unit
        }
        add(sortOrderLabel(rule.sort) + " · " + getString(R.string.group_by) + " · " + groupByLabel(rule.group))
    }.joinToString(separator)
}
