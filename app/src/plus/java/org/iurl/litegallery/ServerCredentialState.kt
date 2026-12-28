package org.iurl.litegallery

/** Saved descriptors never contain a decrypted password. */
sealed class ServerCredentialState {
    object Empty : ServerCredentialState()
    object Reenter : ServerCredentialState()
    data class Encrypted(val payload: String) : ServerCredentialState() {
        override fun toString() = "Encrypted"
    }
}

/** Do not attach JSON, provider messages or server details to these errors. */
sealed class ServerStoreException : Exception() {
    class Encryption : ServerStoreException()
    class Locked(val serverId: String) : ServerStoreException()
    class Corrupt : ServerStoreException()
    class WriteFailed : ServerStoreException()
    class Conflict : ServerStoreException()
}
