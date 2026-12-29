package org.iurl.litegallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class FolderOrderTest {
    private fun folder(path: String) = MediaFolder(path.substringAfterLast('/'), path, 1)
    private val a = "/storage/primary/Camera"
    private val b = "/storage/secondary/Camera"
    private val c = "/storage/primary/Pictures"
    private val d = "mediastore-folder://external_primary/Movies"
    private val folders = listOf(a, b, c, d).map(::folder)
    private val custom = HomeFolderSorter.SORT_CUSTOM
    private fun sorted(input: List<MediaFolder>, rules: HomeFolderRules) =
        HomeFolderSorter.sort(rules.visible(input), custom, rules.pinned, rules.ranks).map { it.path }

    private fun FolderOrderDraft.paths() = List(size) { get(it).path }
    private fun FolderOrderDraft.saved() = rules.copy(ranks = rules.ranks + changes().associate { it.key to it.rank })

    @Test
    fun firstSavePreservesVisibleOrderAndUnrankedFoldersFollowTheirSection() {
        val rules = HomeFolderRules(pinned = setOf(a, b), hidden = setOf(d))
        val draft = FolderOrderDraft(folders, rules, HomeFolderSorter.SORT_NAME_DESC)
        // Descending name still uses ascending paths when names tie.
        assertEquals(listOf(a, b, c), draft.paths())
        assertFalse(draft.canMove(1, 2))
        assertFalse(draft.move(0, -1))
        assertFalse(draft.move(2, 3))
        assertFalse(draft.move(1, 1))
        assertTrue(draft.move(1, 0))
        val saved = draft.saved()
        assertEquals(setOf(a, b, c), saved.ranks.keys)
        val newPin = "/storage/primary/A"
        val unhidden = saved.copy(pinned = saved.pinned + newPin, hidden = emptySet())
        assertEquals(listOf(b, a, newPin, c, d), sorted(folders + folder(newPin), unhidden))
        assertEquals(custom, HomeFolderSorter.parseSortOrder(custom))
        assertTrue(FolderOrderDraft(folders, saved, custom).changes().isEmpty())
    }

    @Test
    fun tiesUseNameThenExactPathAndSortingDoesNotModifySearchInput() {
        val keys = listOf(d, c, b, a, "/storage/Primary/Camera")
        val rules = HomeFolderRules(ranks = keys.associateWith { 9L })
        val input = keys.map(::folder)
        assertEquals(listOf(keys.last(), a, b, d, c), sorted(input, rules))
        assertEquals(keys, input.map { it.path })
        assertEquals(listOf(b, c), sorted(input.filter { it.path == c || it.path == b }, rules))
        assertEquals(HomeFolderSorter.sort(input), HomeFolderSorter.sort(input, ranks = rules.ranks))
    }

    @Test
    fun movesWithinGapsChangeOnlyTheMovedKeyAndUndoProducesNoChanges() {
        val rules = HomeFolderRules(ranks = mapOf(a to 100L, b to 200L, c to 300L, d to 400L))
        val draft = FolderOrderDraft(folders, rules, HomeFolderSorter.SORT_NAME_DESC)
        assertEquals(listOf(a, b, c, d), draft.paths())
        assertTrue(draft.move(3, 1))
        assertEquals(listOf(FolderRankChange(d, false, 400, 150)), draft.changes())
        assertEquals(draft.paths(), sorted(folders, draft.saved()))
        assertTrue(draft.move(1, 3))
        assertTrue(draft.changes().isEmpty())
    }

    @Test
    fun exhaustedRanksRebalanceOnlyTheEditedSectionEvenAtLongLimits() {
        for (ranks in listOf(listOf(1L, 2L, 3L), listOf(5L, 5L, 9L),
                listOf(Long.MIN_VALUE, 0L, Long.MAX_VALUE))) {
            val rules = HomeFolderRules(pinned = setOf(a),
                ranks = mapOf(a to 8L, b to ranks[0], c to ranks[1], d to ranks[2]))
            val draft = FolderOrderDraft(folders, rules, custom)
            assertTrue(draft.move(3, 2))
            assertTrue(draft.changes().none { it.key == a })
            assertEquals(draft.paths(), sorted(folders, draft.saved()))
        }
    }

    @Test
    fun repeatedEditsPreserveSkippedRowsAcrossManyMoves() {
        val random = Random(702)
        val source = List(80) { folder("/storage/primary/$it") }
        var rules = HomeFolderRules(pinned = source.take(20).map { it.path }.toSet())
        repeat(200) {
            rules = rules.copy(hidden = source.shuffled(random).take(7).map { it.path }.toSet())
            val draft = FolderOrderDraft(source.shuffled(random), rules, custom)
            repeat(12) { draft.move(random.nextInt(draft.size), random.nextInt(draft.size)) }
            val updated = draft.saved()
            assertEquals(draft.paths(), sorted(source, updated))
            assertTrue(rules.hidden.all { rules.ranks[it] == updated.ranks[it] })
            rules = updated
        }
    }

    @Test
    fun largeDraftSkipsNonLocalKeysAndOnlyChangesOneRankOnSubsequentMove() {
        val local = List(10_000) { folder("/storage/primary/$it") }
        val initial = FolderOrderDraft(local + folder("smb://server/share"), HomeFolderRules.EMPTY, custom)
        assertEquals(local.size, initial.size)
        val again = FolderOrderDraft(local, initial.saved(), custom)
        assertTrue(again.move(9999, 1))
        assertEquals(1, again.changes().size)
    }

    @Test(expected = IllegalArgumentException::class)
    fun previewCannotBeEdited() {
        FolderOrderDraft(listOf(folders.first().copy(indexing = true)), HomeFolderRules.EMPTY, custom)
    }

    @Test(expected = IllegalArgumentException::class)
    fun failedVisibilityReadCannotBeEdited() {
        FolderOrderDraft(folders, HomeFolderRules(hiddenUnavailable = true), custom)
    }
}
