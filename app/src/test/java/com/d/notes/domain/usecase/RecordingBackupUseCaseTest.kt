package com.d.notes.domain.usecase

import com.d.notes.data.local.AudioFileFilter
import com.d.notes.data.local.StreamingContentHasher
import com.d.notes.domain.model.Recording
import com.d.notes.domain.model.RecordingState
import com.d.notes.domain.model.SyncPreferences
import com.d.notes.domain.repository.CloudDriveRepository
import com.d.notes.domain.repository.RecordingRepository
import com.d.notes.domain.repository.RemoteFileMetadata
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException

class RecordingBackupUseCaseTest {

    @Test
    fun `audio filter detects audio by mime type and supported extensions`() {
        assertTrue(AudioFileFilter.isAudioFile("call_01.m4a", "application/octet-stream"))
        assertTrue(AudioFileFilter.isAudioFile("voice.AMR", null))
        assertTrue(AudioFileFilter.isAudioFile("unknown.bin", "audio/mp4"))
        assertFalse(AudioFileFilter.isAudioFile("notes.txt", "text/plain"))
        assertFalse(AudioFileFilter.isAudioFile("photo.jpg", "image/jpeg"))
    }

    @Test
    fun `streaming content hasher computes deterministic sha256`() {
        val bytes = "sample-audio-bytes".toByteArray()
        val hash1 = StreamingContentHasher.sha256Hex(ByteArrayInputStream(bytes))
        val hash2 = StreamingContentHasher.sha256Hex(ByteArrayInputStream(bytes))

        assertEquals(64, hash1.length)
        assertEquals(hash1, hash2)
    }

    @Test
    fun `sample file uploads and verifies while disabled deletion preserves local copy`() = runTest {
        val recording = sampleRecording("content://tree/call1.m4a", sizeBytes = 2048L, hash = "abc123")
        val localRepo = FakeRecordingRepository(scanned = listOf(recording))
        val cloudRepo = FakeCloudDriveRepository()
        val useCase = RecordingBackupUseCase(localRepo, cloudRepo)

        val summary = useCase.runBackup(
            preferences = basePrefs(deleteLocal = false),
            hasExplicitDeletionConsent = true,
        )

        assertEquals(1, summary.discoveredCount)
        assertEquals(1, summary.uploadedCount)
        assertEquals(1, summary.verifiedCount)
        assertEquals(0, summary.deletedLocallyCount)
        assertEquals(0, summary.failedCount)
        assertTrue(localRepo.deletedUris.isEmpty())
        assertEquals(RecordingState.VERIFIED, localRepo.current("content://tree/call1.m4a")?.state)
    }

    @Test
    fun `interrupted upload keeps local copy and marks failed`() = runTest {
        val recording = sampleRecording("content://tree/call2.m4a", sizeBytes = 4096L, hash = "def456")
        val localRepo = FakeRecordingRepository(scanned = listOf(recording))
        val cloudRepo = FakeCloudDriveRepository(failUpload = true)
        val useCase = RecordingBackupUseCase(localRepo, cloudRepo)

        val summary = useCase.runBackup(
            preferences = basePrefs(deleteLocal = true),
            hasExplicitDeletionConsent = true,
        )

        assertEquals(0, summary.verifiedCount)
        assertEquals(0, summary.deletedLocallyCount)
        assertEquals(1, summary.failedCount)
        assertTrue(localRepo.deletedUris.isEmpty())
        assertEquals(RecordingState.FAILED, localRepo.current("content://tree/call2.m4a")?.state)
    }

    @Test
    fun `repeated sync avoids duplicate uploads`() = runTest {
        val recording = sampleRecording("content://tree/call3.m4a", sizeBytes = 1024L, hash = "hash789")
        val localRepo = FakeRecordingRepository(scanned = listOf(recording))
        val cloudRepo = FakeCloudDriveRepository()
        val useCase = RecordingBackupUseCase(localRepo, cloudRepo)

        val firstRun = useCase.runBackup(basePrefs(deleteLocal = false), hasExplicitDeletionConsent = false)
        val secondRun = useCase.runBackup(basePrefs(deleteLocal = false), hasExplicitDeletionConsent = false)

        assertEquals(1, firstRun.uploadedCount)
        assertEquals(0, secondRun.uploadedCount)
        assertEquals(1, cloudRepo.uploadCalls)
    }

