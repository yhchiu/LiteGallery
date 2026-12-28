package org.iurl.litegallery

import android.app.AlertDialog
import android.content.Intent
import android.content.res.ColorStateList
import android.os.Bundle
import android.view.LayoutInflater
import android.view.Menu
import android.view.MenuItem
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SearchView
import androidx.core.view.doOnPreDraw
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.iurl.litegallery.databinding.ActivityNetworkBrowseBinding
import org.iurl.litegallery.theme.ThemeColorResolver
import org.iurl.litegallery.theme.ThemeVariant

/**
 * Activity for browsing network shares (SMB and NFS). Provides an address bar for manual
 * entry, saved-server bookmarks, and a file list for navigation.
 */
class NetworkBrowseActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_START_PATH = "extra_start_path"
    }

    private lateinit var binding: ActivityNetworkBrowseBinding
    private lateinit var browseAdapter: NetworkBrowseAdapter
    private lateinit var remoteMediaScanner: RemoteMediaScanner
    private var currentPath: String = ""
    private var directory = emptyList<RemoteFileInfo>()
    private var filterJob: Job? = null
    private var directorySearch: MenuItem? = null
    private var appliedName = ""
    private var isLoading = false
    private var saving = false
    private var savedServers = emptyList<NetworkServerConfig>()
    private var selectedServer: NetworkServerConfig? = null
    private var currentPackKey: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        ThemeHelper.applyTheme(this)
        ThemeHelper.applyPackTheme(this, ThemeVariant.NoActionBar)

        super.onCreate(savedInstanceState)
        ThemeHelper.captureCustomThemeGeneration(this)
        binding = ActivityNetworkBrowseBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Handle window insets
        if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.R) {
            window.setDecorFitsSystemWindows(false)
        }
        binding.root.setOnApplyWindowInsetsListener { view, insets ->
            val navigationInsets = insets.getInsets(android.view.WindowInsets.Type.navigationBars())
            val statusInsets = insets.getInsets(android.view.WindowInsets.Type.statusBars())
            view.setPadding(0, statusInsets.top, 0, navigationInsets.bottom)
            insets
        }

        currentPackKey = ThemeHelper.getCurrentPack(this).key
        remoteMediaScanner = RemoteMediaScanner(this)

        setupToolbar()
        setupRecyclerView()
        ThemeHelper.applyRuntimeCustomColors(this)
        loadSettings()
    }

    private fun loadSettings() {
        lifecycleScope.launch {
            try {
                savedServers = withContext(Dispatchers.IO) {
                    NetworkConfigStore.reload(applicationContext)
                }
            } catch (failure: ServerStoreException) {
                showStoreFailure(failure)
                return@launch
            }
            setupAddressBar()
            setupSavedServers()
            setupSwipeRefresh()
            if (savedServers.any { it.credential == ServerCredentialState.Reenter }) {
                Toast.makeText(this@NetworkBrowseActivity, R.string.smb_unlock_failed, Toast.LENGTH_LONG).show()
            }
            intent.getStringExtra(EXTRA_START_PATH)?.takeIf { it.isNotBlank() }?.let { navigateTo(it) }
        }
    }

    private fun closeLogin() {
        selectedServer = null
        NetworkConfigStore.endSession()?.let { SmbClient.disconnect(it) }
    }

    override fun onDestroy() {
        closeLogin()
        super.onDestroy()
    }

    override fun onResume() {
        super.onResume()
        ThemeHelper.applyTheme(this)
        val newPackKey = ThemeHelper.getCurrentPack(this).key
        if (currentPackKey != null && currentPackKey != newPackKey) {
            recreate()
            return
        }
        currentPackKey = newPackKey
        if (ThemeHelper.checkAndRecreateForCustomThemeChange(this)) return
    }

    override fun onCreateOptionsMenu(menu: Menu): Boolean {
        val search = SearchView(this).apply {
            queryHint = getString(R.string.search_network_directory)
            setOnQueryTextListener(object : SearchView.OnQueryTextListener {
                override fun onQueryTextSubmit(query: String?): Boolean {
                    applyNameFilter(query.orEmpty())
                    clearFocus()
                    return true
                }
                override fun onQueryTextChange(newText: String?): Boolean {
                    if (newText.isNullOrEmpty() && appliedName.isNotEmpty()) applyNameFilter("")
                    return true
                }
            })
        }
        directorySearch = menu.add(R.string.search).apply {
            setIcon(R.drawable.ic_search)
            setShowAsAction(MenuItem.SHOW_AS_ACTION_IF_ROOM or MenuItem.SHOW_AS_ACTION_COLLAPSE_ACTION_VIEW)
            actionView = search
            isVisible = directory.isNotEmpty()
            setOnActionExpandListener(object : MenuItem.OnActionExpandListener {
                override fun onMenuItemActionExpand(item: MenuItem) = true
                override fun onMenuItemActionCollapse(item: MenuItem): Boolean {
                    if (appliedName.isNotEmpty()) applyNameFilter("")
                    return true
                }
            })
        }
        return true
    }

    private fun clearDirectory() {
        filterJob?.cancel()
        directory = emptyList()
        appliedName = ""
        directorySearch?.collapseActionView()
        directorySearch?.isVisible = false
        browseAdapter.submitList(emptyList())
    }

    private fun applyNameFilter(name: String) {
        filterJob?.cancel()
        appliedName = NameMatcher.normalizePattern(name)
        val pattern = appliedName
        val items = directory
        filterJob = lifecycleScope.launch {
            val matches = if (pattern.isEmpty()) items else withContext(Dispatchers.Default) {
                filterRemoteDirectory(items, pattern) { coroutineContext.ensureActive() }
            }
            browseAdapter.cacheOnly = true
            browseAdapter.submitList(matches) {
                if (pattern.isEmpty()) {
                    // Let clearing the filter rebind the original rows without a network read.
                    binding.recyclerView.doOnPreDraw {
                        if (directory === items && appliedName.isEmpty()) browseAdapter.cacheOnly = false
                    }
                }
            }
            binding.emptyView.setText(if (pattern.isEmpty()) R.string.smb_empty_folder else R.string.search_no_results)
            binding.emptyView.visibility = if (matches.isEmpty()) View.VISIBLE else View.GONE
            binding.recyclerView.visibility = if (matches.isEmpty()) View.GONE else View.VISIBLE
        }
    }

    override fun onOptionsItemSelected(item: MenuItem): Boolean {
        return when (item.itemId) {
            android.R.id.home -> {
                if (currentPath.isNotBlank()) {
                    navigateUp()
                } else {
                    finish()
                }
                true
            }
            else -> super.onOptionsItemSelected(item)
        }
    }

    override fun onBackPressed() {
        if (directorySearch?.isActionViewExpanded == true) {
            directorySearch?.collapseActionView()
        } else if (currentPath.isNotBlank()) {
            navigateUp()
        } else {
            super.onBackPressed()
        }
    }

    private fun setupToolbar() {
        setSupportActionBar(binding.toolbar)
        supportActionBar?.apply {
            setDisplayHomeAsUpEnabled(true)
            setDisplayShowHomeEnabled(true)
            title = getString(R.string.network_browse_title)
        }
        
        binding.homeButton.setOnClickListener {
            goHome()
        }
    }

    private fun goHome() {
        closeLogin()
        currentPath = ""
        refreshSavedServers()
        clearDirectory()
        binding.recyclerView.visibility = View.GONE
        binding.emptyView.visibility = View.GONE
        binding.addressEditText.setText("")
        supportActionBar?.title = getString(R.string.network_browse_title)
    }

    private fun setupSwipeRefresh() {
        binding.swipeRefreshLayout.setOnRefreshListener {
            if (currentPath.isNotBlank()) {
                navigateTo(currentPath)
            } else {
                refreshSavedServers()
                binding.swipeRefreshLayout.isRefreshing = false
            }
        }
        
        binding.swipeRefreshLayout.setColorSchemeColors(
            ThemeColorResolver.resolveColor(this, com.google.android.material.R.attr.colorPrimary),
        )
    }

    private fun setupAddressBar() {
        binding.connectButton.setOnClickListener {
            val address = binding.addressEditText.text.toString().trim()
            if (address.isBlank()) {
                Toast.makeText(this, getString(R.string.smb_enter_address), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val normalized = when {
                address.startsWith("smb://") || address.startsWith("nfs://") -> address
                address.startsWith("\\\\") || address.startsWith("//") ->
                    "smb://${address.removePrefix("\\\\").removePrefix("//").replace('\\', '/')}"
                else -> "smb://$address"
            }

            if (binding.addressEditText.text.toString() != normalized) {
                binding.addressEditText.setText(normalized)
                binding.addressEditText.setSelection(normalized.length)
            }

            if (NfsPath.isNfs(normalized)) {
                val nfsPath = NfsPath.parse(normalized)
                if (nfsPath == null || '@' in nfsPath.host) {
                    Toast.makeText(
                        this,
                        getString(R.string.smb_invalid_address),
                        Toast.LENGTH_SHORT
                    ).show()
                    return@setOnClickListener
                }
                val candidates = savedServers.filter { it.isNfs && it.host.equals(nfsPath.host, true) }
                val export = NfsPath.matchExport(candidates.map { it.export }, nfsPath.fullPath)
                if (export != null) {
                    val matches = candidates.filter { it.export == export }
                    val target = matches.find { it.id == selectedServer?.id } ?: matches.singleOrNull()
                    if (target == null) {
                        Toast.makeText(this, R.string.smb_ambiguous, Toast.LENGTH_LONG).show()
                    } else {
                        openServer(target, normalized)
                    }
                } else {
                    // No saved export covers this URL: collect one via the add dialog.
                    showAddServerDialog(prefillNfsHost = nfsPath.host)
                }
                return@setOnClickListener
            }

            // SMB flow
            val smbPath = SmbPath.parse(normalized)
            if (smbPath == null || '@' in smbPath.host) {
                Toast.makeText(this, getString(R.string.smb_invalid_address), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (NetworkConfigStore.isTemporary(smbPath.host, smbPath.share)) {
                navigateTo(normalized)
                return@setOnClickListener
            }
            val candidates = matchingServers(smbPath)
            val config = candidates.find { it.id == selectedServer?.id }
                ?: candidates.singleOrNull { it.path.equals(smbPath.path, true) }
                ?: candidates.firstOrNull()?.takeIf { first -> candidates.all { it.accessId == first.accessId } }
            if (config != null) {
                openServer(config, normalized)
            } else if (candidates.isNotEmpty()) {
                Toast.makeText(this, R.string.smb_ambiguous, Toast.LENGTH_LONG).show()
            } else {
                val defaultName = smbPath.host + if (smbPath.path.isNotBlank()) " - " + smbPath.path.substringAfterLast('/') else if (smbPath.share.isNotBlank()) " - " + smbPath.share else ""
                showConnectDialog(smbPath.host, smbPath.share, smbPath.path, defaultName) {
                    navigateTo(normalized)
                }
            }
        }

        // Handle keyboard enter
        binding.addressEditText.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == android.view.inputmethod.EditorInfo.IME_ACTION_GO) {
                binding.connectButton.performClick()
                true
            } else {
                false
            }
        }

        // Update star state when address changes
        binding.addressEditText.addTextChangedListener(object : android.text.TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {}
            override fun afterTextChanged(s: android.text.Editable?) {
                updateStarButtonState()
            }
        })

        binding.saveServerButton.setOnClickListener {
            val address = binding.addressEditText.text.toString().trim()
            if (address.isBlank()) return@setOnClickListener

            if (NfsPath.isNfs(address)) {
                val nfsPath = NfsPath.parse(address) ?: return@setOnClickListener
                val matches = savedServers.filter {
                    it.isNfs && it.host.equals(nfsPath.host, true) && it.export == nfsPath.fullPath
                }
                val saved = matches.find { it.id == selectedServer?.id } ?: matches.singleOrNull()
                if (saved == null && matches.isNotEmpty()) {
                    Toast.makeText(this, R.string.smb_ambiguous, Toast.LENGTH_LONG).show()
                } else if (saved != null) {
                    removeServer(saved)
                } else {
                    showAddServerDialog(prefillNfsHost = nfsPath.host)
                }
                return@setOnClickListener
            }

            val smbPath = SmbPath.parse(if (address.startsWith("smb://")) address else "smb://$address")
            if (smbPath == null) {
                Toast.makeText(this, getString(R.string.smb_invalid_address), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            val candidates = matchingServers(smbPath)
            val exact = candidates.filter { it.rootUrl().equals(smbPath.fullPath, true) }
            val saved = exact.find { it.id == selectedServer?.id } ?: exact.singleOrNull()
            val source = candidates.find { it.id == selectedServer?.id } ?: candidates.singleOrNull()
            val name = smbPath.host + " - " + smbPath.path.ifBlank { smbPath.share }.substringAfterLast('/')
            when {
                saved != null -> removeServer(saved)
                exact.isNotEmpty() -> Toast.makeText(this, R.string.smb_ambiguous, Toast.LENGTH_LONG).show()
                source != null && source.share.equals(smbPath.share, true) &&
                    !NetworkConfigStore.isTemporary(smbPath.host, smbPath.share) -> {
                    changeServers(R.string.smb_server_saved) {
                        NetworkConfigStore.addBookmark(applicationContext, source, name, smbPath.path)
                    }
                }
                else -> showConnectDialog(smbPath.host, smbPath.share, smbPath.path, name) {
                    navigateTo(smbPath.fullPath)
                }
            }
        }
    }

    private fun matchingServers(path: SmbPath): List<NetworkServerConfig> {
        val host = savedServers.filter { !it.isNfs && it.host.equals(path.host, true) }
        return host.filter { it.share.equals(path.share, true) }.ifEmpty { host.filter { it.share.isBlank() } }
    }

    private fun openServer(server: NetworkServerConfig, address: String) {
        if (server.credential == ServerCredentialState.Reenter) {
            showEditServerDialog(server)
            return
        }
        if (isLoading || saving) return
        closeLogin()
        selectedServer = server
        NetworkConfigStore.select(server.id)
        clearDirectory()
        navigateTo(address)
    }

    private fun removeServer(server: NetworkServerConfig) {
        changeServers(R.string.smb_server_removed, onSuccess = {
            if (currentPath.isNotBlank()) goHome()
        }) {
            NetworkConfigStore.deleteServer(applicationContext, server.id)
            RemoteClients.forProtocol(server.protocol)?.disconnect(server.host)
        }
    }

    private fun updateStarButtonState() {
        val address = binding.addressEditText.text.toString().trim().trimEnd('/')
        if (address.isBlank()) {
            setSaveServerButtonSaved(false)
            return
        }
        val normalized = if (RemotePath.isRemote(address)) address else "smb://$address"
        val isSaved = savedServers.any {
            it.rootUrl().equals(normalized, ignoreCase = true)
        }
        setSaveServerButtonSaved(isSaved)
    }

    private fun setSaveServerButtonSaved(isSaved: Boolean) {
        binding.saveServerButton.setImageResource(
            if (isSaved) R.drawable.ic_star else R.drawable.ic_star_border,
        )
        val colorAttr = if (isSaved) {
            com.google.android.material.R.attr.colorPrimary
        } else {
            com.google.android.material.R.attr.colorOnSurfaceVariant
        }
        binding.saveServerButton.imageTintList = ColorStateList.valueOf(
            ThemeColorResolver.resolveColor(this, colorAttr),
        )
    }

    private fun setupRecyclerView() {
        browseAdapter = NetworkBrowseAdapter(
            onItemClick = { item ->
                if (item.isDirectory) {
                    navigateTo(item.url)
                } else if (item.isMedia) {
                    // Open media viewer with full folder context for swipe support
                    openMediaViewer(item)
                }
            }
        )

        binding.recyclerView.apply {
            layoutManager = LinearLayoutManager(this@NetworkBrowseActivity)
            adapter = browseAdapter
        }
    }

    private fun setupSavedServers() {
        binding.addServerButton.setOnClickListener {
            showAddServerDialog()
        }
        refreshSavedServers()
    }

    private fun refreshSavedServers() {
        updateStarButtonState()
        val servers = savedServers
        if (servers.isEmpty() && currentPath.isBlank()) {
            binding.savedServersLayout.visibility = View.VISIBLE
            binding.savedServersList.visibility = View.GONE
            binding.noServersText.visibility = View.VISIBLE
            binding.homeButton.visibility = View.GONE
        } else if (servers.isNotEmpty() && currentPath.isBlank()) {
            binding.savedServersLayout.visibility = View.VISIBLE
            binding.savedServersList.visibility = View.VISIBLE
            binding.noServersText.visibility = View.GONE
            binding.homeButton.visibility = View.GONE
            setupSavedServersList(servers)
        } else {
            binding.savedServersLayout.visibility = View.GONE
            binding.homeButton.visibility = View.VISIBLE
        }
    }

    private fun setupSavedServersList(servers: List<NetworkServerConfig>) {
        binding.savedServersList.removeAllViews()
        for (server in servers) {
            val itemView = LayoutInflater.from(this)
                .inflate(R.layout.item_network_server, binding.savedServersList, false)
            val nameText = itemView.findViewById<TextView>(R.id.serverNameText)
            val hostText = itemView.findViewById<TextView>(R.id.serverHostText)
            val editButton = itemView.findViewById<ImageButton>(R.id.editServerButton)
            val deleteButton = itemView.findViewById<ImageButton>(R.id.deleteServerButton)

            nameText.text = server.displayName.ifBlank { server.host }
            val badge = itemView.findViewById<TextView>(R.id.serverProtocolBadge)
            badge.setText(if (server.isNfs) R.string.protocol_nfs else R.string.protocol_smb)

            if (server.isNfs) {
                hostText.text = "${server.host}${server.export} (uid ${server.uid})"
            } else {
                val sharePart = if (server.share.isNotBlank()) "/${server.share}" else ""
                val pathPart = if (server.path.isNotBlank()) "/${server.path}" else ""
                val connectionInfo = if (server.isGuest) "(Guest)" else "(${server.username})"
                hostText.text = "${server.host}$sharePart$pathPart $connectionInfo"
            }

            if (server.credential == ServerCredentialState.Reenter) {
                hostText.append(" · " + getString(R.string.smb_reenter))
            }
            itemView.setOnClickListener {
                if (!server.isNfs && server.share.isBlank()) {
                    binding.addressEditText.setText(server.rootUrl())
                    Toast.makeText(this, R.string.smb_enter_share_name, Toast.LENGTH_SHORT).show()
                } else {
                    openServer(server, server.rootUrl())
                }
            }

            editButton.setOnClickListener {
                showEditServerDialog(server)
            }

            deleteButton.setOnClickListener {
                AlertDialog.Builder(this)
                    .setTitle(R.string.smb_delete_server_title)
                    .setMessage(getString(R.string.smb_delete_server_message, server.displayName.ifBlank { server.host }))
                    .setPositiveButton(R.string.delete) { _, _ ->
                        removeServer(server)
                    }
                    .setNegativeButton(R.string.cancel, null)
                    .show()
            }

            binding.savedServersList.addView(itemView)
        }
    }

    /** Best-effort mapping of an NFS failure to an actionable hint string, or null. */
    private fun nfsErrorHintRes(e: Throwable): Int? {
        var t: Throwable? = e
        while (t != null) {
            val message = t.message ?: ""
            when {
                t is java.net.ConnectException || t is java.net.SocketTimeoutException ||
                    t is java.net.NoRouteToHostException || t is java.net.UnknownHostException ||
                    t is NfsExportLister.ExportListException ->
                    return R.string.nfs_error_unreachable
                message.contains("NFS3ERR_ACCES", ignoreCase = true) ||
                    message.contains("ACCES", ignoreCase = true) ->
                    return R.string.nfs_error_access
                message.contains("mount", ignoreCase = true) ->
                    return R.string.nfs_error_mount_denied
            }
            t = t.cause
        }
        return null
    }

    private fun navigateTo(address: String) {
        if (isLoading) return

        if (address != currentPath) clearDirectory()
        currentPath = address
        binding.addressEditText.setText(address)
        binding.savedServersLayout.visibility = View.GONE
        binding.homeButton.visibility = View.VISIBLE
        
        if (!binding.swipeRefreshLayout.isRefreshing) {
            binding.progressBar.visibility = View.VISIBLE
            binding.emptyView.visibility = View.GONE
            binding.recyclerView.visibility = View.GONE
        }
        
        isLoading = true

        // Update toolbar title
        supportActionBar?.title = address.trimEnd('/').substringAfterLast('/')
            .ifBlank { getString(R.string.network_browse_title) }

        lifecycleScope.launch {
            try {
                val items = remoteMediaScanner.listDirectory(address)
                if (currentPath != address) return@launch
                filterJob?.cancel()
                directory = items
                directorySearch?.isVisible = items.isNotEmpty()
                browseAdapter.cacheOnly = false
                if (items.isEmpty()) {
                    clearDirectory()
                    binding.emptyView.setText(R.string.smb_empty_folder)
                    binding.emptyView.visibility = View.VISIBLE
                    binding.recyclerView.visibility = View.GONE
                } else if (appliedName.isNotEmpty()) {
                    applyNameFilter(appliedName)
                } else {
                    browseAdapter.submitList(items)
                    binding.recyclerView.visibility = View.VISIBLE
                    binding.emptyView.visibility = View.GONE
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                if (currentPath != address) return@launch
                clearDirectory()
                val locked = generateSequence<Throwable>(e) { it.cause }
                    .filterIsInstance<ServerStoreException.Locked>().firstOrNull()
                if (locked != null) {
                    binding.emptyView.setText(R.string.smb_unlock_failed)
                    binding.emptyView.visibility = View.VISIBLE
                    showStoreFailure(locked)
                    return@launch
                }
                val hintRes = if (NfsPath.isNfs(address)) nfsErrorHintRes(e) else null
                val message = if (hintRes != null) {
                    getString(hintRes)
                } else {
                    getString(R.string.smb_connection_test_failed)
                }
                binding.emptyView.text = message
                Toast.makeText(this@NetworkBrowseActivity, message, Toast.LENGTH_LONG).show()
                binding.emptyView.visibility = View.VISIBLE
                binding.recyclerView.visibility = View.GONE
            } finally {
                binding.progressBar.visibility = View.GONE
                binding.swipeRefreshLayout.isRefreshing = false
                isLoading = false
            }
        }
    }

    private fun navigateUp() {
        val parent = when {
            SmbPath.isSmb(currentPath) ->
                SmbPath.parse(currentPath)?.let {
                    if (it.path.isBlank()) null else it.parentFolderPath
                }
            NfsPath.isNfs(currentPath) -> nfsParentOrNull(currentPath)
            else -> null
        }
        if (parent == null) goHome() else navigateTo(parent)
    }

    /** Parent URL of an NFS folder, or null when at (or above) the saved export root. */
    private fun nfsParentOrNull(url: String): String? {
        val nfsPath = NfsPath.parse(url) ?: return null
        val exports = savedServers
            .filter { it.isNfs && it.host.equals(nfsPath.host, ignoreCase = true) }
            .map { it.export }
        val export = NfsPath.matchExport(exports, nfsPath.fullPath) ?: return null
        if (nfsPath.fullPath == export) return null
        val parent = nfsPath.fullPath.substringBeforeLast('/', "")
        return if (parent.isEmpty() || NfsPath.matchExport(exports, parent) == null) {
            null
        } else {
            NfsPath.toUrl(nfsPath.host, parent)
        }
    }

    private fun openMediaViewer(item: RemoteFileInfo) {
        // Open the media viewer directly on the clicked file. The viewer scans the network
        // folder through MediaSourceRegistry/NetworkMediaSource for swipe context and positions
        // itself to the target path, so tapping a file lands on that exact photo/video.
        val targetUrl = item.url
        val intent = Intent(this, MediaViewerActivity::class.java).apply {
            putExtra(MediaViewerActivity.EXTRA_FOLDER_PATH, currentPath)
            putExtra(MediaViewerActivity.EXTRA_MEDIA_PATH, targetUrl)
        }
        startActivity(intent)
    }

    /** Wire the SMB/NFS radio switch and the export-listing button of the connect dialog. */
    private fun bindProtocolSwitch(dialogView: View) {
        val smbRadio = dialogView.findViewById<android.widget.RadioButton>(R.id.protocolSmbRadio)
        val nfsRadio = dialogView.findViewById<android.widget.RadioButton>(R.id.protocolNfsRadio)
        val smbGroup = dialogView.findViewById<View>(R.id.smbFieldsGroup)
        val nfsGroup = dialogView.findViewById<View>(R.id.nfsFieldsGroup)
        val advancedCheck =
            dialogView.findViewById<android.widget.CheckBox>(R.id.nfsAdvancedCheckBox)
        val advancedGroup = dialogView.findViewById<View>(R.id.nfsAdvancedGroup)
        val hostEdit = dialogView.findViewById<EditText>(R.id.hostEditText)
        val exportEdit =
            dialogView.findViewById<android.widget.AutoCompleteTextView>(R.id.exportEditText)
        val listExportsButton =
            dialogView.findViewById<android.widget.Button>(R.id.listExportsButton)

        val applyProtocol = {
            val nfs = nfsRadio.isChecked
            smbGroup.visibility = if (nfs) View.GONE else View.VISIBLE
            nfsGroup.visibility = if (nfs) View.VISIBLE else View.GONE
        }
        smbRadio.setOnCheckedChangeListener { _, _ -> applyProtocol() }
        nfsRadio.setOnCheckedChangeListener { _, _ -> applyProtocol() }
        applyProtocol()

        advancedCheck.setOnCheckedChangeListener { _, isChecked ->
            advancedGroup.visibility = if (isChecked) View.VISIBLE else View.GONE
        }

        listExportsButton.setOnClickListener {
            val host = hostEdit.text.toString().trim()
                .removePrefix("nfs://")
                .substringBefore('/')
            if (host.isBlank()) {
                Toast.makeText(this, R.string.smb_enter_host, Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            listExportsButton.isEnabled = false
            lifecycleScope.launch {
                try {
                    val exports =
                        withContext(Dispatchers.IO) { NfsExportLister.listExports(host) }
                    if (exports.isEmpty()) {
                        Toast.makeText(
                            this@NetworkBrowseActivity,
                            R.string.nfs_no_exports_found,
                            Toast.LENGTH_SHORT
                        ).show()
                    } else {
                        exportEdit.setAdapter(
                            android.widget.ArrayAdapter(
                                this@NetworkBrowseActivity,
                                android.R.layout.simple_dropdown_item_1line,
                                exports
                            )
                        )
                        exportEdit.showDropDown()
                    }
                } catch (e: Exception) {
                    Toast.makeText(
                        this@NetworkBrowseActivity,
                        getString(R.string.smb_connection_test_failed),
                        Toast.LENGTH_SHORT
                    ).show()
                } finally {
                    listExportsButton.isEnabled = true
                }
            }
        }
    }

    /**
     * Read a NetworkServerConfig from the dialog fields, or null (after showing a
     * toast) when required fields are missing. [existingId] is empty for new servers.
     */
    private fun readConfigFromDialog(
        dialogView: View,
        existingId: String
    ): NetworkServerConfig? {
        val nfsSelected =
            dialogView.findViewById<android.widget.RadioButton>(R.id.protocolNfsRadio).isChecked
        val hostInput =
            dialogView.findViewById<EditText>(R.id.hostEditText).text.toString().trim()
        val displayName =
            dialogView.findViewById<EditText>(R.id.displayNameEditText).text.toString().trim()

        if (hostInput.contains('@') || hostInput.isBlank()) {
            Toast.makeText(this, R.string.smb_enter_host, Toast.LENGTH_SHORT).show()
            return null
        }

        if (nfsSelected) {
            val export =
                dialogView.findViewById<android.widget.AutoCompleteTextView>(R.id.exportEditText)
                    .text.toString().trim().trimEnd('/')
            if (export.isBlank() || !export.startsWith("/")) {
                Toast.makeText(this, R.string.nfs_enter_export, Toast.LENGTH_SHORT).show()
                return null
            }
            val host = hostInput.removePrefix("nfs://").substringBefore('/')
            return NetworkServerConfig(
                id = existingId,
                displayName = displayName.ifBlank { host },
                host = host,
                protocol = NetworkServerConfig.PROTOCOL_NFS,
                export = export,
                uid = dialogView.findViewById<EditText>(R.id.uidEditText)
                    .text.toString().toIntOrNull() ?: 0,
                gid = dialogView.findViewById<EditText>(R.id.gidEditText)
                    .text.toString().toIntOrNull() ?: 0
            )
        }

        var parsedHost = hostInput
        var parsedShare = ""
        var parsedPath = ""
        val smbPath =
            SmbPath.parse(if (hostInput.startsWith("smb://")) hostInput else "smb://$hostInput")
        if (smbPath != null) {
            parsedHost = smbPath.host
            parsedShare = smbPath.share
            parsedPath = smbPath.path
        } else {
            val normalized =
                if (hostInput.startsWith("smb://")) hostInput else "smb://$hostInput"
            parsedHost = normalized.removePrefix("smb://").substringBefore("/")
        }
        return NetworkServerConfig(
            id = existingId,
            displayName = displayName.ifBlank { parsedHost },
            host = parsedHost,
            protocol = NetworkServerConfig.PROTOCOL_SMB,
            share = parsedShare,
            path = parsedPath,
            username = dialogView.findViewById<EditText>(R.id.usernameEditText)
                .text.toString().trim(),
            password = dialogView.findViewById<EditText>(R.id.passwordEditText)
                .text.toString(),
            isGuest =
                dialogView.findViewById<android.widget.CheckBox>(R.id.guestCheckBox).isChecked
        )
    }

    private fun showStoreFailure(failure: ServerStoreException) {
        val message = when (failure) {
            is ServerStoreException.Corrupt -> R.string.smb_bad_settings
            is ServerStoreException.WriteFailed -> R.string.smb_write_failed
            is ServerStoreException.Conflict -> R.string.smb_save_conflict
            is ServerStoreException.Locked -> R.string.smb_unlock_failed
            is ServerStoreException.Encryption -> R.string.smb_encryption_failed
        }
        if (failure is ServerStoreException.Locked) {
            Toast.makeText(this, message, Toast.LENGTH_LONG).show()
            savedServers.find { it.id == failure.serverId }?.let { showEditServerDialog(it) }
            return
        }
        AlertDialog.Builder(this).setMessage(message).apply {
            if (failure is ServerStoreException.Corrupt) {
                setPositiveButton(R.string.smb_reset_settings) { _, _ ->
                    changeServers(null, onSuccess = { recreate() }) {
                        NetworkConfigStore.reset(applicationContext)
                        RemoteClients.all().forEach { it.disconnectAll() }
                    }
                }
            }
        }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun changeServers(
        successMessage: Int?,
        onSuccess: () -> Unit = {},
        onEncryptionFailure: (() -> Unit)? = null,
        action: () -> Unit
    ) {
        if (saving) return
        saving = true
        lifecycleScope.launch {
            try {
                savedServers = withContext(Dispatchers.IO) {
                    action()
                    NetworkConfigStore.getAllServers(applicationContext)
                }
                refreshSavedServers()
                if (successMessage != null) {
                    Toast.makeText(this@NetworkBrowseActivity, successMessage, Toast.LENGTH_SHORT).show()
                }
                onSuccess()
            } catch (failure: ServerStoreException) {
                if (failure is ServerStoreException.Encryption && onEncryptionFailure != null) {
                    onEncryptionFailure()
                } else {
                    showStoreFailure(failure)
                }
            } finally {
                saving = false
            }
        }
    }

    private fun connectOnce(config: NetworkServerConfig) {
        closeLogin()
        SmbClient.disconnect(config.host)
        NetworkConfigStore.useOnce(config)
        clearDirectory()
        navigateTo(config.rootUrl())
    }

    private fun testAndSaveServer(
        config: NetworkServerConfig,
        previous: NetworkServerConfig? = null,
        once: Boolean = false,
        onSuccess: () -> Unit = {}
    ) {
        val client = RemoteClients.forProtocol(config.protocol) ?: return
        if (saving || isLoading) return
        if (config.host.isBlank() || '@' in config.host || '/' in config.host ||
            (once && config.share.isBlank())) {
            Toast.makeText(this, R.string.smb_invalid_address, Toast.LENGTH_LONG).show()
            return
        }
        lifecycleScope.launch {
            binding.progressBar.visibility = View.VISIBLE
            saving = true
            val success = try {
                withContext(Dispatchers.IO) { client.testConnection(config) }
            } catch (failure: ServerStoreException) {
                showStoreFailure(failure)
                return@launch
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (_: Exception) {
                false
            } finally {
                saving = false
                binding.progressBar.visibility = View.GONE
            }
            if (!success) {
                val hint = if (config.isNfs) R.string.nfs_error_mount_denied else R.string.smb_connection_test_failed
                Toast.makeText(this@NetworkBrowseActivity, hint, Toast.LENGTH_LONG).show()
                return@launch
            }
            if (once) connectOnce(config) else persistTestedServer(config, previous, onSuccess)
        }
    }

    private fun persistTestedServer(
        config: NetworkServerConfig,
        previous: NetworkServerConfig?,
        onSuccess: () -> Unit
    ) {
        var saved: NetworkServerConfig? = null
        changeServers(R.string.smb_server_saved, onSuccess = {
            closeLogin()
            selectedServer = saved
            NetworkConfigStore.select(saved?.id)
            onSuccess()
        }, onEncryptionFailure = {
            AlertDialog.Builder(this)
                .setMessage(R.string.smb_encryption_failed)
                .setPositiveButton(R.string.retry) { _, _ -> persistTestedServer(config, previous, onSuccess) }
                .setNegativeButton(R.string.cancel, null)
                .apply {
                    if (config.share.isNotBlank()) {
                        setNeutralButton(R.string.smb_once) { _, _ -> connectOnce(config) }
                    }
                }.show()
        }) {
            saved = if (previous == null) {
                NetworkConfigStore.addServer(applicationContext, config)
            } else {
                NetworkConfigStore.updateServer(applicationContext, config)
            }
            clientDisconnect(config)
            if (previous != null && !previous.host.equals(config.host, true)) clientDisconnect(previous)
        }
    }

    private fun clientDisconnect(config: NetworkServerConfig) {
        RemoteClients.forProtocol(config.protocol)?.disconnect(config.host)
    }

    private fun View.onceOnly() = findViewById<android.widget.CheckBox>(R.id.onceCheckBox).isChecked

    /** SMB credential prompt used when navigating to an unknown SMB host from the address bar. */
    private fun showConnectDialog(
        host: String,
        share: String,
        path: String = "",
        defaultName: String = host,
        onSuccess: () -> Unit
    ) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_network_connect, null)
        // This prompt is SMB-only: hide the protocol switch and keep SMB fields.
        dialogView.findViewById<View>(R.id.protocolGroup).visibility = View.GONE
        val usernameEdit = dialogView.findViewById<EditText>(R.id.usernameEditText)
        val passwordEdit = dialogView.findViewById<EditText>(R.id.passwordEditText)
        val displayNameEdit = dialogView.findViewById<EditText>(R.id.displayNameEditText)
        val guestCheckBox = dialogView.findViewById<android.widget.CheckBox>(R.id.guestCheckBox)

        displayNameEdit.setText(defaultName)

        guestCheckBox.setOnCheckedChangeListener { _, isChecked ->
            usernameEdit.isEnabled = !isChecked
            passwordEdit.isEnabled = !isChecked
            if (isChecked) {
                usernameEdit.setText("")
                passwordEdit.setText("")
            }
        }

        AlertDialog.Builder(this)
            .setTitle(getString(R.string.smb_connect_to, host))
            .setView(dialogView)
            .setPositiveButton(R.string.smb_connect) { _, _ ->
                val config = NetworkServerConfig(
                    id = "",
                    displayName = displayNameEdit.text.toString().trim(),
                    host = host,
                    share = share,
                    path = path,
                    username = usernameEdit.text.toString().trim(),
                    password = passwordEdit.text.toString(),
                    isGuest = guestCheckBox.isChecked
                )
                testAndSaveServer(config, once = dialogView.onceOnly(), onSuccess = onSuccess)
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showEditServerDialog(server: NetworkServerConfig) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_network_connect, null)
        val hostEdit = dialogView.findViewById<EditText>(R.id.hostEditText)
        val displayNameEdit = dialogView.findViewById<EditText>(R.id.displayNameEditText)
        hostEdit.visibility = View.VISIBLE
        bindProtocolSwitch(dialogView)

        val smbRadio = dialogView.findViewById<android.widget.RadioButton>(R.id.protocolSmbRadio)
        val nfsRadio = dialogView.findViewById<android.widget.RadioButton>(R.id.protocolNfsRadio)
        // The protocol of a saved server is fixed; hide the switch when editing.
        dialogView.findViewById<View>(R.id.protocolGroup).visibility = View.GONE
        if (server.isNfs) nfsRadio.isChecked = true else smbRadio.isChecked = true

        displayNameEdit.setText(server.displayName)
        if (server.isNfs) {
            hostEdit.setText(server.host)
            dialogView.findViewById<android.widget.AutoCompleteTextView>(R.id.exportEditText)
                .setText(server.export)
            dialogView.findViewById<EditText>(R.id.uidEditText).setText(server.uid.toString())
            dialogView.findViewById<EditText>(R.id.gidEditText).setText(server.gid.toString())
            if (server.uid != 0 || server.gid != 0) {
                dialogView.findViewById<android.widget.CheckBox>(R.id.nfsAdvancedCheckBox)
                    .isChecked = true
            }
        } else {
            val fullAddress = if (server.share.isNotBlank()) {
                val p = if (server.path.isNotBlank()) "/${server.path}" else ""
                "${server.host}/${server.share}$p"
            } else {
                server.host
            }
            hostEdit.setText(fullAddress)
            val usernameEdit = dialogView.findViewById<EditText>(R.id.usernameEditText)
            val passwordEdit = dialogView.findViewById<EditText>(R.id.passwordEditText)
            val guestCheckBox =
                dialogView.findViewById<android.widget.CheckBox>(R.id.guestCheckBox)
            usernameEdit.setText(server.username)
            val clear = dialogView.findViewById<android.widget.CheckBox>(R.id.clearPasswordCheckBox)
            if (server.credential != ServerCredentialState.Empty) {
                clear.visibility = View.VISIBLE
                clear.isEnabled = !server.isGuest
                clear.setOnCheckedChangeListener { _, checked ->
                    passwordEdit.isEnabled = !checked && !guestCheckBox.isChecked
                    if (checked) passwordEdit.text.clear()
                }
                passwordEdit.setHint(if (server.credential == ServerCredentialState.Reenter)
                    R.string.smb_reenter else R.string.smb_keep_password)
            }
            guestCheckBox.isChecked = server.isGuest
            usernameEdit.isEnabled = !server.isGuest
            passwordEdit.isEnabled = !server.isGuest
            guestCheckBox.setOnCheckedChangeListener { _, isChecked ->
                usernameEdit.isEnabled = !isChecked
                clear.isEnabled = !isChecked
                passwordEdit.isEnabled = !isChecked && !clear.isChecked
            }
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.smb_edit_server)
            .setView(dialogView)
            .setPositiveButton(R.string.smb_save) { _, _ ->
                val config = readConfigFromDialog(dialogView, existingId = server.id)
                    ?: return@setPositiveButton
                val cleared = dialogView.findViewById<android.widget.CheckBox>(R.id.clearPasswordCheckBox).isChecked
                val keep = !config.isNfs && !config.isGuest && !cleared && config.password.isEmpty() &&
                    server.credential != ServerCredentialState.Empty
                val edited = config.copy(port = server.port, accessId = server.accessId,
                    credential = if (keep) server.credential else ServerCredentialState.Empty)
                if (keep && !server.sameLogin(edited)) {
                    Toast.makeText(this, R.string.smb_reenter, Toast.LENGTH_LONG).show()
                    return@setPositiveButton
                }
                testAndSaveServer(edited, server, !edited.isNfs && dialogView.onceOnly())
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }

    private fun showAddServerDialog(prefillNfsHost: String? = null) {
        val dialogView = LayoutInflater.from(this).inflate(R.layout.dialog_network_connect, null)
        val hostEdit = dialogView.findViewById<EditText>(R.id.hostEditText)
        hostEdit.visibility = View.VISIBLE
        bindProtocolSwitch(dialogView)

        val guestCheckBox = dialogView.findViewById<android.widget.CheckBox>(R.id.guestCheckBox)
        val usernameEdit = dialogView.findViewById<EditText>(R.id.usernameEditText)
        val passwordEdit = dialogView.findViewById<EditText>(R.id.passwordEditText)
        guestCheckBox.setOnCheckedChangeListener { _, isChecked ->
            usernameEdit.isEnabled = !isChecked
            passwordEdit.isEnabled = !isChecked
        }

        if (prefillNfsHost != null) {
            dialogView.findViewById<android.widget.RadioButton>(R.id.protocolNfsRadio)
                .isChecked = true
            hostEdit.setText(prefillNfsHost)
        }

        AlertDialog.Builder(this)
            .setTitle(R.string.smb_add_server)
            .setView(dialogView)
            .setPositiveButton(R.string.smb_save) { _, _ ->
                val config = readConfigFromDialog(dialogView, existingId = "")
                    ?: return@setPositiveButton
                testAndSaveServer(config, once = !config.isNfs && dialogView.onceOnly())
            }
            .setNegativeButton(R.string.cancel, null)
            .show()
    }
}

internal fun filterRemoteDirectory(
    items: List<RemoteFileInfo>,
    pattern: String,
    ensureActive: () -> Unit = {}
): List<RemoteFileInfo> {
    val matcher = NameMatcher.compile(pattern) ?: return items
    return items.filterIndexed { index, item ->
        if (index % 256 == 0) ensureActive()
        matcher.matches(item.name)
    }
}

/**
 * RecyclerView adapter for network (SMB/NFS) browse file listing.
 */
class NetworkBrowseAdapter(
    private val onItemClick: (RemoteFileInfo) -> Unit
) : ListAdapter<RemoteFileInfo, NetworkBrowseAdapter.RemoteFileViewHolder>(RemoteFileDiffCallback()) {

    var cacheOnly = false

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RemoteFileViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_network_browse, parent, false)
        return RemoteFileViewHolder(view)
    }

    override fun onBindViewHolder(holder: RemoteFileViewHolder, position: Int) {
        holder.bind(getItem(position))
    }

    inner class RemoteFileViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val iconView: android.widget.ImageView = itemView.findViewById(R.id.fileIcon)
        private val nameText: TextView = itemView.findViewById(R.id.fileNameText)
        private val sizeText: TextView = itemView.findViewById(R.id.fileSizeText)
        private val thumbnailView: android.widget.ImageView = itemView.findViewById(R.id.thumbnailView)
        private val neutralIconTint = ColorStateList.valueOf(
            ThemeColorResolver.resolveColor(itemView.context, com.google.android.material.R.attr.colorOnSurfaceVariant),
        )

        fun bind(item: RemoteFileInfo) {
            nameText.text = item.name

            if (item.isDirectory) {
                iconView.setImageResource(R.drawable.ic_folder)
                iconView.imageTintList = neutralIconTint
                iconView.visibility = View.VISIBLE
                thumbnailView.visibility = View.GONE
                sizeText.text = ""
            } else {
                iconView.visibility = View.GONE

                if (item.isMedia) {
                    // Show thumbnail for media files
                    thumbnailView.visibility = View.VISIBLE
                    val model = item.url
                    val context = itemView.context
                    if (context is android.app.Activity && !context.isDestroyed && !context.isFinishing) {
                        MediaThumbnails.request(Glide.with(context), model, isRemote = true)
                            .onlyRetrieveFromCache(cacheOnly)
                            .placeholder(R.drawable.ic_image_placeholder)
                            .error(R.drawable.ic_image_placeholder)
                            .into(thumbnailView)
                    }
                } else {
                    thumbnailView.visibility = View.GONE
                    iconView.visibility = View.VISIBLE
                    iconView.setImageResource(R.drawable.ic_image_placeholder)
                    iconView.imageTintList = neutralIconTint
                }

                // Format file size
                sizeText.text = formatSize(item.size)
            }

            itemView.setOnClickListener {
                onItemClick(item)
            }
        }

        private fun formatSize(bytes: Long): String {
            if (bytes <= 0) return ""
            val kb = bytes / 1024.0
            val mb = kb / 1024.0
            val gb = mb / 1024.0
            return when {
                gb >= 1 -> String.format("%.2f GB", gb)
                mb >= 1 -> String.format("%.1f MB", mb)
                kb >= 1 -> String.format("%.0f KB", kb)
                else -> "$bytes B"
            }
        }
    }

    private class RemoteFileDiffCallback : DiffUtil.ItemCallback<RemoteFileInfo>() {
        override fun areItemsTheSame(oldItem: RemoteFileInfo, newItem: RemoteFileInfo): Boolean =
            oldItem.url == newItem.url && oldItem.isDirectory == newItem.isDirectory

        override fun areContentsTheSame(oldItem: RemoteFileInfo, newItem: RemoteFileInfo): Boolean =
            oldItem == newItem
    }
}
