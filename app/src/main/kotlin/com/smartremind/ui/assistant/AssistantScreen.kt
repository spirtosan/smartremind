package com.smartremind.ui.assistant

import android.app.Activity
import android.content.Intent
import android.os.Build
import android.provider.Settings
import android.speech.RecognizerIntent
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import com.smartremind.R
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AssistantScreen(
    viewModel: AssistantViewModel,
    onBack: () -> Unit,
    onOpenList: (String) -> Unit = {},
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    var input by remember { mutableStateOf("") }
    val listState = rememberLazyListState()

    // System speech recogniser: fills the box with the transcript (voice is just another way to
    // type). Uses the phone's speech service — no RECORD_AUDIO permission and no extra library; a
    // safe no-op if the device has no speech service.
    val speechLauncher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data
                ?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)
                ?.firstOrNull()
            if (!spoken.isNullOrBlank()) {
                input = if (input.isBlank()) spoken else "$input $spoken"
            }
        }
    }
    fun startVoice() {
        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
            putExtra(RecognizerIntent.EXTRA_PROMPT, context.getString(R.string.voice_prompt))
        }
        runCatching { speechLauncher.launch(intent) }
    }

    // Back from the system "Alarms & reminders" screen (or anywhere) → re-read alarm state/permission.
    DisposableEffect(context) {
        val activity = context as? ComponentActivity
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) viewModel.refreshCards()
        }
        activity?.lifecycle?.addObserver(observer)
        onDispose { activity?.lifecycle?.removeObserver(observer) }
    }

    LaunchedEffect(uiState.messages.size) {
        if (uiState.messages.isNotEmpty()) listState.animateScrollToItem(uiState.messages.size - 1)
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.assistant_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.nav_back))
                    }
                },
                actions = {
                    if (uiState.messages.isNotEmpty()) {
                        TextButton(onClick = { viewModel.newChat() }) {
                            Text(stringResource(R.string.assistant_new_chat))
                        }
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding).imePadding()) {
            if (uiState.messages.isEmpty()) {
                Box(modifier = Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.assistant_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.padding(32.dp),
                    )
                }
            } else {
                LazyColumn(
                    state = listState,
                    modifier = Modifier.fillMaxWidth().weight(1f),
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(uiState.messages) { _, msg ->
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            MessageBubble(msg)
                            msg.cards.forEach { card ->
                                ConfirmCard(
                                    card,
                                    onUndo = { viewModel.undo(card) },
                                    onAlarmChange = { on -> viewModel.setAlarm(card, on) },
                                    onOpenList = onOpenList,
                                )
                            }
                        }
                    }
                }
            }

            uiState.error?.let { err ->
                Text(
                    text = err,
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                IconButton(onClick = { startVoice() }, enabled = !uiState.isSending) {
                    Icon(
                        painter = painterResource(R.drawable.ic_mic),
                        contentDescription = stringResource(R.string.assistant_voice),
                        tint = MaterialTheme.colorScheme.primary,
                    )
                }
                OutlinedTextField(
                    value = input,
                    onValueChange = { input = it },
                    modifier = Modifier.weight(1f),
                    placeholder = { Text(stringResource(R.string.assistant_input_hint)) },
                )
                if (uiState.isSending) {
                    CircularProgressIndicator(modifier = Modifier.padding(8.dp))
                } else {
                    TextButton(
                        enabled = input.isNotBlank(),
                        onClick = {
                            viewModel.send(input)
                            input = ""
                        },
                    ) { Text(stringResource(R.string.assistant_send)) }
                }
            }
        }
    }
}

