package org.iurl.litegallery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SmbClientCacheKeyTest {

    @Test
    fun keysNormalizeHostAndShareCase() {
        val upper = NetworkServerConfig(
            id = "1",
            displayName = "NAS",
            host = "NAS.EXAMPLE",
            share = "Photos",
            username = "alice"
        )
        val lower = upper.copy(host = " nas.example ", share = "photos")

        assertEquals(SmbClient.connectionKey("NAS.EXAMPLE"), SmbClient.connectionKey("nas.example"))
        assertEquals(SmbClient.sessionKey(upper), SmbClient.sessionKey(lower))
        assertEquals(SmbClient.shareKey(upper, "PHOTOS"), SmbClient.shareKey(lower, "photos"))
    }

    @Test
    fun guestSessionKeyNeverCollidesWithAuthenticatedUserOnSameHost() {
        val user = NetworkServerConfig(
            id = "u",
            displayName = "NAS",
            host = "nas.example",
            username = "alice",
            isGuest = false
        )
        val guest = user.copy(id = "g", isGuest = true)

        assertNotEquals(SmbClient.sessionKey(user), SmbClient.sessionKey(guest))
        assertNotEquals(SmbClient.shareKey(user, "Public"), SmbClient.shareKey(guest, "Public"))
    }

    @Test
    fun belongsToHostMatchesCaseInsensitivelyWithoutPrefixCollisions() {
        val config = NetworkServerConfig(
            id = "1",
            displayName = "NAS",
            host = "NAS.EXAMPLE",
            username = "alice"
        )
        val sessionKey = SmbClient.sessionKey(config)
        val shareKey = SmbClient.shareKey(config, "Photos")

        assertTrue(SmbClient.belongsToHost(sessionKey, "nas.example"))
        assertTrue(SmbClient.belongsToHost(shareKey, "NAS.example"))
        assertFalse(SmbClient.belongsToHost(sessionKey, "nas"))
        assertFalse(SmbClient.belongsToHost(sessionKey, "other.example"))
    }
}
