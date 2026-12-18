package com.d.notes.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.d.notes.data.local.SafFolderState
import com.d.notes.ui.AccountSetupState
import com.d.notes.ui.GoogleAccountState
import com.d.notes.ui.screens.components.NoteCard
import com.d.notes.ui.screens.components.NoteSectionHeader

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun OnboardingScaffold(
    title: String,
    onBack: (() -> Unit)? = null,
    content: @Composable (Modifier) -> Unit,
) {
    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            TopAppBar(
                title = { Text(title, fontWeight = FontWeight.Bold) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(Icons.Filled.ArrowBack, contentDescription = "Back")
                        }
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
        content(
            Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp, vertical = 16.dp)
                .verticalScroll(rememberScrollState()),
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WelcomeScreen(
    onContinue: () -> Unit,
    onSkipToDashboard: () -> Unit,
) {
    OnboardingScaffold(title = "Call Backup") { modifier ->
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Back up your call recordings & logs",
                style = MaterialTheme.typography.headlineSmall,
            )
            Text(
                text = "Save existing audio recordings from a folder you choose to Google Drive, and export call-log details to your Google Sheets.",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            InfoCard(
                title = "Private by design",
                bullets = listOf(
                    "Does not record calls itself — only backs up audio files your phone already created.",
                    "You pick the exact folder; no broad storage access.",
                    "Local files are kept unless you turn on deletion, and only after Drive verifies the upload.",
                    "Data goes only to the Google account you choose.",
                ),
            )

            Spacer(modifier = Modifier.height(8.dp))

            Button(onClick = onContinue, modifier = Modifier.fillMaxWidth()) {
                Text("Get started", fontWeight = FontWeight.SemiBold)
            }
            TextButton(onClick = onSkipToDashboard, modifier = Modifier.fillMaxWidth()) {
                Text("Skip setup for now")
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderSelectionScreen(
    folderState: SafFolderState,
    onFolderPicked: (Uri) -> Unit,
    onClearFolder: () -> Unit,
    onContinue: () -> Unit,
    onBack: () -> Unit,
) {
    val treeLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree(),
    ) { uri -> if (uri != null) onFolderPicked(uri) }

    OnboardingScaffold(title = "Recording folder", onBack = onBack) { modifier ->
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Select the folder where your phone stores call or voice recordings.",
                style = MaterialTheme.typography.bodyMedium,
            )
            Text(
                text = "Recording locations differ by phone brand. Protected system folders may not be selectable through Android's folder picker.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            NoteCard(
                modifier = Modifier.fillMaxWidth(),
                containerColor = when (folderState) {
                    is SafFolderState.RevokedOrMissing -> MaterialTheme.colorScheme.errorContainer
                    else -> MaterialTheme.colorScheme.secondaryContainer
                },
            ) {
                Column(
                    modifier = Modifier.padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    when (folderState) {
                        SafFolderState.NotSelected -> {
                            NoteSectionHeader("No folder selected")
                            Text("Tap \"Choose folder\" below to pick a directory.")
                        }
                        is SafFolderState.Accessible -> {
                            NoteSectionHeader("Folder ready")
                            Text(folderState.displayName, style = MaterialTheme.typography.bodyLarge)
                            Text(
                                "Write access: ${if (folderState.canWrite) "Granted" else "Read-only"}",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                        is SafFolderState.RevokedOrMissing -> {
                            NoteSectionHeader("Folder access lost")
                            Text(
                                "The previously selected folder is no longer accessible. Please re-select it.",
                                style = MaterialTheme.typography.bodySmall,
                            )
                        }
                    }
                }
            }

            Button(onClick = { treeLauncher.launch(null) }, modifier = Modifier.fillMaxWidth()) {
                Text(if (folderState is SafFolderState.Accessible) "Change folder" else "Choose folder")
            }
            if (folderState !is SafFolderState.NotSelected) {
                OutlinedButton(onClick = onClearFolder, modifier = Modifier.fillMaxWidth()) {
                    Text("Clear selected folder")
                }
            }

            Spacer(modifier = Modifier.height(8.dp))

            Button(onClick = onContinue, modifier = Modifier.fillMaxWidth()) {
                Text("Continue", fontWeight = FontWeight.SemiBold)
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GoogleAccountScreen(
    accountState: GoogleAccountState,
    setupState: AccountSetupState,
    driveFolderReady: Boolean,
    spreadsheetReady: Boolean,
    onSignIn: () -> Unit,
    onRetrySetup: () -> Unit,
    onDisconnectAccount: () -> Unit,
    onFinish: () -> Unit,
    onBack: () -> Unit,
) {
    OnboardingScaffold(title = "Google account", onBack = onBack) { modifier ->
        Column(
            modifier = modifier,
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Text(
                text = "Sign in with the Google account where recordings (Drive) and call logs (Sheets) should be backed up.",
                style = MaterialTheme.typography.bodyMedium,
            )
            InfoCard(
                title = "What the app can access",
                bullets = listOf(
                    "Google Drive: only the files and folder this app creates (\"Call Recordings Backup\").",
                    "Google Sheets: one \"Call Journal YYYY\" spreadsheet per year that it creates for your call log.",
                    "You can disconnect any time; files already in Drive and Sheets stay there.",
                ),
            )

            when (accountState) {
                GoogleAccountState.NotConnected -> Button(
                    onClick = onSignIn,
                    enabled = !setupState.inProgress,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text("Sign in with Google", fontWeight = FontWeight.SemiBold)
                }
                is GoogleAccountState.Connected -> NoteCard(
                    modifier = Modifier.fillMaxWidth(),
                    containerColor = MaterialTheme.colorScheme.secondaryContainer,
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        NoteSectionHeader("Connected account")
                        Text(accountState.email, style = MaterialTheme.typography.bodyLarge)
                        Text("Drive folder: ${if (driveFolderReady) "Ready" else "Not set up"}")
                        Text("Spreadsheet: ${if (spreadsheetReady) "Ready" else "Not set up"}")
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (!driveFolderReady || !spreadsheetReady) {
                                Button(onClick = onRetrySetup, enabled = !setupState.inProgress) {
                                    Text("Set up again")
                                }
                            }
                            OutlinedButton(onClick = onSignIn, enabled = !setupState.inProgress) {
                                Text("Switch account")
                            }
                            TextButton(onClick = onDisconnectAccount, enabled = !setupState.inProgress) {
                                Text("Disconnect")
                            }
                        }
                    }
                }
            }

            if (setupState.inProgress) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                ) {
                    CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                    Text("Preparing your Drive folder and spreadsheet…")
                }
            }
            setupState.error?.let { message ->
                Text(message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
            }

            Spacer(modifier = Modifier.height(8.dp))

            Button(
                onClick = onFinish,
                enabled = !setupState.inProgress,
                modifier = Modifier.fillMaxWidth(),
            ) {
                Text(
                    if (accountState is GoogleAccountState.Connected) "Finish setup" else "Skip for now",
                    fontWeight = FontWeight.SemiBold,
                )
            }
        }
    }
}

@Composable
private fun InfoCard(
    title: String,
    bullets: List<String>,
) {
    NoteCard(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            NoteSectionHeader(title)
            bullets.forEach { bullet ->
                Text("•  $bullet", style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
