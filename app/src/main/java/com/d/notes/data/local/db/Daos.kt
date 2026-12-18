package com.d.notes.data.local.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow

@Dao
interface RecordingDao {
    @Query("SELECT * FROM recordings ORDER BY modified_at_ms ASC")
    fun observeAll(): Flow<List<RecordingEntity>>

    @Query("SELECT * FROM recordings ORDER BY modified_at_ms ASC")
    suspend fun getAll(): List<RecordingEntity>

    @Query("SELECT * FROM recordings WHERE local_uri = :localUri")
    suspend fun getByUri(localUri: String): RecordingEntity?

    @Upsert
    suspend fun upsert(entities: List<RecordingEntity>)

    @Query("DELETE FROM recordings")
    suspend fun deleteAll()
}

@Dao
interface CallEntryDao {
    @Query("SELECT * FROM call_entries ORDER BY timestamp_ms ASC")
    fun observeAll(): Flow<List<CallEntryEntity>>

    @Query("SELECT * FROM call_entries WHERE export_state = :state ORDER BY timestamp_ms ASC")
    suspend fun getByState(state: String): List<CallEntryEntity>

    /** Returns one row id per entity; -1 means the stable key already existed and was kept as-is. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoringExisting(entities: List<CallEntryEntity>): List<Long>

    @Query(
        "UPDATE call_entries SET export_state = :state, exported_at_ms = :exportedAtMs " +
            "WHERE stable_key IN (:stableKeys)",
    )
    suspend fun updateExportState(stableKeys: List<String>, state: String, exportedAtMs: Long?)

    @Query("SELECT COUNT(*) FROM call_entries WHERE export_state = :state")
    fun observeCountByState(state: String): Flow<Int>

    @Query("DELETE FROM call_entries")
    suspend fun deleteAll()
}

@Dao
interface NoteDao {
    @Query("SELECT * FROM notes ORDER BY pinned DESC, updated_at_ms DESC")
    fun observeAll(): Flow<List<NoteEntity>>

    @Query("SELECT * FROM notes WHERE id = :id")
    suspend fun getById(id: Long): NoteEntity?

    /** Inserts a new note or updates an existing one; returns the row id. */
    @Upsert
    suspend fun upsert(note: NoteEntity): Long

    @Query("DELETE FROM notes WHERE id = :id")
    suspend fun delete(id: Long)

    @Query("DELETE FROM notes")
    suspend fun deleteAll()
}

@Dao
interface SyncCursorDao {
    @Query("SELECT value_ms FROM sync_cursors WHERE name = :name")
    suspend fun get(name: String): Long?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun put(cursor: SyncCursorEntity)

    /** Only ever moves a cursor forward. */
    @Transaction
    suspend fun advance(name: String, candidateMs: Long) {
        val current = get(name)
        if (current == null || candidateMs > current) {
            put(SyncCursorEntity(name, candidateMs))
        }
    }

    @Query("DELETE FROM sync_cursors")
    suspend fun deleteAll()
}

@Dao
interface LocationSampleDao {
    @Insert
    suspend fun insert(entity: LocationSampleEntity)

    @Query("SELECT * FROM location_samples ORDER BY timestamp_ms ASC")
    suspend fun all(): List<LocationSampleEntity>

    @Query("DELETE FROM location_samples WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    @Query("DELETE FROM location_samples WHERE timestamp_ms < :epochMs")
    suspend fun deleteOlderThan(epochMs: Long)

    @Query("DELETE FROM location_samples")
    suspend fun deleteAll()
}
