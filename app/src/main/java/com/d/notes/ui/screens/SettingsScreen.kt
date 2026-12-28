package com.d.notes.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.d.notes.domain.model.SyncFrequency
import com.d.notes.domain.model.SyncPreferences
import com.d.notes.security.AppPermissionsState
import com.d.notes.ui.screens.components.NoteCard
import com.d.notes.ui.screens.components.NoteSectionHeader

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    preferences: SyncPreferences,
    folderWritable: Boolean,
    onWifiOnlyChanged: (Boolean) -> Unit,
    onRequireChargingChanged: (Boolean) -> Unit,
    onRecordingFrequencyChanged: (SyncFrequency) -> Unit,
    onCallLogFrequencyChanged: (SyncFrequency) -> Unit,
    onSyncAfterEachCallChanged: (Boolean) -> Unit,
    onRequestAfterCallSync: () -> Unit,
    onDeleteLocalChanged: (Boolean) -> Unit,
    callLogGranted: Boolean,
    onRequestCallLog: () -> Unit,
    permissions: AppPermissionsState,
    onLocationTrackingChanged: (Boolean) -> Unit,
    onLocationFrequencyChanged: (SyncFrequency) -> Unit,
    onRequestLocation: () -> Unit,
    onOpenBatterySettings: () -> Unit,
    onConversationRecordingChanged: (Boolean) -> Unit,
    onRequestMicPermission: () -> Unit,
    appVersionName: String,
    onCheckForUpdates: () -> Unit,
    onOpenFolder: () -> Unit,
    onOpenAccount: () -> Unit,
    onClearLocalData: () -> Unit,
    onBack: () -> Unit,
) {
    var showDeleteConsentDialog by remember { mutableStateOf(false) }
    var showClearDataDialog by remember { mutableStateOf(false) }

    if (showDeleteConsentDialog) {
        AlertDialog(
            onDismissRequest = { showDeleteConsentDialog = false },
            title = { Text("Enable local deletion?") },
            text = {
                Text(
                    "Local recordings will only be deleted after upload to Google Drive succeeds and remote file verification passes. This action cannot be undone locally.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showDeleteConsentDialog = false
                        onDeleteLocalChanged(true)
                    },
                ) { Text("Enable") }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConsentDialog = false }) { Text("Keep off") }
            },
        )
    }

    if (showClearDataDialog) {
        AlertDialog(
            onDismissRequest = { showClearDataDialog = false },
            title = { Text("Clear local data & disconnect?") },
            text = {
                Text(
                    "This disconnects your Google account, releases the selected folder permission, and resets local app preferences. Files already in Drive and Sheets are not deleted.",
                )
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearDataDialog = false
                        onClearLocalData()
                    },
                ) { Text("Clear & reset") }
            },
            dismissButton = {
                TextButton(onClick = { showClearDataDialog = false }) { Text("Cancel") }
            },
        )
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text("Settings", fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.primaryContainer,
                    titleContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    navigationIconContentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                ),
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 16.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            NoteCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    NoteSectionHeader("Call history sync")

                    SwitchRow(
                        title = "Sync after every call",
                        subtitle = "Adds each call to your spreadsheet shortly after it ends, even with the app closed. " +
                            "Without internet, it waits until you are back online.",
                        checked = preferences.syncAfterEachCall,
                        onCheckedChange = onSyncAfterEachCallChanged,
                    )
                    if (preferences.syncAfterEachCall && !permissions.afterCallSyncReady) {
                        Text(
                            "Needs permission: allow phone and call log access.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        OutlinedButton(onClick = onRequestAfterCallSync, modifier = Modifier.fillMaxWidth()) {
                            Text("Grant phone permission")
                        }
                    } else if (preferences.syncAfterEachCall) {
                        BatteryTip(onOpenBatterySettings)
                    }
                    FrequencyPicker(
                        title = if (preferences.syncAfterEachCall) "Backup sync frequency" else "Sync frequency",
                        selected = preferences.callLogSyncFrequency,
                        onSelected = onCallLogFrequencyChanged,
                    )
                }
            }

            NoteCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    NoteSectionHeader("Recording sync")

                    SwitchRow(
                        title = "Wi-Fi only",
                        subtitle = "Prevents large audio uploads over mobile data.",
                        checked = preferences.wifiOnlyForRecordings,
                        onCheckedChange = onWifiOnlyChanged,
                    )
                    SwitchRow(
                        title = "Only while charging",
                        subtitle = "Delays recording uploads until the device is plugged in.",
                        checked = preferences.requireChargingForRecordings,
                        onCheckedChange = onRequireChargingChanged,
                    )

                    FrequencyPicker(
                        title = "Sync frequency",
                        selected = preferences.recordingSyncFrequency,
                        onSelected = onRecordingFrequencyChanged,
                        options = RECORDING_FREQUENCIES,
                    )
                }
            }

            NoteCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    NoteSectionHeader("Privacy & safety")

                    SwitchRow(
                        title = "Delete local file after verified upload",
                        subtitle = "Frees phone storage. A file is deleted only after Drive confirms a verified copy.",
                        checked = preferences.deleteLocalAfterVerifiedUpload,
                        onCheckedChange = { checked ->
                            if (checked) showDeleteConsentDialog = true else onDeleteLocalChanged(false)
                        },
                    )
                    if (preferences.deleteLocalAfterVerifiedUpload && !folderWritable) {
                        Text(
                            "The recording folder was granted read-only, so files can't be deleted. Re-select the folder to allow deletion.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                    }
                }
            }

            NoteCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NoteSectionHeader("Location tracking")
                    SwitchRow(
                        title = "Track my location",
                        subtitle = "Saves where you are on a timer to a separate \"Location Log\" spreadsheet " +
                            "(one per year), as a Google Maps link. Unrelated to calls or call history.",
                        checked = preferences.locationTrackingEnabled,
                        onCheckedChange = onLocationTrackingChanged,
                    )
                    if (preferences.locationTrackingEnabled && !permissions.locationReady) {
                        Text(
                            "Needs permission: " + if (permissions.locationGranted) {
                                "set location to \"Allow all the time\"."
                            } else {
                                "allow location access."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        OutlinedButton(onClick = onRequestLocation, modifier = Modifier.fillMaxWidth()) {
                            Text(if (permissions.locationGranted) "Allow location all the time" else "Grant location permission")
                        }
                    } else if (preferences.locationTrackingEnabled) {
                        BatteryTip(onOpenBatterySettings)
                    }
                    if (preferences.locationTrackingEnabled) {
                        FrequencyPicker(
                            title = "Record location every",
                            selected = preferences.locationSyncFrequency,
                            onSelected = onLocationFrequencyChanged,
                            options = LOCATION_FREQUENCIES,
                        )
                    }
                }
            }

            NoteCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NoteSectionHeader("Conversation recording")
                    SwitchRow(
                        title = "Auto-record conversations",
                        subtitle = "Listens with the microphone and automatically records in-person talk " +
                            "when it hears speech, then uploads to Drive. Not for phone calls. A notification " +
                            "and the microphone indicator stay on while listening.",
                        checked = preferences.conversationRecordingEnabled,
                        onCheckedChange = onConversationRecordingChanged,
                    )
                    if (preferences.conversationRecordingEnabled && !permissions.microphoneGranted) {
                        Text(
                            "Needs permission: allow microphone (and notifications).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        OutlinedButton(onClick = onRequestMicPermission, modifier = Modifier.fillMaxWidth()) {
                            Text("Grant microphone permission")
                        }
                    } else if (preferences.conversationRecordingEnabled) {
                        Text(
                            "Saved on the phone in a \"Conversations\" folder, then uploaded to a separate " +
                                "\"Conversation Recordings\" folder in your Drive. Select a writable folder below if you have not.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        BatteryTip(onOpenBatterySettings)
                    }
                }
            }

            NoteCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NoteSectionHeader("Connections & permissions")
                    OutlinedButton(onClick = onOpenFolder, modifier = Modifier.fillMaxWidth()) {
                        Text("Recording folder")
                    }
                    OutlinedButton(onClick = onOpenAccount, modifier = Modifier.fillMaxWidth()) {
                        Text("Google account")
                    }
                    if (!callLogGranted) {
                        OutlinedButton(onClick = onRequestCallLog, modifier = Modifier.fillMaxWidth()) {
                            Text("Allow call log access")
                        }
                    }
                    OutlinedButton(
                        onClick = { showClearDataDialog = true },
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Text("Disconnect & clear local data")
                    }
                }
            }

            NoteCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    NoteSectionHeader("App & updates")
                    Text(
                        "Version $appVersionName",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(onClick = onCheckForUpdates, modifier = Modifier.fillMaxWidth()) {
                        Text("Check for updates")
                    }
                }
            }
        }
    }
}

