package com.d.notes.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.d.notes.data.local.ConversationRecordingStatus
import com.d.notes.data.local.SafFolderState
import com.d.notes.ui.AppUiState
import com.d.notes.ui.GoogleAccountState
import com.d.notes.ui.screens.components.NoteCard
import com.d.notes.ui.screens.components.NoteSectionHeader
import com.d.notes.ui.screens.components.StatTile
import com.d.notes.ui.screens.components.StatusLine
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DashboardScreen(
    uiState: AppUiState,
    onSyncNow: () -> Unit,
    onSyncCallHistory: () -> Unit,
    onSyncRecordings: () -> Unit,
    onRequestCallLog: () -> Unit,
    onOpenFolder: () -> Unit,
    onOpenAccount: () -> Unit,
    onOpenSettings: () -> Unit,
    onBack: () -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Call Backup", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back to notes")
                    }
                },
                actions = {
                    IconButton(onClick = onOpenSettings) {
                        Icon(Icons.Filled.Settings, contentDescription = "Settings")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    actionIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Column(modifier = Modifier.padding(top = 16.dp, bottom = 2.dp)) {
                Text(
                    "Your backups at a glance",
                    style = MaterialTheme.typography.headlineSmall,
                )
                Text(
                    "Recordings go to Drive, call logs go to Sheets.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Stat tiles
            val counts = uiState.queueCounts
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                StatTile(
                    value = counts.recordingsBackedUp.toString(),
                    caption = "Backed up",
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    value = counts.recordingsPending.toString(),
                    caption = "To upload",
                    modifier = Modifier.weight(1f),
                )
                StatTile(
                    value = counts.callsPending.toString(),
                    caption = "Calls queued",
                    modifier = Modifier.weight(1f),
                )
            }
            if (counts.recordingsFailed > 0) {
                Text(
                    "${counts.recordingsFailed} recording(s) failed — they'll retry automatically.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }

            // Live conversation-recording status
            if (uiState.preferences.conversationRecordingEnabled) {
                val status = uiState.conversationStatus
                val recording = status.phase == ConversationRecordingStatus.Phase.RECORDING
                NoteCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = if (recording) {
                        MaterialTheme.colorScheme.errorContainer
                    } else {
                        MaterialTheme.colorScheme.secondaryContainer
                    },
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        NoteSectionHeader("Conversation recording")
                        Text(
                            when {
                                !uiState.permissionsState.microphoneGranted -> "Microphone permission needed."
                                recording -> "● Recording now…"
                                status.phase == ConversationRecordingStatus.Phase.LISTENING ->
                                    "Listening — records automatically when it hears speech."
                                else -> "Starting…"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = if (recording) FontWeight.Bold else FontWeight.Normal,
                        )
                        Text(
                            "Captured this session: ${status.recordedThisSession}" +
                                if (counts.recordingsPending > 0) " · ${counts.recordingsPending} uploading" else "",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            // Recording folder
            NoteCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = when (uiState.folderState) {
                    is SafFolderState.RevokedOrMissing -> MaterialTheme.colorScheme.errorContainer
                    else -> MaterialTheme.colorScheme.surface
                },
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NoteSectionHeader("Recording folder")
                    Text(
                        when (val folder = uiState.folderState) {
                            SafFolderState.NotSelected -> "Not selected yet."
                            is SafFolderState.Accessible -> "Connected: ${folder.displayName}"
                            is SafFolderState.RevokedOrMissing ->
                                "Access lost or folder moved. Re-select it to resume scanning."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(onClick = onOpenFolder) {
                        Text(
                            when (uiState.folderState) {
                                is SafFolderState.Accessible -> "Change folder"
                                is SafFolderState.RevokedOrMissing -> "Re-select folder"
                                SafFolderState.NotSelected -> "Select folder"
                            },
                        )
                    }
                }
            }

            // Google account
            NoteCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NoteSectionHeader("Google account")
                    Text(
                        when (val account = uiState.accountState) {
                            GoogleAccountState.NotConnected -> "No account connected."
                            is GoogleAccountState.Connected -> "Signed in: ${account.email}"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                    )
                    OutlinedButton(onClick = onOpenAccount) {
                        Text(
                            if (uiState.accountState is GoogleAccountState.Connected) "Change account"
                            else "Select account",
                        )
                    }
                }
            }

            // Call log permission (only when missing)
            if (!uiState.permissionsState.callLogGranted) {
                NoteCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = MaterialTheme.colorScheme.errorContainer,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        NoteSectionHeader("Call log access")
                        Text(
                            "Needed to export your call history to Sheets.",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        OutlinedButton(onClick = onRequestCallLog) {
                            Text("Allow call log access")
                        }
                    }
                }
            }

            // Sync status
            NoteCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    NoteSectionHeader("Sync status")
                    val lastSyncLabel = uiState.preferences.lastSuccessfulSyncEpochMs?.let { ts ->
                        DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")
                            .format(Instant.ofEpochMilli(ts).atZone(ZoneId.systemDefault()))
                    } ?: "Never"
                    StatusLine("Last successful sync", lastSyncLabel)
                    uiState.preferences.lastSyncError?.let { err ->
                        StatusLine("Last error", err, valueColor = MaterialTheme.colorScheme.error)
                    }
                    StatusLine(
                        "Drive folder",
                        if (uiState.preferences.driveFolderId.isNullOrBlank()) "Not set up" else "Call Recordings Backup",
                    )
                    StatusLine(
                        "Spreadsheet",
                        if (uiState.preferences.spreadsheetId.isNullOrBlank()) "Not set up" else "Call Journal ${java.time.LocalDate.now().year}",
                    )
                    StatusLine(
                        "Sync after every call",
                        when {
                            !uiState.preferences.syncAfterEachCall -> "Off"
                            uiState.permissionsState.afterCallSyncReady -> "On"
                            else -> "Needs permission"
                        },
                    )
                    StatusLine("Call history frequency", cadenceLabel(uiState.preferences.callLogSyncFrequency.name))
                    StatusLine("Recording frequency", cadenceLabel(uiState.preferences.recordingSyncFrequency.name))
                    StatusLine(
                        "Location tracking",
                        when {
                            !uiState.preferences.locationTrackingEnabled -> "Off"
                            uiState.permissionsState.locationReady ->
                                cadenceLabel(uiState.preferences.locationSyncFrequency.name)
                            else -> "Needs permission"
                        },
                    )
                    StatusLine("Wi-Fi only (recordings)", if (uiState.preferences.wifiOnlyForRecordings) "On" else "Off")
                }
            }

            // Battery tip
            NoteCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = MaterialTheme.colorScheme.secondaryContainer,
            ) {
                Text(
                    "Tip: On Samsung, Xiaomi, Vivo, OPPO and similar phones, set this app's battery usage to \"Unrestricted\" so scheduled backups aren't delayed.",
                    modifier = Modifier.padding(16.dp),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            // Granular sync buttons
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(onClick = onSyncCallHistory, modifier = Modifier.weight(1f)) {
                    Text("Sync call history")
                }
                OutlinedButton(onClick = onSyncRecordings, modifier = Modifier.weight(1f)) {
                    Text("Sync recordings")
                }
            }

            // Sync everything now
            Button(
                onClick = onSyncNow,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 20.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                ),
            ) {
                Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(20.dp))
                Text("  Sync everything", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

private fun cadenceLabel(name: String): String = when (name) {
    "MANUAL" -> "Manual"
    "EVERY_15_MINUTES" -> "Every 15 min"
    "EVERY_1_HOUR" -> "Every hour"
    "EVERY_6_HOURS" -> "Every 6 hours"
    "EVERY_12_HOURS" -> "Every 12 hours"
    "EVERY_24_HOURS" -> "Once a day"
    else -> name
}
