package com.d.notes.worker

import com.d.notes.data.cloud.AuthRequiredException
import com.d.notes.data.cloud.HttpStatusException
import com.d.notes.data.local.CallLogPermissionException
import com.d.notes.data.local.SafAccessLostException
import java.io.IOException

/** Categorizes background sync failures to decide between exponential backoff retry and pausing. */
enum class SyncFailureKind {
    TRANSIENT_NETWORK,
    AUTH_REVOKED_OR_EXPIRED,
    SAF_ACCESS_LOST,
    PERMISSION_DENIED,
    DESTINATION_MISSING,
    PERMANENT_OTHER,
}

/** Classifies exceptions into actionable [SyncFailureKind]s by type and HTTP status, not message text. */
object SyncErrorClassifier {

    private val RATE_LIMIT_REASONS = setOf("rateLimitExceeded", "userRateLimitExceeded")

    fun classify(throwable: Throwable): SyncFailureKind = when (throwable) {
        is AuthRequiredException -> SyncFailureKind.AUTH_REVOKED_OR_EXPIRED
        is SafAccessLostException -> SyncFailureKind.SAF_ACCESS_LOST
        is CallLogPermissionException -> SyncFailureKind.PERMISSION_DENIED
        is HttpStatusException -> classifyHttp(throwable)
        is IOException -> SyncFailureKind.TRANSIENT_NETWORK
        else -> throwable.cause?.takeIf { it !== throwable }?.let(::classify) ?: SyncFailureKind.PERMANENT_OTHER
    }

    private fun classifyHttp(e: HttpStatusException): SyncFailureKind = when {
        e.code == 401 -> SyncFailureKind.AUTH_REVOKED_OR_EXPIRED
        e.code == 403 && e.reason in RATE_LIMIT_REASONS -> SyncFailureKind.TRANSIENT_NETWORK
        // Missing scope or revoked app access.
        e.code == 403 && e.reason in setOf("insufficientPermissions", "forbidden", "appNotAuthorizedToFile") ->
            SyncFailureKind.AUTH_REVOKED_OR_EXPIRED
        e.code == 404 -> SyncFailureKind.DESTINATION_MISSING
        e.code == 408 || e.code == 429 || e.code >= 500 -> SyncFailureKind.TRANSIENT_NETWORK
        else -> SyncFailureKind.PERMANENT_OTHER
    }

    /** The most actionable kind among several failures (user action beats retry beats other). */
    fun mostSevere(errors: List<Throwable>): SyncFailureKind? =
        errors.map(::classify).minByOrNull { PRIORITY.indexOf(it) }

    private val PRIORITY = listOf(
        SyncFailureKind.AUTH_REVOKED_OR_EXPIRED,
        SyncFailureKind.SAF_ACCESS_LOST,
        SyncFailureKind.PERMISSION_DENIED,
        SyncFailureKind.DESTINATION_MISSING,
        SyncFailureKind.TRANSIENT_NETWORK,
        SyncFailureKind.PERMANENT_OTHER,
    )

    fun shouldRetry(kind: SyncFailureKind): Boolean = kind == SyncFailureKind.TRANSIENT_NETWORK

    fun userActionMessage(kind: SyncFailureKind): String = when (kind) {
        SyncFailureKind.TRANSIENT_NETWORK -> "Temporary network error; will retry automatically."
        SyncFailureKind.AUTH_REVOKED_OR_EXPIRED -> "Google authorization expired or was revoked. Please reconnect your Google account."
        SyncFailureKind.SAF_ACCESS_LOST -> "Recording folder access was lost. Please re-select your folder."
        SyncFailureKind.PERMISSION_DENIED -> "Call Log permission is required. Grant READ_CALL_LOG in Permissions."
        SyncFailureKind.DESTINATION_MISSING -> "The Drive folder or spreadsheet was not found. Reconnect your Google account to set them up again."
        SyncFailureKind.PERMANENT_OTHER -> "Some items failed to sync. They will be retried on the next sync."
    }
}

/** Ensures status messages shown in the app never expose phone numbers. */
object NotificationTextSanitizer {
    private val phoneLikePattern = Regex("""\+?\d[\d\-\s().]{5,}\d""")

    fun sanitize(message: String): String {
        return phoneLikePattern.replace(message, "[redacted]")
    }
}
