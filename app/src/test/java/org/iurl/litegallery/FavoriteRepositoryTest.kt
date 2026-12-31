package org.iurl.litegallery

import android.content.Context
import android.database.sqlite.SQLiteException
import android.net.Uri
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(manifest = Config.NONE, sdk = [34])
class FavoriteRepositoryTest {
    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val db = Room.inMemoryDatabaseBuilder(context, MediaIndexDatabase::class.java).build()
    private val index = db.mediaIndexDao()
    private val favorites = db.favoriteDao()
    private val folder = "/storage/emulated/0/Pictures"
    private val photo = MediaIndexEntity("image", 7, "$folder/a.jpg", folder, "a.jpg", 60_000,
        333, "image/jpeg", 0, 64, 64, 11, 12, 1, 1)
    private val video = photo.copy(mediaType = "video", path = "$folder/a.mp4", name = "a.mp4", mimeType = "video/mp4")
    private val item = photo.toMediaItemSkeleton()
    private val clip = video.toMediaItemSkeleton()
    private val original = MediaIndexRepository.MediaStoreCheckpoint("external", "MEDIA:external_primary=v", 22, false)
    private var current = original
    private var checks = 0
    private var resolves = 0
    private var live: (MediaItem) -> MediaRef? = { MediaRef("external_primary", it.id, it.isVideo, Uri.EMPTY, 11) }
    private val repo = FavoriteRepository(db, { checks++; current }) { resolves++; live(it) }

    private suspend fun publish(stamp: MediaIndexRepository.MediaStoreCheckpoint) {
        current = stamp
        index.upsertSyncState(MediaSyncStateEntity("external", stamp.version, stamp.generation, 1))
    }

    @Before
    fun setup() = runBlocking {
        publish(original)
        index.upsertMedia(listOf(photo, video))
    }

    @After fun close() = db.close()

    private suspend fun save(row: MediaItemSkeleton = item): FavoriteRepository.Selection {
        val selection = checkNotNull(repo.selection(row))
        assertFalse(selection.selected)
        assertTrue(repo.set(selection, true, 1000))
        return selection
    }

    private suspend fun rows() = checkNotNull(repo.page()).items

    @Test fun rejectsNonLocalAndUnverifiableItemsWithoutProviderWork() = runBlocking {
        val invalid = listOf(item.copy(path = "content://media/7"), item.copy(path = "smb://server/share/a.jpg"),
            item.copy(path = "nfs://server/share/a.jpg"), item.copy(id = 0), item.copy(size = 0),
            item.copy(dateModified = 0))
        invalid.forEach { assertNull(repo.selection(it)) }
        assertEquals(emptySet<MediaItemSkeleton>(), repo.visible(invalid))
        assertEquals(0, checks)
        index.upsertMedia(listOf(photo.copy(generationAdded = 0)))
        assertNull(repo.selection(item))
        assertEquals(0, resolves)
        assertFalse(favorites.hasEntries())
    }

    @Test fun viewportWorkStopsAfterLastRemoval() = runBlocking {
        assertNull(db.favoriteWindows.value)
        val first = save()
        val second = save(clip)
        assertEquals(2L, db.favoriteWindows.value)
        assertTrue(repo.set(first, false, 0))
        assertEquals(3L, db.favoriteWindows.value)
        assertTrue(repo.set(second, false, 0))
        assertNull(db.favoriteWindows.value)
    }

    @Test fun delayedPublicationCannotReenableAnEmptyCollection() {
        val inserted = db.favoriteChange(true)
        val removed = db.favoriteChange(false)
        removed()
        inserted()
        assertNull(db.favoriteWindows.value)
        assertEquals(1L, db.favoriteRevision.get())
    }

    @Test fun targetWritesAreIdempotentAndSeparateTypesSharingAnId() = runBlocking {
        val target = save()
        assertTrue(repo.set(target, true, 2000))
        assertEquals(1000L, favorites.find("external_primary", "v", "image", 7, 11)?.addedAtMs)
        save(clip)
        assertEquals(listOf(item, clip), rows())
        assertEquals(setOf(item, clip), repo.visible(listOf(item, clip, item)))
        assertEquals(setOf(clip), repo.visible(listOf(item.copy(name = "stale.jpg"), clip)))
        assertTrue(repo.set(target, false, 3000))
        assertTrue(repo.set(target, false, 4000))
        assertEquals(listOf(clip), rows())
        assertEquals(3L, db.favoriteRevision.get())
        assertEquals(0L, db.publishedRevision.get())
        assertEquals(2, index.getMediaCount())
    }

