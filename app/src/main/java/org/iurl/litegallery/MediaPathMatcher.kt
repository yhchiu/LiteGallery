package org.iurl.litegallery

import java.io.File

/**
 * Finds a file in a folder's media list by path. The viewer calls this on the main thread with
 * lists of 50k+ items, so it must not touch the file system once per item.
 */
internal object MediaPathMatcher {

    /**
     * Index of the item whose path is [targetPath], or -1. When [hintIndex] already points to
     * [targetPath], it returns in O(1) without scanning. Paths that differ only in how they are
     * written (e.g. "/sdcard/..." and "/storage/emulated/0/..." through a symlink) still match:
     * they are compared by canonical path. Only items with the target's file name are
     * canonicalized, so a 50k-item folder costs a string scan plus a few file system calls
     * instead of 50k of them.
     */
    fun indexOfPath(
        items: List<MediaItem>,
        targetPath: String,
        hintIndex: Int = -1,
        canonicalPath: (String) -> String = ::canonicalOrAbsolute
    ): Int {
        if (hintIndex in items.indices && pathAt(items, hintIndex) == targetPath) {
            return hintIndex
        }

        for (i in items.indices) {
            if (pathAt(items, i) == targetPath) return i
        }

        val fileName = lastPathSegment(targetPath)
        if (fileName.isEmpty()) return -1
        val canonicalTarget = canonicalPath(targetPath)
        for (i in items.indices) {
            val candidatePath = pathAt(items, i)
            if (hasFileName(candidatePath, fileName) && canonicalPath(candidatePath) == canonicalTarget) {
                return i
            }
        }
        return -1
    }

    private fun pathAt(items: List<MediaItem>, index: Int): String =
        if (items is ViewerMediaList) items.pathAt(index) else items[index].path

    /** Whether the last segment of [path] is exactly [fileName]. */
    internal fun hasFileName(path: String, fileName: String): Boolean {
        if (!path.endsWith(fileName)) return false
        val start = path.length - fileName.length
        return start == 0 || isPathSeparator(path[start - 1])
    }

    private fun lastPathSegment(path: String): String {
        val sepIndex = maxOf(path.lastIndexOf('/'), path.lastIndexOf(File.separatorChar))
        return if (sepIndex < 0) path else path.substring(sepIndex + 1)
    }

    private fun isPathSeparator(ch: Char): Boolean = ch == '/' || ch == File.separatorChar

    private fun canonicalOrAbsolute(path: String): String {
        val file = File(path)
        return try {
            file.canonicalPath
        } catch (_: Exception) {
            file.absolutePath
        }
    }
}
