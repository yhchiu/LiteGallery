package org.iurl.litegallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Test

class RemoteDirectorySearchTest {
    @Test
    fun filtersOnlyNamesInTheSuppliedDirectoryAndRestoresTheSameList() {
        for (scheme in listOf("smb", "nfs")) {
            fun entry(name: String, folder: Boolean) =
                RemoteFileInfo(name, "$scheme://host/hidden/$name", folder, 0, 0, !folder, false)
            val list = listOf(entry("台北", true), entry("台北_001.JPG", false), entry("other", true))
            assertEquals(list.take(2), filterRemoteDirectory(list, "台北*"))
            assertEquals(listOf(list[1]), filterRemoteDirectory(list, "*.jpg"))
            assertEquals(emptyList<RemoteFileInfo>(), filterRemoteDirectory(list, "hidden"))
            assertSame(list, filterRemoteDirectory(list, ""))
        }
    }
}