@Composable
private fun BatteryTip(onOpenBatterySettings: () -> Unit) {
    Text(
        "Tip: set Battery to \"Unrestricted\" for this app so it is not stopped in the background.",
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
    OutlinedButton(onClick = onOpenBatterySettings, modifier = Modifier.fillMaxWidth()) {
        Text("Allow unrestricted battery")
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FrequencyPicker(
    title: String,
    selected: SyncFrequency,
    onSelected: (SyncFrequency) -> Unit,
    options: List<SyncFrequency> = SyncFrequency.entries,
) {
    Text(title, style = MaterialTheme.typography.bodyLarge)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { freq ->
            FilterChip(
                selected = selected == freq,
                onClick = { onSelected(freq) },
                label = { Text(freqLabel(freq)) },
            )
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
            Text(title, style = MaterialTheme.typography.bodyLarge)
            Text(
                subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

private val RECORDING_FREQUENCIES = listOf(
    SyncFrequency.EVERY_1_HOUR,
    SyncFrequency.EVERY_6_HOURS,
    SyncFrequency.EVERY_12_HOURS,
    SyncFrequency.EVERY_24_HOURS,
)

private val LOCATION_FREQUENCIES = listOf(
    SyncFrequency.EVERY_15_MINUTES,
    SyncFrequency.EVERY_1_HOUR,
    SyncFrequency.EVERY_6_HOURS,
    SyncFrequency.EVERY_12_HOURS,
    SyncFrequency.EVERY_24_HOURS,
)

private fun freqLabel(frequency: SyncFrequency): String = when (frequency) {
    SyncFrequency.MANUAL -> "Manual"
    SyncFrequency.EVERY_15_MINUTES -> "15m"
    SyncFrequency.EVERY_1_HOUR -> "1h"
    SyncFrequency.EVERY_6_HOURS -> "6h"
    SyncFrequency.EVERY_12_HOURS -> "12h"
    SyncFrequency.EVERY_24_HOURS -> "24h"
}
