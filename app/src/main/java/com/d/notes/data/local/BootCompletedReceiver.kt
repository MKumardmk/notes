package com.d.notes.data.local

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.d.notes.AppContainer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch

/** Restarts conversation recording after a reboot when the user had it switched on. */
class BootCompletedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED) return
        val appContext = context.applicationContext
        val pending = goAsync()
        scope.launch {
            try {
                val prefs = AppContainer.get(appContext).preferencesRepository.preferences.first()
                if (prefs.conversationRecordingEnabled) {
                    runCatching { ConversationRecordingService.start(appContext) }
                }
            } finally {
                pending.finish()
            }
        }
    }

    private companion object {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }
}
