package org.iurl.litegallery

import android.content.Context
import android.net.Uri
import android.database.sqlite.SQLiteException
import androidx.preference.PreferenceManager
import java.io.File

object TrashBinStore {

    const val TRASH_FILE_PREFIX = ".trashed-"
    const val TRASH_RETENTION_DAYS_KEY = "trash_retention_days"
    const val TRASH_RETENTION_DEFAULT_DAYS = 30

    fun rememberTrashedFile(
        context: Context,
        trashedUri: Uri,
        originalUri: Uri?,
        originalName: String,
        originalPathHint: String? = null,
        trashedAtMs: Long = System.currentTimeMillis()
    ) {
        val normalizedOriginalName = originalName.ifBlank {
            fallbackOriginalNameFromTrashedName(
                trashedUri.lastPathSegment.orEmpty()
            )
        }
        val record = TrashBinDatabase.TrashRecord(
            trashedUri = trashedUri.toString(),
            originalUri = originalUri?.toString(),
            originalName = normalizedOriginalName,
            originalPathHint = originalPathHint,
            trashedAtMs = trashedAtMs,
            fileStamp = resolveScannerPath(trashedUri.toString())?.let { LocalTrash.stamp(File(it)) }
        )
        openDatabase(context).insert(record)
    }

    internal data class Listing(val records: List<TrashBinDatabase.TrashRecord>, val unresolved: Boolean)

    internal fun listing(context: Context): Listing {
        if (!TrashBinDatabase.hasDatabaseFile(context)) return Listing(emptyList(), false)
        val db = openDatabase(context)
        val unresolved = LocalTrash.recover(db)
        return Listing(db.getAllRecords(), unresolved)
    }

    fun getTrashedRecords(context: Context): List<TrashBinDatabase.TrashRecord> = listing(context).records

    fun getTrashedRecord(context: Context, trashedUri: String): TrashBinDatabase.TrashRecord? {
        return openDatabase(context).getRecordByTrashedUri(trashedUri)
    }

    fun removeTrashedUri(context: Context, trashedUri: String) {
        if (trashedUri.isBlank()) return
        openDatabase(context).removeByTrashedUris(listOf(trashedUri))
    }

    fun removeTrashedUris(context: Context, trashedUris: Collection<String>) {
        if (trashedUris.isEmpty()) return
        openDatabase(context).removeByTrashedUris(trashedUris)
    }

    fun fallbackOriginalNameFromTrashedName(trashedName: String): String {
        if (!trashedName.startsWith(TRASH_FILE_PREFIX)) return trashedName

        val payload = trashedName.removePrefix(TRASH_FILE_PREFIX)
        if (payload.isEmpty()) return trashedName

        val firstDash = payload.indexOf('-')
        if (firstDash > 0) {
            val maybeIndex = payload.substring(0, firstDash)
            val remainder = payload.substring(firstDash + 1)
            if (maybeIndex.all { it.isDigit() } && remainder.isNotBlank()) {
                return remainder
            }
        }

        return payload
    }

    fun getTrashRetentionDays(context: Context): Int {
        val prefs = PreferenceManager.getDefaultSharedPreferences(context)
        return prefs.getString(TRASH_RETENTION_DAYS_KEY, TRASH_RETENTION_DEFAULT_DAYS.toString())
            ?.toIntOrNull()
            ?.coerceAtLeast(0)
            ?: TRASH_RETENTION_DEFAULT_DAYS
    }

    fun cleanupExpiredTrash(context: Context, nowMs: Long = System.currentTimeMillis()): CleanupResult {
        val retentionDays = getTrashRetentionDays(context)
        if (retentionDays <= 0 || !TrashBinDatabase.hasDatabaseFile(context)) {
            return CleanupResult(emptyList(), emptyList(), 0)
        }

        return try {
            cleanupVerifiedFiles(openDatabase(context), nowMs - retentionDays * 86_400_000L)
        } catch (_: SQLiteException) {
            // A failed open or migration must not prevent startup or authorize any deletions.
            CleanupResult(emptyList(), emptyList(), 1)
        }
    }

    private fun cleanupVerifiedFiles(db: TrashBinDatabase, thresholdMs: Long): CleanupResult {
        val removedUris = mutableListOf<String>()
        val removedScannerPaths = mutableListOf<String>()
        var failedCount = 0
        for ((uri, key) in db.expiredFiles(thresholdMs)) {
            if (LocalTrash.delete(uri, key)) {
                removedUris.add(uri)
                resolveScannerPath(uri)?.let(removedScannerPaths::add)
            } else {
                failedCount++
            }
        }
        db.removeByTrashedUris(removedUris)

        return CleanupResult(
            removedUris = removedUris,
            removedScannerPaths = removedScannerPaths,
            failedCount = failedCount
        )
    }

    fun resolveScannerPath(reference: String): String? {
        if (reference.isBlank()) return null
        if (reference.startsWith("/")) return reference
        val uri = runCatching { Uri.parse(reference) }.getOrNull() ?: return null
        return when (uri.scheme) {
            "file" -> uri.path?.takeIf { it.isNotBlank() }
            else -> null
        }
    }

    private fun openDatabase(context: Context): TrashBinDatabase {
        return TrashBinDatabase.getInstance(context.applicationContext)
    }

    data class CleanupResult(
        val removedUris: List<String>,
        val removedScannerPaths: List<String>,
        val failedCount: Int
    )
}
