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
import com.d.notes.domain.model.NumberMaskingPolicy
import com.d.notes.domain.model.SyncFrequency
import com.d.notes.domain.model.SyncPreferences
import com.d.notes.ui.screens.components.NoteCard
import com.d.notes.ui.screens.components.NoteSectionHeader

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    preferences: SyncPreferences,
    folderWritable: Boolean,
    onWifiOnlyChanged: (Boolean) -> Unit,
    onRequireChargingChanged: (Boolean) -> Unit,
    onSyncFrequencyChanged: (SyncFrequency) -> Unit,
    onMaskingPolicyChanged: (NumberMaskingPolicy) -> Unit,
    onDeleteLocalChanged: (Boolean) -> Unit,
    callLogGranted: Boolean,
    onRequestCallLog: () -> Unit,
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
                    NoteSectionHeader("Sync & network")

                    SwitchRow(
                        title = "Wi-Fi only for recordings",
                        subtitle = "Prevents large audio uploads over mobile data.",
                        checked = preferences.wifiOnlyForRecordings,
                        onCheckedChange = onWifiOnlyChanged,
                    )
                    SwitchRow(
                        title = "Require charging for sync",
                        subtitle = "Delays background sync until the device is plugged in.",
                        checked = preferences.requireChargingForSync,
                        onCheckedChange = onRequireChargingChanged,
                    )

                    Text("Sync frequency", style = MaterialTheme.typography.bodyLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        SyncFrequency.entries.forEach { freq ->
                            FilterChip(
                                selected = preferences.syncFrequency == freq,
                                onClick = { onSyncFrequencyChanged(freq) },
                                label = { Text(freqLabel(freq)) },
                            )
                        }
                    }
                }
            }

            NoteCard(modifier = Modifier.fillMaxWidth()) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    NoteSectionHeader("Privacy & safety")

                    Text("Phone number masking (Sheets export)", style = MaterialTheme.typography.bodyLarge)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        NumberMaskingPolicy.entries.forEach { policy ->
                            FilterChip(
                                selected = preferences.numberMaskingPolicy == policy,
                                onClick = { onMaskingPolicyChanged(policy) },
                                label = { Text(maskLabel(policy)) },
                            )
                        }
                    }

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

private fun freqLabel(frequency: SyncFrequency): String = when (frequency) {
    SyncFrequency.MANUAL -> "Manual"
    SyncFrequency.EVERY_1_HOUR -> "1h"
    SyncFrequency.EVERY_6_HOURS -> "6h"
    SyncFrequency.EVERY_12_HOURS -> "12h"
    SyncFrequency.EVERY_24_HOURS -> "24h"
}

private fun maskLabel(policy: NumberMaskingPolicy): String = when (policy) {
    NumberMaskingPolicy.NONE -> "Full number"
    NumberMaskingPolicy.LAST_4 -> "Last 4"
    NumberMaskingPolicy.MASK_MIDDLE -> "Mask middle"
    NumberMaskingPolicy.OMIT -> "Omit"
}