    @Test
    fun `remote size or hash mismatch blocks deletion`() = runTest {
        val recording = sampleRecording("content://tree/call4.m4a", sizeBytes = 5000L, hash = "expected-hash")
        val localRepo = FakeRecordingRepository(scanned = listOf(recording))
        val cloudRepo = FakeCloudDriveRepository(overrideRemoteSize = 4999L)
        val useCase = RecordingBackupUseCase(localRepo, cloudRepo)

        val summary = useCase.runBackup(
            preferences = basePrefs(deleteLocal = true),
            hasExplicitDeletionConsent = true,
        )

        assertEquals(0, summary.verifiedCount)
        assertEquals(0, summary.deletedLocallyCount)
        assertEquals(1, summary.failedCount)
        assertTrue(localRepo.deletedUris.isEmpty())
        assertEquals(RecordingState.FAILED, localRepo.current("content://tree/call4.m4a")?.state)
    }

    @Test
    fun `verified upload with explicit consent and opt-in deletes local copy`() = runTest {
        val recording = sampleRecording("content://tree/call5.m4a", sizeBytes = 2048L, hash = "good-hash")
        val localRepo = FakeRecordingRepository(scanned = listOf(recording))
        val cloudRepo = FakeCloudDriveRepository()
        val useCase = RecordingBackupUseCase(localRepo, cloudRepo)

        val summary = useCase.runBackup(
            preferences = basePrefs(deleteLocal = true),
            hasExplicitDeletionConsent = true,
        )

        assertEquals(1, summary.verifiedCount)
        assertEquals(1, summary.deletedLocallyCount)
        assertEquals(listOf("content://tree/call5.m4a"), localRepo.deletedUris)
        assertEquals(RecordingState.DELETED_LOCALLY, localRepo.current("content://tree/call5.m4a")?.state)
    }

    @Test
    fun `item left UPLOADING by a killed run is retried`() = runTest {
        val recording = sampleRecording("content://tree/stuck.m4a", sizeBytes = 100L, hash = "h-stuck")
            .copy(state = RecordingState.UPLOADING)
        val localRepo = FakeRecordingRepository(scanned = listOf(recording)).apply {
            upsertRecordings(listOf(recording))
        }
        val useCase = RecordingBackupUseCase(localRepo, FakeCloudDriveRepository())

        val summary = useCase.runBackup(basePrefs(deleteLocal = false), hasExplicitDeletionConsent = false)

        assertEquals(1, summary.verifiedCount)
        assertEquals(RecordingState.VERIFIED, localRepo.current("content://tree/stuck.m4a")?.state)
    }

    @Test
    fun `same-named remote file with different content is not reused`() = runTest {
        val recording = sampleRecording("content://tree/dup.m4a", sizeBytes = 300L, hash = "local-hash")
        val localRepo = FakeRecordingRepository(scanned = listOf(recording))
        val cloudRepo = FakeCloudDriveRepository().apply {
            uploaded["other"] = RemoteFileMetadata("other", "dup.m4a", sizeBytes = 999L, sha256Checksum = "other-hash")
        }
        val useCase = RecordingBackupUseCase(localRepo, cloudRepo)

        val summary = useCase.runBackup(basePrefs(deleteLocal = false), hasExplicitDeletionConsent = false)

        assertEquals(0, summary.reusedExistingCount)
        assertEquals(1, summary.uploadedCount)
        assertEquals(1, summary.verifiedCount)
        assertEquals("drive-1", localRepo.current("content://tree/dup.m4a")?.driveFileId)
    }

    @Test
    fun `interrupted upload resumes with its saved session on the next run`() = runTest {
        val recording = sampleRecording("content://tree/big.m4a", sizeBytes = 10_000L, hash = "big-hash")
        val localRepo = FakeRecordingRepository(scanned = listOf(recording))
        val cloudRepo = FakeCloudDriveRepository(failUpload = true)
        val useCase = RecordingBackupUseCase(localRepo, cloudRepo)

        useCase.runBackup(basePrefs(deleteLocal = false), hasExplicitDeletionConsent = false)
        assertEquals("session-1", localRepo.current("content://tree/big.m4a")?.uploadSessionUri)

        cloudRepo.failUpload = false
        val second = useCase.runBackup(basePrefs(deleteLocal = false), hasExplicitDeletionConsent = false)

        assertEquals(listOf(null, "session-1"), cloudRepo.sessionsReceived)
        assertEquals(1, second.verifiedCount)
        assertEquals(null, localRepo.current("content://tree/big.m4a")?.uploadSessionUri)
    }

