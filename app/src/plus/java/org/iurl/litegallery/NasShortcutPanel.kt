package org.iurl.litegallery

import android.app.AlertDialog
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.Toast
import androidx.core.view.isVisible
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.iurl.litegallery.databinding.ActivityNetworkBrowseBinding
import org.iurl.litegallery.databinding.ItemNetworkServerBinding

/** Local-only management. Only tapping a resolved shortcut invokes the browser. */
internal class NasShortcutPanel(
    private val host: NetworkBrowseActivity,
    private val binding: ActivityNetworkBrowseBinding,
    private val servers: () -> List<NetworkServerConfig>,
    private val open: (NetworkServerConfig, String) -> Unit,
    private val refreshStar: () -> Unit
) {
    private var rows = emptyList<NasShortcut>()
    private var available = false
    private var saving = false
    private var boundRows: List<NasShortcut>? = null
    private var boundServers: List<NetworkServerConfig>? = null

    suspend fun load() {
        try {
            rows = withContext(Dispatchers.IO) { NasShortcutStore.read(host.applicationContext) }
            available = true
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            toast(R.string.nas_shortcut_read_failed)
        }
    }

    private fun toast(message: Int) = Toast.makeText(host, message, Toast.LENGTH_LONG).show()

    fun bind() {
        val connections = servers()
        if (rows === boundRows && connections === boundServers) return
        boundRows = rows
        boundServers = connections
        binding.shortcutTitle.isVisible = rows.isNotEmpty()
        binding.shortcutList.removeAllViews()
        if (rows.isEmpty()) return
        val byId = connections.associateBy { it.id }
        for (row in rows) {
            val server = byId[row.serverId]?.takeIf(row::matches)
            val item = ItemNetworkServerBinding.inflate(host.layoutInflater, binding.shortcutList, false)
            item.serverIcon.setImageResource(R.drawable.ic_star)
            item.serverProtocolBadge.setText(if (row.protocol == NetworkServerConfig.PROTOCOL_NFS)
                R.string.protocol_nfs else R.string.protocol_smb)
            item.serverNameText.text = row.label
            item.serverHostText.text = if (server == null) host.getString(R.string.nas_shortcut_missing)
                else server.displayName.ifBlank { server.host } + " · /" + row.path
            item.root.setOnClickListener {
                if (server == null) reassign(row) else open(server, row.url(server))
            }
            item.editServerButton.contentDescription = host.getString(R.string.nas_shortcut_edit)
            item.editServerButton.setOnClickListener { edit(row) }
            item.deleteServerButton.contentDescription = host.getString(R.string.nas_shortcut_remove)
            item.deleteServerButton.setOnClickListener { remove(row) }
            binding.shortcutList.addView(item.root)
        }
    }

    /** The address field is editable. Only bookmark the last successfully listed directory. */
    fun star(server: NetworkServerConfig?, address: String): Boolean {
        val button = binding.saveServerButton
        val path = server?.let { NasShortcut.relative(it, address) }
        val enabled = available && !saving && server != null && path != null
        button.isEnabled = enabled
        button.alpha = if (enabled) 1f else .4f
        val existing = if (enabled) rows.find { it.serverId == server?.id && it.path == path } else null
        button.contentDescription = host.getString(if (existing == null) R.string.nas_shortcut_add
            else R.string.nas_shortcut_remove)
        button.setOnClickListener {
            if (existing != null) remove(existing)
            else if (server != null && path != null) {
                val name = address.trimEnd('/').substringAfterLast('/').ifBlank { server.host }
                nameDialog(name, R.string.nas_shortcut_add) { label ->
                    save(rows + NasShortcut.create(server, address, label))
                }
            }
        }
        return existing != null
    }

    private fun nameDialog(initial: String, title: Int, accept: (String) -> Unit) {
        val input = EditText(host).apply {
            setSingleLine()
            setHint(R.string.nas_shortcut_name)
            setText(initial)
            selectAll()
        }
        val inset = (24 * host.resources.displayMetrics.density).toInt()
        val dialog = AlertDialog.Builder(host)
            .setTitle(title)
            .setView(FrameLayout(host).apply {
                setPadding(inset, 0, inset, 0)
                addView(input)
            })
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.smb_save, null)
            .show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val label = input.text.toString().trim()
            if (label.isEmpty()) {
                input.error = host.getString(R.string.nas_shortcut_name)
            } else {
                accept(label)
                dialog.dismiss()
            }
        }
        ThemeHelper.applyRuntimeCustomColors(dialog)
    }

    private fun edit(row: NasShortcut) {
        val index = rows.indexOf(row)
        if (index < 0) return
        val choices = mutableListOf(R.string.rename)
        if (index > 0) choices.add(R.string.nas_shortcut_up)
        if (index < rows.lastIndex) choices.add(R.string.nas_shortcut_down)
        choices.add(R.string.nas_shortcut_reassign)
        AlertDialog.Builder(host).setTitle(row.label)
            .setItems(choices.map { host.getString(it) }.toTypedArray()) { _, which ->
                when (val action = choices[which]) {
                    R.string.rename -> nameDialog(row.label, R.string.rename) { label ->
                        save(rows.map { if (it == row) row.copy(label = label) else it })
                    }
                    R.string.nas_shortcut_reassign -> reassign(row)
                    else -> {
                        val target = index + if (action == R.string.nas_shortcut_up) -1 else 1
                        save(rows.toMutableList().apply { add(target, removeAt(index)) })
                    }
                }
            }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun reassign(row: NasShortcut) {
        val candidates = servers().filter { it.protocol == row.protocol && it.hasRoot() && !row.matches(it) }
        if (candidates.isEmpty()) return toast(R.string.nas_shortcut_no_target)
        val names = candidates.map { server ->
            val identity = when {
                server.isNfs -> "uid ${server.uid}, gid ${server.gid}"
                server.isGuest -> host.getString(R.string.nas_shortcut_guest)
                else -> server.username
            }
            val root = if (server.isNfs) server.export else "/${server.share}"
            val hostPort = if (server.isNfs) server.host else "${server.host}:${server.port}"
            "${server.displayName} ($identity)\n$hostPort$root"
        }
        AlertDialog.Builder(host)
            .setTitle(host.getString(R.string.nas_shortcut_reassign) + " · /" + row.path)
            .setItems(names.toTypedArray()) { _, which ->
                val updated = row.reassign(candidates[which])
                save(rows.map { if (it == row) updated else it })
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun remove(row: NasShortcut) {
        AlertDialog.Builder(host)
            .setMessage(host.getString(R.string.nas_shortcut_remove_confirm, row.label))
            .setPositiveButton(R.string.nas_shortcut_remove) { _, _ -> save(rows - row) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun save(updated: List<NasShortcut>) {
        if (saving || !available) return
        if (updated.distinctBy { it.serverId to it.path }.size != updated.size) {
            toast(R.string.nas_shortcut_duplicate)
            return
        }
        val previous = rows
        saving = true
        host.lifecycleScope.launch {
            try {
                withContext(Dispatchers.IO) {
                    NasShortcutStore.replace(host.applicationContext, previous, updated)
                }
                rows = updated
                if (binding.savedServersLayout.isVisible) bind()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                toast(R.string.nas_shortcut_failed)
            } finally {
                saving = false
                refreshStar()
            }
        }
    }
}
