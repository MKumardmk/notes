package com.d.notes.domain

/**
 * Sink for detailed sync activity messages. The domain layer logs through this without
 * depending on Android; the data layer provides a file-backed implementation.
 */
fun interface SyncEventLog {
    suspend fun log(area: String, message: String)

    companion object {
        /** A sink that discards everything (used in tests and as a safe default). */
        val NONE = SyncEventLog { _, _ -> }
    }
}
