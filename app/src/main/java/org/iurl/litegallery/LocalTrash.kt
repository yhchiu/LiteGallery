package org.iurl.litegallery

import android.net.Uri
import android.os.Build
import android.system.ErrnoException
import android.system.Os
import android.system.OsConstants
import android.system.StructStat
import org.iurl.litegallery.TrashBinDatabase.TrashRecord
import java.io.File
import java.util.UUID

/** Same-directory local moves only. Call from IO. No MediaStore or document-provider fallback. */
internal object LocalTrash {
    enum class Result { MOVED, PENDING, FAILED }

    private val extensions = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif",
        "mp4", "avi", "mov", "mkv", "3gp", "webm", "m4v", "flv")

    fun supported(file: File) = file.extension.lowercase() in extensions

    private fun StructStat.key(): String? {
        if (!OsConstants.S_ISREG(st_mode) || st_ino == 0L) return null
        val nanos = if (Build.VERSION.SDK_INT >= 27) st_mtim.tv_nsec else 0L
        return "$st_dev/$st_ino/$st_size/$st_mtime/$nanos"
    }

    // Only ENOENT means absent. An ejected card, symlink or denied permission is not proof of loss.
    private fun read(file: File): String? = try {
        checkNotNull(Os.lstat(file.absolutePath).key())
    } catch (e: ErrnoException) {
        if (e.errno != OsConstants.ENOENT) throw e
        null
    }

    fun stamp(file: File): String? = try {
        read(file)
    } catch (_: Exception) {
        null
    }

    private fun hidden(record: TrashRecord): File? {
        val path = TrashBinStore.resolveScannerPath(record.trashedUri) ?: return null
        return File(path).takeIf { it.isAbsolute && it.name.startsWith(TrashBinStore.TRASH_FILE_PREFIX) }
    }

    /** A reservation is committed before touching either path. Never roll a moved file back
     * over a newly-created original. A failed final write leaves a recoverable reservation. */
    @Synchronized
    fun move(db: TrashBinDatabase, item: MediaItem): Result {
        if (item.isRemote) return Result.FAILED
        val source = item.getFile()
        val parent = source.parentFile ?: return Result.FAILED
        if (!source.isAbsolute || !supported(source) || source.name.startsWith(TrashBinStore.TRASH_FILE_PREFIX) ||
            source.name != item.name || item.size <= 0 || item.dateModified <= 0) return Result.FAILED
        val stat = Os.lstat(source.absolutePath)
        val key = stat.key() ?: return Result.FAILED
        if (stat.st_size != item.size || stat.st_mtime != item.dateModified / 1000) return Result.FAILED
        val file = File(parent, "${TrashBinStore.TRASH_FILE_PREFIX}lg-${UUID.randomUUID()}.${source.extension}")
        val record = TrashRecord(Uri.fromFile(file).toString(), Uri.fromFile(source).toString(),
            source.name, source.absolutePath, System.currentTimeMillis(), key, pending = true)
        db.insert(record)
        val moved = moveToUnusedPath(source, file, key)
        if (!moved) {
            if (stamp(source) == key) db.settle(record, moved = false)
            return Result.FAILED
        }
        return try {
            if (read(file) != key) return Result.PENDING
            db.settle(record, moved = true)
            Result.MOVED
        } catch (_: Exception) {
            Result.PENDING
        }
    }

    /** Do not treat exists() followed by renameTo() as exclusive creation. O_EXCL reserves
     * the destination. Only replace our own still-empty reservation. Never copy large media. */
    private fun moveToUnusedPath(source: File, target: File, key: String): Boolean {
        val fd = try {
            Os.open(target.absolutePath, OsConstants.O_WRONLY or OsConstants.O_CREAT or
                OsConstants.O_EXCL or OsConstants.O_NOFOLLOW, OsConstants.S_IRUSR or OsConstants.S_IWUSR)
        } catch (_: Exception) {
            return false
        }
        var reservation: String? = null
        var moved = false
        try {
            reservation = Os.fstat(fd).key() ?: return false
            if (read(source) != key || read(target) != reservation) return false
            Os.rename(source.absolutePath, target.absolutePath)
            moved = true
            return true
        } catch (_: Exception) {
            return false
        } finally {
            if (!moved && reservation != null && stamp(target) == reservation) target.delete()
            runCatching { Os.close(fd) }
        }
    }

    /** Explicit trash open only. Reconcile a previous attempt, never replay a rename. */
    @Synchronized
    fun recover(db: TrashBinDatabase): Boolean {
        val pending = db.pendingMoves()
        var unresolved = pending.size
        for (record in pending) {
            val file = hidden(record) ?: continue
            val original = record.originalPathHint?.let(::File) ?: continue
            val key = record.fileStamp ?: continue
            if (original.parentFile != file.parentFile || original.name != record.originalName) continue
            try {
                val destination = read(file)
                val source = read(original)
                when {
                    destination == key && source != key -> db.settle(record, moved = true)
                    destination == null && source == key -> db.settle(record, moved = false)
                    else -> continue
                }
                unresolved--
            } catch (_: Exception) {
                // An unavailable or ambiguous file stays out of the list and expiry query.
            }
        }
        return unresolved != 0
    }

    fun forDisplay(record: TrashRecord): TrashRecord? {
        if (record.pending) return null
        if (record.trashedUri.startsWith("content://")) return record.takeIf { it.fileStamp == null }
        val current = hidden(record)?.let(::stamp) ?: return null
        if (record.observedStamp == null) return record.copy(observedStamp = current)
        return record.takeIf { it.observedStamp == current }
    }

    @Synchronized
    fun restore(record: TrashRecord, target: File, replaceKey: String? = null): Boolean {
        val source = hidden(record) ?: return false
        if (record.pending || target.parentFile != source.parentFile || target.name in listOf(".", "..") ||
            target.name.startsWith(TrashBinStore.TRASH_FILE_PREFIX)) return false
        val key = record.observedStamp ?: return false
        if (replaceKey == null) return moveToUnusedPath(source, target, key)
        // Only the explicit single-item overwrite prompt can supply this key. Never unlink first.
        if (stamp(source) != key || stamp(target) != replaceKey || key == replaceKey) return false
        return source.renameTo(target)
    }

    @Synchronized
    fun delete(reference: String, expected: String): Boolean {
        val file = File(TrashBinStore.resolveScannerPath(reference) ?: return false)
        if (!file.isAbsolute || !file.name.startsWith(TrashBinStore.TRASH_FILE_PREFIX)) return false
        val actual = stamp(file) ?: return false
        return actual == expected && file.delete()
    }
}