    @Test fun followsRenameAndRebuildButNotAReplacementOrCopy() = runBlocking {
        val target = save()
        val library = MediaIndexRepository(context, db)
        val moved = photo.copy(folderPath = "$folder/new", path = "$folder/new/b.jpg", name = "b.jpg")
        val copy = photo.copy(mediaStoreId = 8)
        val staging = library.startBuild(checkNotNull(original.version), 22, true)
        val staged = library.stageBatch(staging, listOf(moved, copy, video))
        assertEquals(listOf(item), rows())
        library.publishBuild(staged, checkNotNull(index.getSyncState("external"))) { true }
        assertEquals(listOf(moved.toMediaItemSkeleton()), rows())
        assertFalse(repo.set(target, false, 2000))
        assertFalse(checkNotNull(repo.selection(item.copy(id = 8))).selected)
        index.clearMedia()
        assertTrue(rows().isEmpty())
        assertTrue(favorites.hasEntries())
        for (replacement in listOf(photo.copy(generationAdded = 21), photo.copy(sizeBytes = 999),
            photo.copy(dateModifiedMs = 70_000))) {
            index.upsertMedia(listOf(replacement))
            assertTrue(rows().isEmpty())
            assertFalse(repo.set(target, false, 2000))
            assertTrue(favorites.hasEntries())
        }
        index.upsertMedia(listOf(photo))
        assertEquals(listOf(item), rows())
    }

    @Test fun narrowingPermissionsDoesNotExposeOrForgetOtherMedia() = runBlocking {
        save()
        save(clip)
        for ((scope, expected) in listOf("IMAGES" to item, "VIDEOS" to clip)) {
            publish(original.copy(version = "$scope:external_primary=v"))
            assertEquals(listOf(expected), rows())
            assertEquals(setOf(expected), repo.visible(listOf(item, clip)))
            assertNull(repo.selection(if (scope == "IMAGES") clip else item))
        }
        publish(original.copy(version = "ALL_FILES:external_primary=v"))
        assertEquals(listOf(item, clip), rows())
        publish(original.copy(version = "MEDIA:external_primary=replaced"))
        assertTrue(rows().isEmpty())
        save()
        publish(original)
        assertEquals(listOf(item, clip), rows())
    }

    @Test fun staleLimitedAndAmbiguousSourcesFailClosed() = runBlocking {
        val target = save()
        for (invalid in listOf(original.copy(limited = true), original.copy(generation = -1),
            original.copy(volumeName = "card"), original.copy(version = null),
            original.copy(version = "MEDIA:external_primary=v@22, card=v@33"),
            original.copy(version = "MEDIA:external_primary="), original.copy(version = "MEDIA:card=v"),
            original.copy(version = "LIMITED:external_primary=v"), original.copy(version = "NONE:external_primary=v"))) {
            publish(invalid)
            assertNull(repo.selection(item))
            assertNull(repo.visible(listOf(item)))
            assertNull(repo.page())
            assertFalse(repo.set(target, false, 2000))
        }
        current = original
        assertNull(repo.page())
        publish(original)
        current = original.copy(generation = 23)
        assertNull(repo.page())
        current = original
        assertEquals(listOf(item), rows())
        assertEquals(1, resolves)
    }

    @Test fun changedLiveFileOrPermissionDuringVerificationCannotMutate() = runBlocking {
        val target = save()
        for (ref in listOf(null, MediaRef("card", 7, false, Uri.EMPTY, 11),
            MediaRef("external_primary", 7, true, Uri.EMPTY, 11),
            MediaRef("external_primary", 7, false, Uri.EMPTY, 19),
            MediaRef("external_primary", 8, false, Uri.EMPTY, 11))) {
            live = { ref }
            assertFalse(repo.set(target, false, 2000))
        }
        live = {
            current = original.copy(limited = true)
            MediaRef("external_primary", 7, false, Uri.EMPTY, 11)
        }
        assertFalse(repo.set(target, false, 2000))
        current = original
        assertEquals(listOf(item), rows())
        var calls = 0
        val revoked = FavoriteRepository(db, { if (++calls == 1) original else null }) { error("unexpected lookup") }
        assertNull(revoked.visible(listOf(item)))
    }

