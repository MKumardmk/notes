package com.d.notes.data.local

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.d.notes.data.local.db.AppDatabase
import com.d.notes.domain.model.CallEntry
import com.d.notes.domain.model.CallType
import com.d.notes.domain.model.ExportState
import com.d.notes.domain.model.Note
import com.d.notes.domain.model.Recording
import com.d.notes.domain.model.RecordingState
import org.junit.Assert.assertTrue
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class RoomRepositoriesTest {

    private lateinit var context: Context
    private lateinit var db: AppDatabase
    private lateinit var calls: RoomCallLogRepository
    private lateinit var recordings: RoomRecordingRepository
    private lateinit var notes: RoomNoteRepository

    @Before
    fun setUp() {
        context = ApplicationProvider.getApplicationContext()
        db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        calls = RoomCallLogRepository(db, CallLogReader(context))
        recordings = RoomRecordingRepository(context, db)
        notes = RoomNoteRepository(db)
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun reInsertingAnExportedCallNeverResetsItToPending() = runTest {
        val call = CallEntry("k1", "+1", null, CallType.INCOMING, 1_000L, 10L)
        assertEquals(1, calls.upsertPendingCalls(listOf(call)))
        calls.markExported(listOf("k1"), exportedUpToEpochMs = 1_000L)

        assertEquals(0, calls.upsertPendingCalls(listOf(call)))
        assertEquals(ExportState.EXPORTED, calls.getCallsByState(ExportState.EXPORTED).single().exportState)
        assertEquals(0, calls.observePendingCount().first())
    }

    @Test
    fun exportCursorOnlyMovesForward() = runTest {
        calls.upsertPendingCalls(
            listOf(
                CallEntry("a", "+1", null, CallType.OUTGOING, 5_000L, 1L),
                CallEntry("b", "+2", null, CallType.OUTGOING, 2_000L, 1L),
            ),
        )
        calls.markExported(listOf("a"), 5_000L)
        calls.markExported(listOf("b"), 2_000L)

        assertEquals(5_000L, calls.lastExportedTimestampMs())
    }

    @Test
    fun recordingUpsertKeepsLatestStateAndSession() = runTest {
        val rec = Recording("content://x/1", "1.m4a", "audio/mp4", 10L, 1L, "h")
        recordings.upsertRecordings(listOf(rec.copy(state = RecordingState.UPLOADING, uploadSessionUri = "s")))
        recordings.upsertRecordings(listOf(rec.copy(state = RecordingState.FAILED, uploadSessionUri = "s")))

        val stored = recordings.getRecordings().single()
        assertEquals(RecordingState.FAILED, stored.state)
        assertEquals("s", stored.uploadSessionUri)
    }

    @Test
    fun clearLocalDataWipesQueuesAndCursor() = runTest {
        calls.upsertPendingCalls(listOf(CallEntry("k", "+1", null, CallType.MISSED, 9L, 0L)))
        calls.markExported(listOf("k"), 9L)
        recordings.upsertRecordings(listOf(Recording("content://x/2", "2.m4a", "audio/mp4", 1L, 1L)))

        db.clearLocalData()

        assertEquals(0, calls.observeCalls().first().size)
        assertEquals(0L, calls.lastExportedTimestampMs())
        assertEquals(0, recordings.getRecordings().size)
    }

    @Test
    fun savingNoteStampsTimestampsAndPinnedNotesSortFirst() = runTest {
        val plainId = notes.saveNote(Note(title = "Plain", content = "a"))
        val pinnedId = notes.saveNote(Note(title = "Pinned", content = "b", pinned = true))

        val stored = notes.observeNotes().first()
        assertEquals(2, stored.size)
        // Pinned note comes first regardless of update time.
        assertEquals(pinnedId, stored.first().id)
        val plain = notes.getNote(plainId)!!
        assertTrue(plain.createdAtMs > 0L && plain.updatedAtMs > 0L)
    }

    @Test
    fun deletingNoteRemovesItButClearLocalDataKeepsNotes() = runTest {
        val keepId = notes.saveNote(Note(title = "Keep"))
        val dropId = notes.saveNote(Note(title = "Drop"))

        notes.deleteNote(dropId)
        assertEquals(keepId, notes.observeNotes().first().single().id)

        // Sync reset must never wipe personal notes.
        recordings.upsertRecordings(listOf(Recording("content://x/9", "9.m4a", "audio/mp4", 1L, 1L)))
        db.clearLocalData()
        assertEquals(1, notes.observeNotes().first().size)
    }
}
