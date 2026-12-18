package com.d.notes.ui.screens

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.d.notes.R
import com.d.notes.domain.model.Note
import com.d.notes.ui.theme.noteColor

/** Number of taps on the hidden app-bar control required to open the backup section. */
private const val BACKUP_UNLOCK_TAPS = 10

/** The 10 taps must all land within this window, or the counter resets to 0. */
private const val BACKUP_WINDOW_MS = 10_000L

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun NotesHomeScreen(
    notes: List<Note>,
    onAddNote: () -> Unit,
    onOpenNote: (Note) -> Unit,
    onTogglePin: (Note) -> Unit,
    onOpenBackup: () -> Unit,
) {
    val dark = isSystemInDarkTheme()
    // Hidden entry to the backup section: an invisible icon in the app-bar corner that
    // only opens the section after 10 taps within BACKUP_WINDOW_MS, so the app looks like
    // a plain notes app. The first tap starts the window; if 10 are not reached in time it
    // resets to 0 and the next tap starts a fresh window.
    var backupTapCount by remember { mutableIntStateOf(0) }
    var backupWindowStartMs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(backupWindowStartMs) {
        if (backupWindowStartMs != 0L && backupTapCount in 1 until BACKUP_UNLOCK_TAPS) {
            kotlinx.coroutines.delay(BACKUP_WINDOW_MS)
            if (backupTapCount < BACKUP_UNLOCK_TAPS) backupTapCount = 0
        }
    }
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Notes", fontWeight = FontWeight.Bold) },
                actions = {
                    // No ripple (indication = null): tapping shows no circle, keeping the control hidden.
                    Box(
                        modifier = Modifier
                            .size(48.dp)
                            .clickable(
                                interactionSource = remember { MutableInteractionSource() },
                                indication = null,
                            ) {
                                if (backupTapCount == 0) backupWindowStartMs = System.currentTimeMillis()
                                backupTapCount++
                                if (backupTapCount >= BACKUP_UNLOCK_TAPS) {
                                    backupTapCount = 0
                                    onOpenBackup()
                                }
                            },
                        contentAlignment = Alignment.Center,
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_cloud_backup),
                            contentDescription = null,
                            // Same colour as the app bar, so the control is invisible but still tappable.
                            tint = MaterialTheme.colorScheme.primaryContainer,
                        )
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    actionIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onAddNote,
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Add note")
            }
        },
    ) { padding ->
        if (notes.isEmpty()) {
            EmptyNotes(modifier = Modifier.fillMaxSize().padding(padding))
        } else {
            LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Fixed(2),
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(12.dp),
                verticalItemSpacing = 12.dp,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                items(notes, key = { it.id }) { note ->
                    NoteGridCard(
                        note = note,
                        container = noteColor(note.colorIndex, dark),
                        onClick = { onOpenNote(note) },
                        onLongClick = { onTogglePin(note) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun NoteGridCard(
    note: Note,
    container: Color,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
) {
    Column(
        modifier = Modifier
            .clip(RoundedCornerShape(16.dp))
            .background(container)
            .combinedClickable(onClick = onClick, onLongClick = onLongClick)
            .padding(14.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        if (note.pinned) {
            Icon(
                Icons.Filled.Star,
                contentDescription = "Pinned",
                tint = MaterialTheme.colorScheme.secondary,
                modifier = Modifier.size(16.dp),
            )
        }
        if (note.title.isNotBlank()) {
            Text(
                note.title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 3,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (note.content.isNotBlank()) {
            Text(
                note.content,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 10,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun EmptyNotes(modifier: Modifier = Modifier) {
    Box(modifier = modifier, contentAlignment = Alignment.Center) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text("No notes yet", style = MaterialTheme.typography.titleLarge)
            Text(
                "Tap + to write your first note.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