    @Test fun pendingAndTrashedAreInvisibleAndCannotBeOverwritten() = runBlocking {
        val target = checkNotNull(repo.selection(item))
        for (state in listOf("trash", "pending", "unknown")) {
            val saved = FavoriteEntity(target.identity, 50, state, "trash-1")
            favorites.insert(saved)
            assertTrue(rows().isEmpty())
            assertTrue(checkNotNull(repo.visible(listOf(item))).isEmpty())
            assertNull(repo.selection(item))
            assertFalse(repo.set(target, true, 2000))
            assertFalse(repo.set(target, false, 2000))
            assertEquals(1, favorites.delete(saved))
        }
    }

    @Test fun failedTransactionDoesNotForgetTheFavoriteOrPublishAChange() = runBlocking {
        val target = save()
        val sql = db.openHelper.writableDatabase
        sql.execSQL("""
            CREATE TRIGGER interruptRemoval AFTER DELETE ON favorites
            BEGIN SELECT RAISE(ABORT, 'interrupted'); END
        """.trimIndent())
        try {
            repo.set(target, false, 2000)
            fail("Expected a rollback")
        } catch (_: SQLiteException) {
            assertEquals(1L, db.favoriteRevision.get())
            assertEquals(listOf(item), rows())
        } finally {
            sql.execSQL("DROP TRIGGER interruptRemoval")
        }
        assertTrue(repo.set(target, false, 3000))
        assertTrue(rows().isEmpty())
        assertEquals(2L, db.favoriteRevision.get())
    }

    private fun selectedRows(items: List<MediaItemSkeleton>): MediaSelection {
        val stats = FolderDisplayStats(items.size, items.sumOf { it.size }, items.count { it.isVideo })
        return MediaSelection(SelectionScope(items, stats, 1, LocalMediaAccess.MEDIA,
            db.publishedRevision.get())).apply { selectAll(true) }
    }

    @Test fun cancelledBatchPreservesCommitsAndExplicitRetryOnlyAddsMissingItems() = runBlocking {
        val images = (1..205).map {
            photo.copy(mediaStoreId = 100L + it, name = "$it.jpg", path = "$folder/$it.jpg")
        }
        index.upsertMedia(images)
        val state = selectedRows(images.map { it.toMediaItemSkeleton() })
        state.toggle(0)
        val sizes = mutableListOf<Int>()
        fun runner() = BatchActionRunner(db, repo) { batch ->
            sizes.add(batch.size)
            batch.mapTo(hashSetOf()) { it.path }
        }
        val first = runner()
        try {
            first.favorites(state, true) { throw kotlinx.coroutines.CancellationException("stop") }
            fail("Expected cancellation")
        } catch (_: kotlinx.coroutines.CancellationException) {
            assertEquals(BatchActionRunner.Progress(changed = 100), first.progress)
            assertEquals(100, rows().size)
        }
        val retry = runner()
        retry.favorites(state, true) {}
        assertEquals(listOf(100, 100, 100, 4), sizes)
        assertEquals(BatchActionRunner.Progress(changed = 104, unchanged = 100), retry.progress)
        assertEquals(state.scope.items.drop(1), rows())
        assertEquals(3L, db.favoriteRevision.get())
        val remove = runner()
        remove.favorites(state, false) {}
        assertEquals(BatchActionRunner.Progress(changed = 204), remove.progress)
        assertFalse(favorites.hasEntries())
        assertNull(db.favoriteWindows.value)
    }

    @Test fun batchSkipsMissingPendingAndUnverifiedRowsWithoutOverwritingThem() = runBlocking {
        val pending = FavoriteEntity(checkNotNull(repo.selection(item)).identity, 50, "pending", "t-1")
        favorites.insert(pending)
        val state = selectedRows(listOf(item, clip, item.copy(path = "$folder/missing")))
        val filtered = BatchActionRunner(db, repo) { setOf(item.path) }
        filtered.favorites(state, true) {}
        assertEquals(BatchActionRunner.Progress(skipped = 3), filtered.progress)
        val retry = BatchActionRunner(db, repo) { setOf(item.path, clip.path) }
        retry.favorites(state, true) {}
        assertEquals(BatchActionRunner.Progress(changed = 1, skipped = 2), retry.progress)
        assertEquals(listOf(clip), rows())
        assertEquals(pending, favorites.find("external_primary", "v", "image", 7, 11))
    }

