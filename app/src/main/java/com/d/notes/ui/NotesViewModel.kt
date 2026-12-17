package com.d.notes.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.d.notes.AppContainer
import com.d.notes.domain.model.Note
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Drives the notes list and the note editor. */
class NotesViewModel(application: Application) : AndroidViewModel(application) {

    private val repository = AppContainer.get(application).noteRepository

    val notes: StateFlow<List<Note>> = repository.observeNotes()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Snapshot lookup for the editor; emits through a callback on the main thread. */
    fun loadNote(id: Long, onLoaded: (Note?) -> Unit) {
        viewModelScope.launch { onLoaded(repository.getNote(id)) }
    }

    /** Saves a note unless it is blank (a blank new note is discarded). */
    fun saveNote(note: Note) {
        if (note.isBlank) {
            // A previously-saved note emptied by the user is removed; a new blank note is ignored.
            if (note.id != 0L) viewModelScope.launch { repository.deleteNote(note.id) }
            return
        }
        viewModelScope.launch { repository.saveNote(note) }
    }

    fun deleteNote(note: Note) {
        if (note.id != 0L) viewModelScope.launch { repository.deleteNote(note.id) }
    }

    fun togglePin(note: Note) {
        viewModelScope.launch { repository.saveNote(note.copy(pinned = !note.pinned)) }
    }
}
