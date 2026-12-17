package com.d.notes.security

import com.d.notes.domain.model.CallType
import com.d.notes.domain.model.NumberMaskingPolicy
import com.d.notes.domain.model.Recording
import com.d.notes.domain.model.RecordingState
import com.d.notes.domain.model.SyncPreferences
import java.security.MessageDigest

/** Formats phone numbers according to the user's configured [NumberMaskingPolicy]. */
object PhoneNumberMasker {

    fun mask(number: String, policy: NumberMaskingPolicy): String {
        val trimmed = number.trim()
        if (trimmed.isEmpty() || policy == NumberMaskingPolicy.NONE) {
            return trimmed
        }
        return when (policy) {
            NumberMaskingPolicy.NONE -> trimmed
            NumberMaskingPolicy.OMIT -> "[Omitted]"
            NumberMaskingPolicy.LAST_4 -> {
                if (trimmed.length <= 4) "*".repeat(trimmed.length)
                else "*".repeat(trimmed.length - 4) + trimmed.takeLast(4)
            }
            NumberMaskingPolicy.MASK_MIDDLE -> {
                if (trimmed.length <= 4) {
                    "*".repeat(trimmed.length)
                } else {
                    val prefix = trimmed.take(2)
                    val suffix = trimmed.takeLast(2)
                    prefix + "*".repeat(trimmed.length - 4) + suffix
                }
            }
        }
    }
}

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
