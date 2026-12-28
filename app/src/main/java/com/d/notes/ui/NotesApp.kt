package com.d.notes.ui

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import android.widget.Toast
import com.d.notes.AppContainer
import com.d.notes.BuildConfig
import com.d.notes.data.updater.UpdateInfo
import kotlinx.coroutines.launch
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.d.notes.data.local.SafFolderState
import com.d.notes.domain.model.Note
import com.d.notes.ui.screens.DashboardScreen
import com.d.notes.ui.screens.FolderSelectionScreen
import com.d.notes.ui.screens.GoogleAccountScreen
import com.d.notes.ui.screens.NoteEditorScreen
import com.d.notes.ui.screens.NotesHomeScreen
import com.d.notes.ui.screens.SettingsScreen
import com.d.notes.ui.screens.WelcomeScreen

@Composable
fun NotesApp(
    viewModel: AppStateViewModel = viewModel(),
    notesViewModel: NotesViewModel = viewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val consentRequest by viewModel.consentRequest.collectAsStateWithLifecycle()
    val notes by notesViewModel.notes.collectAsStateWithLifecycle()

    // Google's account chooser / consent screen for Drive and Sheets access.
    val consentLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartIntentSenderForResult(),
    ) { result ->
        viewModel.onConsentResult(result.resultCode == Activity.RESULT_OK, result.data)
    }
    // Call Log permission is asked with the system popup as soon as the app opens (no separate page).
    val context = LocalContext.current
    var openSettingsIfDenied by rememberSaveable { mutableStateOf(false) }
    val callLogLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        viewModel.refreshSystemState()
        // Android stops showing the popup after repeated denials; then the app settings page is the only way.
        if (!granted && openSettingsIfDenied) {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
            )
        }
        openSettingsIfDenied = false
    }
    val requestCallLog: () -> Unit = {
        openSettingsIfDenied = true
        callLogLauncher.launch(Manifest.permission.READ_CALL_LOG)
    }
    // After-call sync needs to hear that a call ended and to read the call log.
    var openSettingsIfAfterCallDenied by rememberSaveable { mutableStateOf(false) }
    val afterCallLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        viewModel.refreshSystemState()
        if (openSettingsIfAfterCallDenied && results.values.any { !it }) {
            context.startActivity(
                Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
            )
        }
        openSettingsIfAfterCallDenied = false
    }
    val requestAfterCallSync: (Boolean) -> Unit = { openSettingsIfDeniedAgain ->
        openSettingsIfAfterCallDenied = openSettingsIfDeniedAgain
        afterCallLauncher.launch(arrayOf(Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE))
    }
    // Location tracking: first foreground location, then "Allow all the time" (Android shows that
    // choice only on the app's settings page, which this second request opens).
    val backgroundLocationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { _ ->
        viewModel.refreshSystemState()
    }
    val locationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { results ->
        viewModel.refreshSystemState()
        val locationOk = results[Manifest.permission.ACCESS_FINE_LOCATION] == true ||
            results[Manifest.permission.ACCESS_COARSE_LOCATION] == true
        when {
            locationOk && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q ->
                backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
            !locationOk ->
                // Denied too often for the popup to show again: the settings page is the only way.
                context.startActivity(
                    Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                )
        }
    }
    val requestLocation: () -> Unit = {
        val status = uiState.permissionsState
        if (status.locationGranted && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            backgroundLocationLauncher.launch(Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else {
            locationLauncher.launch(
                arrayOf(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                ),
            )
        }
    }
    // Conversation recording: microphone, plus notification permission for the service notice.
    val micLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) {
        viewModel.refreshSystemState()
        // Once the mic is granted, actually start the recorder the toggle turned on.
        viewModel.startConversationServiceIfReady()
    }
    val requestMic: () -> Unit = {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms += Manifest.permission.POST_NOTIFICATIONS
        }
        micLauncher.launch(perms.toTypedArray())
    }
    var askedOnLaunch by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(uiState.isLoaded) {
        if (uiState.isLoaded && !askedOnLaunch && !uiState.permissionsState.callLogGranted) {
            askedOnLaunch = true
            callLogLauncher.launch(Manifest.permission.READ_CALL_LOG)
        }
    }

    LaunchedEffect(consentRequest) {
        val pendingIntent = consentRequest ?: return@LaunchedEffect
        viewModel.onConsentLaunched()
        consentLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
    }
    val lifecycleOwner = LocalLifecycleOwner.current

    // Re-check runtime permissions and SAF folder accessibility whenever the user returns to the app.
    // resumeTick also re-triggers the update check on each return, not just once per process.
    var resumeTick by remember { mutableIntStateOf(0) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                viewModel.refreshSystemState()
                resumeTick++
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    if (!uiState.isLoaded) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator()
        }
        return
    }

    // Self-update from GitHub Releases: re-checks whenever the app is opened/resumed (throttled),
    // so a freshly uploaded APK is offered even if the process was never killed. Prompts if newer.
    val updateScope = rememberCoroutineScope()
    var updateInfo by remember { mutableStateOf<UpdateInfo?>(null) }
    var updateDownloading by remember { mutableStateOf(false) }
    var lastUpdateCheckMs by remember { mutableStateOf(0L) }
    LaunchedEffect(resumeTick) {
        val now = System.currentTimeMillis()
        // Skip only if we checked very recently or a prompt/download is already in progress.
        if (updateDownloading || updateInfo != null) return@LaunchedEffect
        if (now - lastUpdateCheckMs < 60_000L) return@LaunchedEffect
        lastUpdateCheckMs = now
        updateInfo = AppContainer.get(context).appUpdater.checkForUpdate()
    }
    updateInfo?.let { info ->
        AlertDialog(
            onDismissRequest = { if (!updateDownloading) updateInfo = null },
            title = { Text("Update available") },
            text = { Text("Version ${info.versionName} is available. Update now?") },
            confirmButton = {
                TextButton(
                    enabled = !updateDownloading,
                    onClick = {
                        updateDownloading = true
                        updateScope.launch {
                            val updater = AppContainer.get(context).appUpdater
                            val file = updater.downloadApk(info)
                            updateDownloading = false
                            if (file != null) {
                                updater.installDownloadedApk(file)
                                updateInfo = null
                            }
                        }
                    },
                ) { Text(if (updateDownloading) "Downloading…" else "Update now") }
            },
            dismissButton = {
                TextButton(enabled = !updateDownloading, onClick = { updateInfo = null }) { Text("Later") }
            },
        )
    }

    val navController = rememberNavController()
    val startDestination = if (uiState.preferences.onboardingCompleted) {
        AppRoutes.NOTES
    } else {
        AppRoutes.WELCOME
    }

    NavHost(
        navController = navController,
        startDestination = startDestination,
    ) {
        composable(AppRoutes.NOTES) {
            NotesHomeScreen(
                notes = notes,
                onAddNote = { navController.navigate(AppRoutes.noteEditor(0L)) },
                onOpenNote = { note -> navController.navigate(AppRoutes.noteEditor(note.id)) },
                onTogglePin = notesViewModel::togglePin,
                onOpenBackup = { navController.navigate(AppRoutes.DASHBOARD) },
            )
        }

        composable(
            route = "${AppRoutes.NOTE_EDITOR}/{${AppRoutes.NOTE_ID_ARG}}",
            arguments = listOf(navArgument(AppRoutes.NOTE_ID_ARG) { type = NavType.LongType }),
        ) { backStackEntry ->
            val noteId = backStackEntry.arguments?.getLong(AppRoutes.NOTE_ID_ARG) ?: 0L
            // null = still loading an existing note; Note() = a brand-new note ready to edit.
            var editing by remember(noteId) {
                mutableStateOf(if (noteId == 0L) Note() else null)
            }
            LaunchedEffect(noteId) {
                if (noteId != 0L) notesViewModel.loadNote(noteId) { editing = it ?: Note() }
            }
            editing?.let { note ->
                NoteEditorScreen(
                    initial = note,
                    onDone = { saved ->
                        notesViewModel.saveNote(saved)
                        navController.popBackStack()
                    },
                    onDelete = { toDelete ->
                        notesViewModel.deleteNote(toDelete)
                        navController.popBackStack()
                    },
                )
            }
        }

        composable(AppRoutes.WELCOME) {
            WelcomeScreen(
                onContinue = { navController.navigate(AppRoutes.FOLDER) },
                onSkipToDashboard = {
                    viewModel.completeOnboarding()
                    navController.navigate(AppRoutes.NOTES) {
                        popUpTo(AppRoutes.WELCOME) { inclusive = true }
                    }
                },
            )
        }

        composable(AppRoutes.FOLDER) {
            FolderSelectionScreen(
                folderState = uiState.folderState,
                onFolderPicked = viewModel::onFolderPicked,
                onClearFolder = viewModel::clearSelectedFolder,
                onContinue = {
                    if (uiState.preferences.onboardingCompleted) {
                        navController.popBackStack()
                    } else {
                        navController.navigate(AppRoutes.ACCOUNT)
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }

        composable(AppRoutes.ACCOUNT) {
            GoogleAccountScreen(
                accountState = uiState.accountState,
                setupState = uiState.accountSetup,
                driveFolderReady = !uiState.preferences.driveFolderId.isNullOrBlank(),
                spreadsheetReady = !uiState.preferences.spreadsheetId.isNullOrBlank(),
                onSignIn = viewModel::connectGoogleAccount,
                onRetrySetup = viewModel::retryDestinationSetup,
                onDisconnectAccount = viewModel::disconnectGoogleAccount,
                onFinish = {
                    if (uiState.preferences.onboardingCompleted) {
                        navController.popBackStack()
                    } else {
                        viewModel.completeOnboarding()
                        navController.navigate(AppRoutes.NOTES) {
                            popUpTo(AppRoutes.WELCOME) { inclusive = true }
                        }
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }

        composable(AppRoutes.DASHBOARD) {
            DashboardScreen(
                uiState = uiState,
                onSyncNow = viewModel::triggerSyncNow,
                onSyncCallHistory = viewModel::triggerCallHistorySync,
                onSyncRecordings = viewModel::triggerRecordingSync,
                onRequestCallLog = requestCallLog,
                onOpenFolder = { navController.navigate(AppRoutes.FOLDER) },
                onOpenAccount = { navController.navigate(AppRoutes.ACCOUNT) },
                onOpenSettings = { navController.navigate(AppRoutes.SETTINGS) },
                onBack = { navController.popBackStack() },
            )
        }

        composable(AppRoutes.SETTINGS) {
            SettingsScreen(
                preferences = uiState.preferences,
                folderWritable = (uiState.folderState as? SafFolderState.Accessible)?.canWrite ?: true,
                onWifiOnlyChanged = viewModel::setWifiOnly,
                onRequireChargingChanged = viewModel::setRequireCharging,
                onRecordingFrequencyChanged = viewModel::setRecordingSyncFrequency,
                onCallLogFrequencyChanged = viewModel::setCallLogSyncFrequency,
                onSyncAfterEachCallChanged = { enabled ->
                    viewModel.setSyncAfterEachCall(enabled)
                    if (enabled && !uiState.permissionsState.afterCallSyncReady) requestAfterCallSync(false)
                },
                onRequestAfterCallSync = { requestAfterCallSync(true) },
                onDeleteLocalChanged = viewModel::setDeleteLocalAfterVerifiedUpload,
                callLogGranted = uiState.permissionsState.callLogGranted,
                onRequestCallLog = requestCallLog,
                permissions = uiState.permissionsState,
                onLocationTrackingChanged = { enabled ->
                    viewModel.setLocationTracking(enabled)
                    if (enabled && !uiState.permissionsState.locationReady) requestLocation()
                },
                onLocationFrequencyChanged = viewModel::setLocationSyncFrequency,
                onRequestLocation = requestLocation,
                onConversationRecordingChanged = { enabled ->
                    viewModel.setConversationRecording(enabled)
                    if (enabled && !uiState.permissionsState.microphoneGranted) requestMic()
                },
                onRequestMicPermission = requestMic,
                appVersionName = BuildConfig.VERSION_NAME,
                onCheckForUpdates = {
                    updateScope.launch {
                        val info = AppContainer.get(context).appUpdater.checkForUpdate()
                        if (info != null) {
                            updateInfo = info
                        } else {
                            Toast.makeText(context, "You're on the latest version", Toast.LENGTH_SHORT).show()
                        }
                    }
                },
                onOpenBatterySettings = {
                    val pm = context.getSystemService(PowerManager::class.java)
                    val appDetails = Intent(
                        Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                        Uri.fromParts("package", context.packageName, null),
                    )
                    // Pop the one-tap "allow unrestricted / ignore optimizations" dialog directly;
                    // if already allowed (or the OEM blocks the intent) fall back to the app's page.
                    if (pm?.isIgnoringBatteryOptimizations(context.packageName) == false) {
                        val request = Intent(
                            Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                            Uri.parse("package:${context.packageName}"),
                        )
                        runCatching { context.startActivity(request) }
                            .onFailure { context.startActivity(appDetails) }
                    } else {
                        context.startActivity(appDetails)
                    }
                },
                onOpenFolder = { navController.navigate(AppRoutes.FOLDER) },
                onOpenAccount = { navController.navigate(AppRoutes.ACCOUNT) },
                onClearLocalData = {
                    viewModel.clearAllLocalData()
                    navController.navigate(AppRoutes.WELCOME) {
                        popUpTo(0) { inclusive = true }
                    }
                },
                onBack = { navController.popBackStack() },
            )
        }
    }
}