    @Test
    fun `failed local delete keeps the item verified with an explanation`() = runTest {
        val recording = sampleRecording("content://tree/ro.m4a", sizeBytes = 50L, hash = "ro-hash")
        val localRepo = FakeRecordingRepository(scanned = listOf(recording)).apply { deleteSucceeds = false }
        val useCase = RecordingBackupUseCase(localRepo, FakeCloudDriveRepository())

        val summary = useCase.runBackup(basePrefs(deleteLocal = true), hasExplicitDeletionConsent = true)

        assertEquals(0, summary.deletedLocallyCount)
        val stored = localRepo.current("content://tree/ro.m4a")
        assertEquals(RecordingState.VERIFIED, stored?.state)
        assertTrue(stored?.lastError.orEmpty().contains("could not be deleted"))
    }

    private fun basePrefs(deleteLocal: Boolean) = SyncPreferences(
        safTreeUri = "content://tree/root",
        driveFolderId = "drive-folder-1",
        deleteLocalAfterVerifiedUpload = deleteLocal,
    )

    private fun sampleRecording(uri: String, sizeBytes: Long, hash: String) = Recording(
        localUri = uri,
        name = uri.substringAfterLast('/'),
        mimeType = "audio/mp4",
        sizeBytes = sizeBytes,
        modifiedAtEpochMs = 1_700_000_000_000L,
        contentHash = hash,
    )

    private class FakeRecordingRepository(
        private val scanned: List<Recording>,
    ) : RecordingRepository {
        private val state = MutableStateFlow<List<Recording>>(emptyList())
        val deletedUris = mutableListOf<String>()

        var deleteSucceeds = true

        override fun observeRecordings(): Flow<List<Recording>> = state

        override suspend fun getRecordings(): List<Recording> = state.value

        override suspend fun scanSelectedFolder(treeUri: String): List<Recording> = scanned

        override suspend fun upsertRecordings(recordings: List<Recording>) {
            val map = state.value.associateBy { it.localUri }.toMutableMap()
            recordings.forEach { map[it.localUri] = it }
            state.value = map.values.toList()
        }

        override suspend fun deleteLocalRecording(localUri: String): Boolean {
            if (!deleteSucceeds) return false
            deletedUris += localUri
            return true
        }

        fun current(uri: String): Recording? = state.value.firstOrNull { it.localUri == uri }
    }

    private class FakeCloudDriveRepository(
        var failUpload: Boolean = false,
        private val overrideRemoteSize: Long? = null,
    ) : CloudDriveRepository {
        var uploadCalls = 0
        val uploaded = mutableMapOf<String, RemoteFileMetadata>()
        val sessionsReceived = mutableListOf<String?>()

        override suspend fun findExistingFile(
            driveFolderId: String,
            fileName: String,
            contentHash: String?,
            sizeBytes: Long,
        ): Result<RemoteFileMetadata?> {
            val match = uploaded.values.firstOrNull { it.name == fileName }
            return Result.success(match)
        }

        override suspend fun uploadRecording(
            recording: Recording,
            driveFolderId: String,
            onSessionStarted: suspend (String) -> Unit,
        ): Result<String> {
            uploadCalls++
            sessionsReceived += recording.uploadSessionUri
            if (recording.uploadSessionUri == null) onSessionStarted("session-$uploadCalls")
            if (failUpload) {
                return Result.failure(IOException("Simulated network drop"))
            }
            val id = "drive-${uploadCalls}"
            uploaded[id] = RemoteFileMetadata(
                driveFileId = id,
                name = recording.name,
                sizeBytes = overrideRemoteSize ?: recording.sizeBytes,
                sha256Checksum = recording.contentHash,
            )
            return Result.success(id)
        }

        override suspend fun fetchRemoteMetadata(driveFileId: String): Result<RemoteFileMetadata> {
            val meta = uploaded[driveFileId]
                ?: return Result.failure(IllegalStateException("Missing remote file $driveFileId"))
            return Result.success(meta)
        }

        override suspend fun findOrCreateFolder(name: String): Result<String> = Result.success("folder")

        override suspend fun findAppFileId(name: String, mimeType: String): Result<String?> = Result.success(null)

        override suspend fun renameFile(fileId: String, newName: String): Result<Unit> = Result.success(Unit)

        override suspend fun upsertTextFile(driveFolderId: String, name: String, content: String): Result<String> =
            Result.success("text-file")
    }
}