    @Test fun staleSourceAndFailedTransactionNeverPublishPartialBatch() = runBlocking {
        val state = selectedRows(listOf(item, clip))
        val stale = BatchActionRunner(db, repo) {
            current = original.copy(limited = true)
            setOf(item.path, clip.path)
        }
        try {
            stale.favorites(state, true) {}
            fail("Expected stale source")
        } catch (_: IllegalStateException) {
            assertFalse(favorites.hasEntries())
            assertEquals(0, stale.progress.processed)
        }
        current = original
        val sql = db.openHelper.writableDatabase
        sql.execSQL("""
            CREATE TRIGGER interruptBatch AFTER INSERT ON favorites WHEN NEW.mediaType = 'video'
            BEGIN SELECT RAISE(ABORT, 'interrupted'); END
        """.trimIndent())
        val failed = BatchActionRunner(db, repo) { setOf(item.path, clip.path) }
        try {
            failed.favorites(state, true) {}
            fail("Expected rollback")
        } catch (_: SQLiteException) {
            assertFalse(favorites.hasEntries())
            assertEquals(0, failed.progress.processed)
            assertEquals(0L, db.favoriteRevision.get())
        } finally {
            sql.execSQL("DROP TRIGGER interruptBatch")
        }
    }

    @Test fun oversizedWindowIsRejectedBeforeReadingAnySource() {
        assertThrows(IllegalArgumentException::class.java) {
            runBlocking { repo.visible(List(FavoriteRepository.WINDOW + 1) { item }) }
        }
        assertEquals(0, checks)
    }

    @Test fun boundedPagesKeepStableOrderAndDiscardStaleContinuations() = runBlocking {
        val n = FavoriteRepository.FIRST_PAGE
        val images = (1..n).map {
            photo.copy(mediaStoreId = it.toLong(), path = "$folder/$it.jpg", name = "$it.jpg")
        }
        val selection = save(clip)
        index.upsertMedia(images)
        for (row in images) favorites.insert(FavoriteEntity(FavoriteIdentity("external_primary", "v",
            "image", row.mediaStoreId, 11, 333, 60_000), 1000))
        val first = checkNotNull(repo.page())
        assertEquals(images.map { it.toMediaItemSkeleton() }, first.items)
        val cursor = checkNotNull(first.next)
        val last = checkNotNull(repo.page(cursor))
        assertEquals(listOf(clip), last.items)
        assertNull(last.next)
        assertEquals(first.stamp, last.stamp)
        assertEquals(first.published, last.published)
        assertEquals(first.revision, last.revision)
        current = original.copy(generation = 23)
        assertNull(repo.page(cursor))
        current = original
        db.publishedRevision.incrementAndGet()
        assertNull(repo.page(cursor))
        val next = checkNotNull(repo.page()?.next)
        assertTrue(repo.set(selection, false, 3000))
        assertNull(repo.page(next))
        assertNull(repo.page()?.next)
        assertEquals(2, resolves)
    }

    @Test fun manualAlbumsPageIndependentlyAndSurviveCancelledBatchesAndRebuilds() = runBlocking {
        val albums = VirtualAlbumRepository(db)
        val a = checkNotNull(albums.save(" Photos "))
        val b = checkNotNull(albums.save("Photos B"))
        assertNull(albums.save("PHOTOS"))
        val images = (1..305).map {
            photo.copy(mediaStoreId = 100L + it, name = "$it.jpg", path = "$folder/$it.jpg")
        }
        index.upsertMedia(images)
        val state = selectedRows(images.map { it.toMediaItemSkeleton() } + clip)
        fun runner() = BatchActionRunner(db, repo) { batch -> batch.mapTo(hashSetOf()) { it.path } }
        val interrupted = runner()
        try {
            interrupted.change(state, true, a) { throw kotlinx.coroutines.CancellationException("stop") }
            fail("expected cancellation")
        } catch (_: kotlinx.coroutines.CancellationException) {
            assertEquals(100, interrupted.progress.changed)
            assertEquals(100, repo.page(albumId = a.id)?.items?.size)
        }
        val retry = runner()
        retry.change(state, true, a) {}
        assertEquals(BatchActionRunner.Progress(changed = 206, unchanged = 100), retry.progress)
        val first = checkNotNull(repo.page(albumId = a.id))
        val next = checkNotNull(first.next)
        assertEquals(256, first.items.size)
        assertNull(repo.page(next, b.id))
        assertNull(repo.page(next))
        assertEquals(clip, repo.page(next, a.id)?.items?.last())
        runner().change(selectedRows(listOf(clip)), true, b) {}
        assertNull(repo.page(next, a.id))
        assertNull(db.favoriteWindows.value)
        assertTrue(rows().isEmpty())
        save(clip)
        index.upsertMedia(listOf(video.copy(generationAdded = 93)))
        assertTrue(checkNotNull(repo.page(albumId = b.id)).items.isEmpty())
        index.upsertMedia(listOf(video))
        assertEquals(listOf(clip), repo.page(albumId = b.id)?.items)
        val renamed = checkNotNull(albums.save("New", b))
        assertTrue(runCatching { albums.delete(b) }.isFailure)
        albums.delete(renamed)
        assertNull(repo.page(albumId = b.id))
        assertFalse(db.albumDao().hasMembers(b.id))
        val remove = runner()
        remove.change(state, false, a) {}
        assertEquals(306, remove.progress.changed)
        assertFalse(db.albumDao().hasMembers(a.id))
        assertEquals(listOf(clip), rows())
        assertEquals(video, index.findByPaths(listOf(video.path)).single())
    }

