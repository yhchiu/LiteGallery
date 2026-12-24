package org.iurl.litegallery

import com.hierynomus.msfscc.FileAttributes
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbClientEntryFilterTest {

    private val archiveAttr = FileAttributes.FILE_ATTRIBUTE_ARCHIVE.value
    private val dirAttr = FileAttributes.FILE_ATTRIBUTE_DIRECTORY.value
    private val hiddenAttr = FileAttributes.FILE_ATTRIBUTE_HIDDEN.value

    @Test
    fun regularEntriesAndInternalDotsAreIncluded() {
        assertTrue(SmbClient.shouldIncludeEntry("IMG_0001.jpg", archiveAttr))
        assertTrue(SmbClient.shouldIncludeEntry("Vacation", dirAttr))
        assertTrue(SmbClient.shouldIncludeEntry("trip.2026.photo.jpg", archiveAttr))
        assertTrue(SmbClient.shouldIncludeEntry("Archive.", dirAttr))
    }

    @Test
    fun emptyAndNavigationEntriesAreExcluded() {
        assertFalse(SmbClient.shouldIncludeEntry("", archiveAttr))
        assertFalse(SmbClient.shouldIncludeEntry(".", dirAttr))
        assertFalse(SmbClient.shouldIncludeEntry("..", dirAttr))
    }

    @Test
    fun hiddenAttributeEntriesAreExcluded() {
        assertFalse(SmbClient.shouldIncludeEntry("Thumbs.db", archiveAttr or hiddenAttr))
        assertFalse(SmbClient.shouldIncludeEntry("System", dirAttr or hiddenAttr))
    }

    @Test
    fun dotPrefixedEntriesAreExcludedWithoutHiddenFlag() {
        assertFalse(SmbClient.shouldIncludeEntry("._IMG_0001.jpg", archiveAttr))
        assertFalse(SmbClient.shouldIncludeEntry(".DS_Store", archiveAttr))
        assertFalse(SmbClient.shouldIncludeEntry(".Spotlight-V100", dirAttr))
    }
}
