package com.smartremind.ui

import android.app.AlarmManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.appcompat.app.AppCompatActivity
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.smartremind.SmartRemindApplication
import com.smartremind.R
import com.smartremind.system.NotificationActionReceiver
import com.smartremind.system.alarmSilencePendingIntent
import com.smartremind.ui.theme.SmartRemindTheme

/**
 * D-42: minimal full-screen ring UI for an alarm-mode fire, launched via the alarm notification's
 * full-screen intent (shows over the lock screen, turns the screen on). Purely a UI shell — the
 * ringtone/vibration is the posted notification's own insistent alarm-channel sound (STEP 6/D-42 in
 * NotificationCenter), not managed here. Every button routes through the same
 * [NotificationActionReceiver] broadcast the shade notification's own actions would send, so
 * watermark/completion logic has exactly one code path regardless of how the user responded.
 */
class AlarmRingActivity : AppCompatActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        showOverLockScreen()

        val taskId = intent.getStringExtra(EXTRA_TASK_ID)
        val occurrenceLocal = intent.getStringExtra(EXTRA_OCCURRENCE_LOCAL)
        val title = intent.getStringExtra(EXTRA_TITLE).orEmpty()
        val contentText = intent.getStringExtra(EXTRA_CONTENT_TEXT).orEmpty()
        val notificationId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, -1)
        val listId = intent.getStringExtra(EXTRA_LIST_ID)
        val listText = intent.getStringExtra(EXTRA_LIST_TEXT)

        setContent {
            SmartRemindTheme {
                AlarmRingScreen(
                    title = title,
                    contentText = contentText,
                    listText = listText,
                    onOpenList = listId?.let { id -> { openList(id, notificationId, title, contentText) } },
                    onDone = { respond(taskId, occurrenceLocal, NotificationActionReceiver.ACTION_DONE) },
                    onSnooze = { respond(taskId, occurrenceLocal, NotificationActionReceiver.ACTION_SNOOZE) },
                    onDismiss = { respond(taskId, occurrenceLocal, NotificationActionReceiver.ACTION_DISMISS) }
                )
            }
        }
    }

    private fun showOverLockScreen() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                    WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                    WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }

    /** Sends the exact broadcast a notification action button would send, then finishes — no direct repository/completion calls here (kdoc above). */
    private fun respond(taskId: String?, occurrenceLocal: String?, action: String) {
        if (taskId != null && occurrenceLocal != null) {
            val intent = Intent(this, NotificationActionReceiver::class.java)
                .setAction(action)
                .putExtra(NotificationActionReceiver.EXTRA_TASK_ID, taskId)
                .putExtra(NotificationActionReceiver.EXTRA_OCCURRENCE_LOCAL, occurrenceLocal)
            sendBroadcast(intent)
        }
        finish()
    }

    /**
     * Lists feature: "Open list" silences the ring (the notification stays, quiet, so Done is still one
     * tap away), cancels the pending auto-silence timer, and opens the task's list in the app.
     */
    private fun openList(listId: String, notificationId: Int, title: String, contentText: String) {
        if (notificationId != -1) {
            val container = (application as SmartRemindApplication).container
            container.notificationCenter.silenceAlarmNotification(notificationId, title, contentText)
            ContextCompat.getSystemService(this, AlarmManager::class.java)
                ?.cancel(alarmSilencePendingIntent(this, notificationId))
        }
        startActivity(
            Intent(this, MainActivity::class.java)
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
                .putExtra(MainActivity.EXTRA_OPEN_LIST_ID, listId)
        )
        finish()
    }

    companion object {
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_OCCURRENCE_LOCAL = "occurrence_local"
        const val EXTRA_NOTIFICATION_ID = "notification_id"
        const val EXTRA_TITLE = "title"
        const val EXTRA_CONTENT_TEXT = "content_text"
        const val EXTRA_LIST_ID = "list_id"
        const val EXTRA_LIST_TEXT = "list_text"
    }
}

@Composable
private fun AlarmRingScreen(
    title: String,
    contentText: String,
    listText: String?,
    onOpenList: (() -> Unit)?,
    onDone: () -> Unit,
    onSnooze: () -> Unit,
    onDismiss: () -> Unit
) {
    Scaffold { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(24.dp),
            verticalArrangement = Arrangement.Center,
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(text = title, style = MaterialTheme.typography.headlineMedium, textAlign = TextAlign.Center)
            Text(
                text = contentText,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.padding(top = 8.dp)
            )
            // Lists feature: the task's open items right on the ring screen.
            if (!listText.isNullOrBlank()) {
                Text(
                    text = listText,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.fillMaxWidth().padding(top = 16.dp)
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 48.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Button(onClick = onDone, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.action_done))
                }
                if (onOpenList != null) {
                    OutlinedButton(onClick = onOpenList, modifier = Modifier.fillMaxWidth()) {
                        Text(stringResource(R.string.lists_open))
                    }
                }
                OutlinedButton(onClick = onSnooze, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.action_snooze))
                }
                OutlinedButton(onClick = onDismiss, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.action_dismiss))
                }
            }
        }
    }
}
