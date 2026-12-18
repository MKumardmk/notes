package com.d.notes.security

import com.d.notes.domain.model.CallType
import com.d.notes.domain.model.Recording
import com.d.notes.domain.model.RecordingState
import com.d.notes.domain.model.SyncPreferences
import java.security.MessageDigest

/**
 * Enforces the Phase 1 safety invariant: local recordings may only be deleted when
 * auto-deletion is enabled, explicit consent is present, and remote upload is verified.
 */
object DeletionGuard {

    fun canDeleteLocally(
        recording: Recording,
        preferences: SyncPreferences,
        hasExplicitConsent: Boolean,
    ): Boolean {
        return preferences.deleteLocalAfterVerifiedUpload &&
            hasExplicitConsent &&
            recording.state == RecordingState.VERIFIED &&
            !recording.driveFileId.isNullOrBlank()
    }
}

/** Produces deterministic keys for call-log entries to prevent duplicate Sheets exports. */
object CallStableKeyGenerator {

    fun generate(
        number: String,
        callType: CallType,
        timestampEpochMs: Long,
        durationSeconds: Long,
    ): String {
        val normalizedNumber = number.trim()
        val payload = "$normalizedNumber|${callType.name}|$timestampEpochMs|$durationSeconds"
        val digest = MessageDigest.getInstance("SHA-256").digest(payload.toByteArray(Charsets.UTF_8))
        return digest.joinToString(separator = "") { byte -> "%02x".format(byte) }
    }
}
