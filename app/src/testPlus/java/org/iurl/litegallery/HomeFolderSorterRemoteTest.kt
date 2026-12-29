package org.iurl.litegallery

import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test

/**
 * Remote-folder ordering, exercised only in the `plus` flavor where an SMB
 * [MediaSource] is registered (so `smb://` folders are recognised as remote).
 */
class HomeFolderSorterRemoteTest {

    @Before
    fun registerSmbSource() {
        MediaSourceRegistry.register(NetworkMediaSource)
    }

    @Test
    fun sortByRecent_keepsRemoteFolderAtEnd() {
        val folders = listOf(
            folder(name = "SMB", path = "smb://", latestDateModifiedMs = Long.MAX_VALUE),
            folder(name = "Camera", path = "/storage/DCIM/Camera", latestDateModifiedMs = 1_000L)
        )

        val sorted = HomeFolderSorter.sortByRecent(folders)

        assertEquals(listOf("Camera", "SMB"), sorted.map { it.name })
    }

    @Test
    fun customOrderIgnoresRemoteKeysAndDoesNotOfferThemForEditing() {
        val local = folder("Camera", "/storage/DCIM/Camera", 1L)
        val network = folder("Network", "smb://", 10L)
        val input = listOf(network, local)
        val rules = HomeFolderRules(pinned = setOf(network.path), ranks = mapOf(network.path to 1L))
        assertEquals(listOf(local, network),
            HomeFolderSorter.sort(input, HomeFolderSorter.SORT_CUSTOM, rules.pinned, rules.ranks))
        val draft = FolderOrderDraft(input, rules, HomeFolderSorter.SORT_CUSTOM)
        assertEquals(1, draft.size)
        assertEquals(local, draft[0])
        assertEquals(listOf(local.path), draft.changes().map { it.key })
    }

    private fun folder(name: String, path: String, latestDateModifiedMs: Long): MediaFolder =
        MediaFolder(
            name = name,
            path = path,
            itemCount = 1,
            latestDateModifiedMs = latestDateModifiedMs
        )
}
