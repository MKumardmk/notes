package com.d.notes.ui

/** Navigation routes for the notes home, note editor, onboarding, backup hub, and settings. */
object AppRoutes {
    const val NOTES = "notes"
    const val NOTE_EDITOR = "note_editor"
    const val NOTE_ID_ARG = "noteId"
    const val WELCOME = "welcome"
    const val FOLDER = "folder"
    const val ACCOUNT = "account"
    const val DASHBOARD = "dashboard"
    const val SETTINGS = "settings"

    fun noteEditor(noteId: Long) = "$NOTE_EDITOR/$noteId"
}
