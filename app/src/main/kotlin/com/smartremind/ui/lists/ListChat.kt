package com.smartremind.ui.lists

import android.app.Activity
import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import com.smartremind.R
import com.smartremind.agent.AgentAction
import com.smartremind.agent.AgentEngine
import com.smartremind.agent.AgentResult
import com.smartremind.agent.ChatSession
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.ZonedDateTime
import java.util.Locale

/** One line of the small assistant transcript on the Lists screens. */
data class ListChatMessage(
    val id: Long,
    val fromUser: Boolean,
    val text: String,
    /** Logged actions this reply made (reversible ones) — the reply's Undo reverses them all. */
    val actionIds: List<String> = emptyList(),
    val undone: Boolean = false,
)

data class ListChatState(
    val messages: List<ListChatMessage> = emptyList(),
    val isSending: Boolean = false,
    val error: String? = null,
)

/**
 * The assistant, embedded in a Lists screen: a multi-turn [ChatSession] whose every turn carries a
 * fresh [context] note (the open list and its current items), so "add eggs", "bought the milk" and
 * follow-ups just work while the list updates live above. Owned by a ViewModel (pass its scope).
 */
class ListChatController(
    private val scope: CoroutineScope,
    private val engine: AgentEngine,
    private val context: suspend () -> String?,
    /**
     * Runs (on IO) after every answer with the actions it made; may fix something up and return a
     * note for the model's memory (e.g. "the app attached the list to the new reminder").
     */
    private val afterAnswer: suspend (List<AgentAction>) -> String? = { null },
) {
    private val session = ChatSession(engine)
    private val _state = MutableStateFlow(ListChatState())
    val state: StateFlow<ListChatState> = _state.asStateFlow()
    private var nextId = 0L

    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || _state.value.isSending) return
        _state.update {
            it.copy(messages = it.messages + ListChatMessage(nextId++, true, trimmed), isSending = true, error = null)
        }
        val sentAt = ZonedDateTime.now()
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                val ctx = runCatching { context() }.getOrNull()
                val r = session.send(trimmed, sentAt, ctx)
                if (r is AgentResult.Answer) {
                    runCatching { afterAnswer(r.actions) }.getOrNull()?.let { session.note(it) }
                }
                r
            }
            _state.update { st ->
                when (result) {
                    is AgentResult.Answer -> st.copy(
                        messages = st.messages + ListChatMessage(
                            id = nextId++,
                            fromUser = false,
                            text = result.text.replace("**", "").replace("__", ""),
                            actionIds = result.actions.filter { it.reversible }.map { it.id },
                        ),
                        isSending = false,
                    )
                    is AgentResult.Question -> st.copy(
                        messages = st.messages + ListChatMessage(nextId++, false, ChatSession.questionText(result)),
                        isSending = false,
                    )
                    is AgentResult.Failed -> st.copy(isSending = false, error = result.message)
                }
            }
        }
    }

    /** Reverse everything one reply did (newest first) and tell the model so its memory matches. */
    fun undo(message: ListChatMessage) {
        if (message.undone || message.actionIds.isEmpty()) return
        scope.launch {
            val failures = withContext(Dispatchers.IO) {
                message.actionIds.reversed().map { engine.undo(it) }.filter { !it.ok }
            }
            session.note("[app note: the user tapped Undo on your last change; it was reverted.]")
            _state.update { st ->
                st.copy(
                    messages = st.messages.map { if (it.id == message.id) it.copy(undone = true) else it },
                    error = failures.firstOrNull()?.message,
                )
            }
        }
    }

    fun clear() {
        session.clear()
        _state.value = ListChatState()
    }

    fun dismissError() = _state.update { it.copy(error = null) }
}

/**
 * The assistant bar at the bottom of a Lists screen: a short, scrollable transcript (only once there
 * is one) above a mic + text + Send row. Replies that changed something get an Undo.
 */
@Composable
fun ListChatPanel(
    state: ListChatState,
    placeholder: String,
    onSend: (String) -> Unit,
    onUndo: (ListChatMessage) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var input by rememberSaveable { mutableStateOf("") }
    val startVoice = rememberVoiceInput { spoken -> input = if (input.isBlank()) spoken else "$input $spoken" }
    val listState = rememberLazyListState()
    LaunchedEffect(state.messages.size) {
        if (state.messages.isNotEmpty()) listState.animateScrollToItem(state.messages.size - 1)
    }

    Column(modifier = modifier.fillMaxWidth()) {
        HorizontalDivider()
        if (state.messages.isNotEmpty()) {
            Row(
                modifier = Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    stringResource(R.string.lists_ai_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f),
                )
                TextButton(onClick = onClear, enabled = !state.isSending) { Text(stringResource(R.string.assistant_new_chat)) }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxWidth().heightIn(max = 200.dp).padding(horizontal = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(state.messages, key = { it.id }) { msg -> ChatLine(msg, onUndo) }
            }
        }
        state.error?.let { err ->
            Text(
                text = err,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            IconButton(onClick = startVoice, enabled = !state.isSending) {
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
                placeholder = { Text(placeholder) },
                maxLines = 4,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Send),
                keyboardActions = KeyboardActions(onSend = {
                    if (input.isNotBlank() && !state.isSending) {
                        onSend(input)
                        input = ""
                    }
                }),
            )
            if (state.isSending) {
                CircularProgressIndicator(modifier = Modifier.padding(8.dp).size(28.dp))
            } else {
                TextButton(
                    enabled = input.isNotBlank(),
                    onClick = {
                        onSend(input)
                        input = ""
                    },
                ) { Text(stringResource(R.string.assistant_send)) }
            }
        }
    }
}

@Composable
private fun ChatLine(msg: ListChatMessage, onUndo: (ListChatMessage) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = if (msg.fromUser) Arrangement.End else Arrangement.Start,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Surface(
            color = if (msg.fromUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
            shape = RoundedCornerShape(14.dp),
            modifier = Modifier.widthIn(max = 280.dp),
        ) {
            Text(
                text = msg.text,
                style = MaterialTheme.typography.bodyMedium,
                color = if (msg.fromUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            )
        }
        if (!msg.fromUser && msg.actionIds.isNotEmpty()) {
            if (msg.undone) {
                Text(
                    stringResource(R.string.assistant_undone),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(start = 8.dp),
                )
            } else {
                TextButton(onClick = { onUndo(msg) }) { Text(stringResource(R.string.assistant_undo)) }
            }
        }
    }
}

/** System speech recogniser (same as the Assistant screen): returns a launcher; the transcript goes to [onResult]. */
@Composable
fun rememberVoiceInput(onResult: (String) -> Unit): () -> Unit {
    val context = LocalContext.current
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            val spoken = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spoken.isNullOrBlank()) onResult(spoken)
        }
    }
    return remember(launcher) {
        {
            val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, Locale.getDefault())
                putExtra(RecognizerIntent.EXTRA_PROMPT, context.getString(R.string.voice_prompt))
            }
            runCatching { launcher.launch(intent) }
            Unit
        }
    }
}
