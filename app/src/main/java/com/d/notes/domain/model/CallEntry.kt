package com.d.notes.domain.model

/** Call direction/outcome categories exposed by Android's CallLog provider. */
enum class CallType {
    INCOMING,
    OUTGOING,
    MISSED,
    REJECTED,
    BLOCKED,
    UNKNOWN,
}

/** Export status of a call-log entry to Google Sheets. */
enum class ExportState {
    PENDING,
    EXPORTED,
    FAILED,
}

/** Domain representation of a call-log entry queued for Google Sheets export. */
data class CallEntry(
    val stableKey: String,
    val number: String,
    val contactName: String?,
    val callType: CallType,
    val timestampEpochMs: Long,
    val durationSeconds: Long,
    val exportState: ExportState = ExportState.PENDING,
)
