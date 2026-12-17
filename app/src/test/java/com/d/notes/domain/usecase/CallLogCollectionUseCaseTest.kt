package com.d.notes.domain.usecase

import android.provider.CallLog
import com.d.notes.data.local.CallDurationFormatter
import com.d.notes.data.local.CallLogMapper
import com.d.notes.domain.model.CallEntry
import com.d.notes.domain.model.CallType
import com.d.notes.domain.model.ExportState
import com.d.notes.domain.model.NumberMaskingPolicy
import com.d.notes.domain.repository.CallLogRepository
import com.d.notes.security.PhoneNumberMasker
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CallLogCollectionUseCaseTest {

    @Test
    fun `mapper handles incoming outgoing missed types and private numbers`() {
        val incoming = CallLogMapper.toCallEntry("+15551112222", "Alice", CallLog.Calls.INCOMING_TYPE, 1_700_000_001_000L, 65L)
        val outgoing = CallLogMapper.toCallEntry("+15553334444", null, CallLog.Calls.OUTGOING_TYPE, 1_700_000_002_000L, 120L)
        val missed = CallLogMapper.toCallEntry(null, "", CallLog.Calls.MISSED_TYPE, 1_700_000_003_000L, 0L)

        assertEquals(CallType.INCOMING, incoming.callType)
        assertEquals("Alice", incoming.contactName)
        assertEquals(CallType.OUTGOING, outgoing.callType)
        assertNull(outgoing.contactName)
        assertEquals(CallType.MISSED, missed.callType)
        assertEquals(CallLogMapper.PRIVATE_OR_UNKNOWN_NUMBER, missed.number)
        assertEquals(ExportState.PENDING, missed.exportState)
    }

    @Test
    fun `duration formatter and number omission work as expected`() {
        assertEquals("45s", CallDurationFormatter.format(45L))
        assertEquals("2m 5s", CallDurationFormatter.format(125L))
        assertEquals("1h 1m 1s", CallDurationFormatter.format(3661L))
        assertEquals("[Omitted]", PhoneNumberMasker.mask("+15551234567", NumberMaskingPolicy.OMIT))
    }

    @Test
    fun `permission denial disables collection gracefully without crashing`() = runTest {
        val repo = FakeCallLogRepository(
            sourceCalls = listOf(
                CallLogMapper.toCallEntry("+15551112222", null, CallLog.Calls.INCOMING_TYPE, 1_700_000_000_000L, 10L),
            ),
        )
        val useCase = CallLogCollectionUseCase(repo, hasCallLogPermission = { false })

        val result = useCase.collect()
        assertTrue(result is CallCollectionResult.PermissionDenied)
        assertEquals(0, repo.currentCalls().size)
    }

    @Test
    fun `duplicate worker runs do not duplicate calls and do not advance export cursor`() = runTest {
        val call1 = CallLogMapper.toCallEntry("+15551112222", "Alice", CallLog.Calls.INCOMING_TYPE, 1_700_000_100_000L, 30L)
        val call2 = CallLogMapper.toCallEntry("+15559998888", null, CallLog.Calls.MISSED_TYPE, 1_700_000_200_000L, 0L)
        val repo = FakeCallLogRepository(sourceCalls = listOf(call1, call2))
        val useCase = CallLogCollectionUseCase(repo, hasCallLogPermission = { true })

        val firstRun = useCase.collect() as CallCollectionResult.Success
        val secondRun = useCase.collect() as CallCollectionResult.Success

        assertEquals(2, firstRun.newlyQueuedCount)
        assertEquals(2, firstRun.totalPendingCount)
        assertEquals(0, secondRun.newlyQueuedCount)
        assertEquals(2, secondRun.totalPendingCount)
        assertEquals(0L, repo.lastExportedTimestampMs())
    }

    private class FakeCallLogRepository(
        private val sourceCalls: List<CallEntry>,
    ) : CallLogRepository {
        private val calls = MutableStateFlow<List<CallEntry>>(emptyList())
        private var exportedCursor = 0L

        override fun observeCalls(): Flow<List<CallEntry>> = calls

        override fun observePendingCount(): Flow<Int> =
            calls.map { list -> list.count { it.exportState == ExportState.PENDING } }

        override suspend fun getCallsByState(state: ExportState): List<CallEntry> =
            calls.value.filter { it.exportState == state }

        override suspend fun readCallsSince(sinceEpochMs: Long): List<CallEntry> {
            return sourceCalls.filter { it.timestampEpochMs >= sinceEpochMs }
        }

        override suspend fun upsertPendingCalls(calls: List<CallEntry>): Int {
            val map = this.calls.value.associateBy { it.stableKey }.toMutableMap()
            var inserted = 0
            for (entry in calls) {
                if (!map.containsKey(entry.stableKey)) {
                    map[entry.stableKey] = entry
                    inserted++
                }
            }
            this.calls.value = map.values.toList()
            return inserted
        }

        override suspend fun lastExportedTimestampMs(): Long = exportedCursor

        override suspend fun markExported(stableKeys: List<String>, exportedUpToEpochMs: Long) {
            val keySet = stableKeys.toSet()
            calls.value = calls.value.map { entry ->
                if (entry.stableKey in keySet) entry.copy(exportState = ExportState.EXPORTED) else entry
            }
            if (exportedUpToEpochMs > exportedCursor) {
                exportedCursor = exportedUpToEpochMs
            }
        }

        fun currentCalls(): List<CallEntry> = calls.value
    }
}
