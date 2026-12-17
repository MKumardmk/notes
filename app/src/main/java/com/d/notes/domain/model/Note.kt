package com.d.notes.domain.model

/** A user-authored note shown on the home screen. */
data class Note(
    val id: Long = 0,
    val title: String = "",
    val content: String = "",
    val colorIndex: Int = 0,
    val pinned: Boolean = false,
    val createdAtMs: Long = 0,
    val updatedAtMs: Long = 0,
) {
    val isBlank: Boolean get() = title.isBlank() && content.isBlank()
}