@Composable
private fun MessageBubble(msg: ChatMessage) {
    val fromUser = msg.role == ChatMessage.Role.USER
    val bubbleColor = if (fromUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant
    val textColor = if (fromUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (fromUser) Arrangement.End else Arrangement.Start,
    ) {
        Surface(
            color = bubbleColor,
            shape = RoundedCornerShape(16.dp),
            modifier = Modifier.widthIn(max = 320.dp),
        ) {
            Text(
                // The chat shows plain text; strip stray markdown emphasis the model may still emit.
                text = if (fromUser) msg.text else msg.text.replace("**", "").replace("__", ""),
                color = textColor,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }
    }
}

/** Fixed, high-contrast badge colors (same in light and dark): green = alarm set, red = no alarm. */
private val AlarmOnColor = Color(0xFF2E7D32)
private val AlarmOffColor = Color(0xFFC62828)

/**
 * Smart-confirm card (doc 02 §3): the structured interpretation of a change the assistant just made,
 * with a one-tap Undo. Every live reminder also gets a green "Alarm set" / red "Without alarm" badge
 * and an ON/OFF switch — the state is read back from the database, never taken from the model's
 * words, so the badge can't lie. Warnings: a timed reminder with no fire time ("won't ring") and an
 * alarm the phone currently blocks (Android 12+ "Alarms & reminders" access).
 */
@Composable
private fun ConfirmCard(
    card: ActionCard,
    onUndo: () -> Unit,
    onAlarmChange: (Boolean) -> Unit,
    onOpenList: (String) -> Unit,
) {
    val context = LocalContext.current
    val container =
        if (card.high) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant
    val onContainer =
        if (card.high) MaterialTheme.colorScheme.onSecondaryContainer else MaterialTheme.colorScheme.onSurfaceVariant
    Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Start) {
        Surface(
            color = container,
            shape = RoundedCornerShape(12.dp),
            modifier = Modifier.widthIn(max = 340.dp),
        ) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
                if (card.high) {
                    Text(
                        text = stringResource(R.string.assistant_confirm_label),
                        style = MaterialTheme.typography.labelSmall,
                        color = onContainer,
                    )
                }
                Text(
                    text = card.title,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    color = onContainer,
                )
                Text(
                    text = card.summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = onContainer,
                )
                card.firesAt?.let { at ->
                    Text(
                        text = stringResource(R.string.assistant_fires_at, at),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = onContainer,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (card.wontRing) {
                    Text(
                        text = stringResource(R.string.assistant_wont_ring),
                        style = MaterialTheme.typography.bodySmall,
                        fontWeight = FontWeight.SemiBold,
                        color = AlarmOffColor,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }
                if (card.alarmSwitchable) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        Surface(
                            color = if (card.alarmOn) AlarmOnColor else AlarmOffColor,
                            shape = RoundedCornerShape(50),
                        ) {
                            Text(
                                text = stringResource(if (card.alarmOn) R.string.assistant_alarm_on else R.string.assistant_alarm_off),
                                color = Color.White,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                            )
                        }
                        Switch(checked = card.alarmOn, onCheckedChange = onAlarmChange)
                    }
                }
                if (card.alarmSwitchable && card.alarmBlocked) {
                    Text(
                        text = stringResource(R.string.assistant_alarm_blocked),
                        style = MaterialTheme.typography.bodySmall,
                        color = AlarmOffColor,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                    TextButton(onClick = {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                            runCatching {
                                context.startActivity(
                                    Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM, "package:${context.packageName}".toUri()),
                                )
                            }
                        }
                    }) { Text(stringResource(R.string.assistant_alarm_allow)) }
                }
                Row(
                    modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // Lists feature: jump straight to the list the assistant just made or changed.
                    val listId = card.listId
                    if (listId != null && !card.undone && card.kind != "LIST_DELETE") {
                        TextButton(onClick = { onOpenList(listId) }) { Text(stringResource(R.string.lists_open)) }
                    }
                    if (card.undone) {
                        Text(
                            text = stringResource(R.string.assistant_undone),
                            style = MaterialTheme.typography.labelMedium,
                            color = onContainer,
                        )
                    } else if (card.reversible) {
                        TextButton(onClick = onUndo) { Text(stringResource(R.string.assistant_undo)) }
                    }
                }
            }
        }
    }
}
