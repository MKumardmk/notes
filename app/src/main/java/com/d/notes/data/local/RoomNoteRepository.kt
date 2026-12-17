package com.d.notes.data.local

import com.d.notes.data.local.db.AppDatabase
import com.d.notes.data.local.db.EntityMappers.toDomain
import com.d.notes.data.local.db.EntityMappers.toEntity
import com.d.notes.domain.model.Note
import com.d.notes.domain.repository.NoteRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/** Room-backed storage for user notes. */
class RoomNoteRepository(database: AppDatabase) : NoteRepository {

    private val dao = database.noteDao()

    override fun observeNotes(): Flow<List<Note>> =
        dao.observeAll().map { rows -> rows.map { it.toDomain() } }

    override suspend fun getNote(id: Long): Note? = dao.getById(id)?.toDomain()

    override suspend fun saveNote(note: Note): Long {
        val now = System.currentTimeMillis()
        val stamped = note.copy(
            createdAtMs = if (note.createdAtMs == 0L) now else note.createdAtMs,
            updatedAtMs = now,
        )
        return dao.upsert(stamped.toEntity())
    }

    override suspend fun deleteNote(id: Long) = dao.delete(id)
}