    @Test fun unresolvedManualChangeCannotBeCopiedIntoOtherCollections() = runBlocking {
        val store = VirtualAlbumRepository(db)
        val a = checkNotNull(store.save("A"))
        val b = checkNotNull(store.save("B"))
        val state = selectedRows(listOf(item))
        fun runner() = BatchActionRunner(db, repo) { setOf(item.path) }
        runner().change(state, true, a) {}
        val selection = checkNotNull(repo.selection(item))
        val journal = MediaChangeCoordinator(db)
        val op = checkNotNull(journal.prepare(selection.identity, MediaChangeAction.TRASH))
        assertFalse(repo.set(selection, true, 10))
        val skipped = runner()
        skipped.change(state, true, b) {}
        assertEquals(1, skipped.progress.skipped)
        assertFalse(db.albumDao().hasMembers(b.id))
        assertTrue(runCatching { store.delete(a) }.isFailure)
        assertTrue(journal.resolve(op, MediaChangeCoordinator.Outcome.Cancelled))
        assertEquals(listOf(item), repo.page(albumId = a.id)?.items)
    }

    @Test fun albumPagesUseTheCompositeKeyWithoutSortingTheWholeLibrary() {
        val sql = "EXPLAIN QUERY PLAN " + ALBUM_PAGE_SQL
        val plans = mutableListOf<String>()
        db.openHelper.readableDatabase.query(sql, arrayOf<Any>(1, "image", 0, "external_primary", "v", 257)).use {
            while (it.moveToNext()) plans.add(it.getString(3))
        }
        assertTrue(plans.toString(), plans.any { "SEARCH" in it && "virtual_album_members" in it })
        assertTrue(plans.toString(), plans.any { "SEARCH" in it && "media_items" in it && "virtual_album" !in it })
        assertTrue(plans.toString(), plans.none { "TEMP B-TREE" in it })
    }

    @Test fun timelineAndSizeFilterKeepWildcardAndLiteralSqlCharactersAcrossSavedRules() = runBlocking {
        val zone = java.time.ZoneId.of("Asia/Taipei")
        val month = MediaCategories.range(java.time.YearMonth.of(2024, 2), zone)
        val floor = checkNotNull(MediaCategories.minimum(100))
        val pattern = "相片_%\\iMg*.JpG"
        val filename = "相片_%\\IMG001.jpg"
        val filters = SearchFilterState(dateRange = month, sizeRangeBytes = floor, dateZoneId = zone.id)
        val rule = SavedSearchDefinition(pattern, filters, "date_desc", FolderGroupBy.DATE)
        val decoded = checkNotNull(SavedSearchCodec.decode(SavedSearchCodec.VERSION, SavedSearchCodec.encode(rule)))
        assertEquals(rule, decoded)
        assertEquals(zone, MediaCategories.monthZone(decoded.filters))
        val query = MediaSearchQuery(pattern, NameMatcher.compile(pattern), dateRange = month, sizeRangeBytes = floor)
        val model = photo.copy(name = filename, dateModifiedMs = month.startMsInclusive, sizeBytes = floor.first)
        val rows = listOf(model, model.copy(dateModifiedMs = month.endMsExclusive - 1),
            model.copy(dateModifiedMs = month.endMsExclusive), model.copy(dateModifiedMs = 0),
            model.copy(sizeBytes = floor.first - 1), model.copy(name = "相片XY\\IMG001.jpg"))
            .mapIndexed { i, row -> row.copy(mediaStoreId = i + 100L, path = "$folder/$i/${row.name}") }
        index.upsertMedia(rows)
        val sql = MediaIndexSearchSql.buildQuery(query, rule.sort, 100)
        val expected = listOf(101L, 100L)
        assertEquals(expected, index.searchMediaWindow(sql).map { it.id })
        assertEquals(expected, rows.map { it.toMediaItemSkeleton() }.filter(query::matches)
            .sortedByDescending { it.dateModified }.map { it.id })
    }
}
