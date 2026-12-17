package com.d.notes.data.local

import android.content.Context
import android.provider.CallLog
import com.d.notes.domain.model.CallEntry
import com.d.notes.domain.model.CallType
import com.d.notes.domain.model.ExportState
import com.d.notes.security.CallStableKeyGenerator

/** Maps Android [CallLog.Calls] raw fields into domain [CallEntry] instances. */
object CallLogMapper {

    const val PRIVATE_OR_UNKNOWN_NUMBER = "Private / Unknown"

    fun mapCallType(androidType: Int): CallType = when (androidType) {
        CallLog.Calls.INCOMING_TYPE -> CallType.INCOMING
        CallLog.Calls.OUTGOING_TYPE -> CallType.OUTGOING
        CallLog.Calls.MISSED_TYPE -> CallType.MISSED
        CallLog.Calls.REJECTED_TYPE -> CallType.REJECTED
        CallLog.Calls.BLOCKED_TYPE -> CallType.BLOCKED
        else -> CallType.UNKNOWN
    }

    fun normalizeNumber(rawNumber: String?): String {
        val trimmed = rawNumber?.trim().orEmpty()
        return if (trimmed.isEmpty()) PRIVATE_OR_UNKNOWN_NUMBER else trimmed
    }

    fun toCallEntry(
        rawNumber: String?,
        cachedName: String?,
        androidType: Int,
        timestampEpochMs: Long,
        durationSeconds: Long,
    ): CallEntry {
        val normalizedNumber = normalizeNumber(rawNumber)
        val callType = mapCallType(androidType)
        val safeDuration = durationSeconds.coerceAtLeast(0L)
        val stableKey = CallStableKeyGenerator.generate(
            number = normalizedNumber,
            callType = callType,
            timestampEpochMs = timestampEpochMs,
            durationSeconds = safeDuration,
        )
        return CallEntry(
            stableKey = stableKey,
            number = normalizedNumber,
            contactName = cachedName?.trim()?.takeIf { it.isNotEmpty() },
            callType = callType,
            timestampEpochMs = timestampEpochMs,
            durationSeconds = safeDuration,
            exportState = ExportState.PENDING,
        )
    }
}

/** Formats call durations in seconds into human-readable strings for Sheets/UI. */
object CallDurationFormatter {
    fun format(durationSeconds: Long): String {
        val safe = durationSeconds.coerceAtLeast(0L)
        val hours = safe / 3600
        val minutes = (safe % 3600) / 60
        val seconds = safe % 60
        return when {
            hours > 0 -> "${hours}h ${minutes}m ${seconds}s"
            minutes > 0 -> "${minutes}m ${seconds}s"
            else -> "${seconds}s"
        }
    }
}

/**
 * Reads permitted call-log metadata incrementally from [CallLog.Calls.CONTENT_URI],
 * sorted ascending by timestamp with a configurable overlap window to catch late entries.
 */
class CallLogReader(
    private val context: Context,
) {
    fun readCallsSince(sinceEpochMs: Long): List<CallEntry> {
        val projection = arrayOf(
            CallLog.Calls.NUMBER,
            CallLog.Calls.CACHED_NAME,
            CallLog.Calls.TYPE,
            CallLog.Calls.DATE,
            CallLog.Calls.DURATION,
        )
        val selection = "${CallLog.Calls.DATE} >= ?"
        val selectionArgs = arrayOf(sinceEpochMs.coerceAtLeast(0L).toString())
        val sortOrder = "${CallLog.Calls.DATE} ASC"

        val results = mutableListOf<CallEntry>()
        val cursor = try {
            context.contentResolver.query(
                CallLog.Calls.CONTENT_URI,
                projection,
                selection,
                selectionArgs,
                sortOrder,
            )
        } catch (e: SecurityException) {
            // Surface the denial instead of looking like an empty call log.
            throw CallLogPermissionException(e)
        }

        cursor?.use { c ->
            val numberIdx = c.getColumnIndexOrThrow(CallLog.Calls.NUMBER)
            val nameIdx = c.getColumnIndexOrThrow(CallLog.Calls.CACHED_NAME)
            val typeIdx = c.getColumnIndexOrThrow(CallLog.Calls.TYPE)
            val dateIdx = c.getColumnIndexOrThrow(CallLog.Calls.DATE)
            val durationIdx = c.getColumnIndexOrThrow(CallLog.Calls.DURATION)

            while (c.moveToNext()) {
                results += CallLogMapper.toCallEntry(
                    rawNumber = c.getString(numberIdx),
                    cachedName = c.getString(nameIdx),
                    androidType = c.getInt(typeIdx),
                    timestampEpochMs = c.getLong(dateIdx),
                    durationSeconds = c.getLong(durationIdx),
                )
            }
        }
        return results
    }
}

/** READ_CALL_LOG is not granted (or was revoked while reading). */
class CallLogPermissionException(cause: Throwable? = null) :
    SecurityException("READ_CALL_LOG not granted", cause)
