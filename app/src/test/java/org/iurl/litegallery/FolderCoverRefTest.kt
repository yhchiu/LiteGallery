package org.iurl.litegallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class FolderCoverRefTest {
    @Test
    fun concreteVolumesAndLongIdsRoundTripWithoutAPath() {
        for (volume in listOf("external_primary", "0123-abcd")) {
            val ref = checkNotNull(FolderCoverRef.create(volume, Long.MAX_VALUE, 42, "1000-uuid"))
            val saved = ref.encode()
            assertEquals("image-v1|$volume|${Long.MAX_VALUE}|42|1000-uuid", saved)
            assertEquals(saved, FolderCoverRef.decode(saved)?.encode())
        }
    }

    @Test
    fun ambiguousIncompleteOrUnsupportedReferencesNeverBind() {
        for (volume in listOf("", "internal", "external", "a/b", "..", "a|b", "a?b", "a b", "x".repeat(129))) {
            assertNull(FolderCoverRef.create(volume, 7L, 2L, "v1"))
        }
        for (version in listOf("", " ", "bad|key", "bad\nkey", "x".repeat(257))) {
            assertNull(FolderCoverRef.create("external_primary", 7L, 2L, version))
        }
        for (value in listOf(
            "", "/dcim/a.jpg", "content://media/external/images/media/7", "image-v2|disk|1|2|v",
            "video-v1|disk|1|2|v", "image-v1|disk|1|2", "image-v1|disk|01|2|v",
            "image-v1|disk|7|+2|v", "image-v1|disk|0|2|v", "image-v1|disk|1|-1|v",
            "image-v1|disk|9223372036854775808|1|v", "image-v1|disk|7|1|v|x", "1".repeat(513)
        )) assertNull(value, FolderCoverRef.decode(value))
    }
}
