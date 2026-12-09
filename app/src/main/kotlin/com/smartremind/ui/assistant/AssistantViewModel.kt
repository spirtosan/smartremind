package com.smartremind.ui.assistant

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smartremind.agent.ActionKind
import com.smartremind.agent.AgentContext
import com.smartremind.agent.AgentEngine
import com.smartremind.agent.AgentMessage
import com.smartremind.agent.AgentResult
import com.smartremind.agent.tools.FireCheck
import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.repo.TaskRepository
import com.smartremind.engine.TaskStatus
import com.smartremind.engine.TaskType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * Drives the assistant chat with multi-turn memory. It keeps the running conversation ([transcript])
 * and a rolling [summary] (folded by [AgentContext] once the chat grows), so the assistant remembers
 * earlier turns. Each send runs the [AgentEngine] over the real conversation on a background
 * dispatcher and appends the reply plus any confirm cards (doc 02 §3). "New chat" clears the memory.
 */
class AssistantViewModel(
    private val agentEngine: AgentEngine,
    private val taskRepository: TaskRepository,
    /** Live: can the phone ring exact alarms right now? (Android 12+ "Alarms & reminders".) */
    private val canRingExactAlarms: () -> Boolean = { true },
) : ViewModel() {

    private val _uiState = MutableStateFlow(AssistantUiState())
    val uiState: StateFlow<AssistantUiState> = _uiState.asStateFlow()

    /** The visible USER/ASSISTANT transcript (tool turns are per-run and never kept here). */
    private val transcript = mutableListOf<AgentMessage>()
    private var summary: String? = null

    fun send(text: String) {
        val trimmed = text.trim()
        if (trimmed.isEmpty() || _uiState.value.isSending) return

        _uiState.update {
            it.copy(
                messages = it.messages + ChatMessage(ChatMessage.Role.USER, trimmed),
                isSending = true,
                error = null,
            )
        }
        // Stamp the model's copy with the send time: it tells the assistant WHEN each message was
        // said (a follow-up 20 minutes later still knows what "in an hour" meant), and the same
        // instant anchors in_minutes in the tools. The visible bubble stays unstamped.
        val sentAt = ZonedDateTime.now()
        transcript.add(AgentMessage.user("[sent: ${FireCheck.describe(sentAt)}] $trimmed"))

        viewModelScope.launch {
            // Fold older turns into the rolling summary; keep recent ones verbatim.
            val folded = AgentContext.trim(transcript, summary)
            // Snapshot BEFORE mutating transcript: in the common under-budget case trim returns the
            // *same* list instance as transcript, so clearing it first would empty this too and send
            // Gemini an empty `contents` (HTTP 400 "contents is not specified").
            val kept = folded.messages.toList()
            summary = folded.summary
            transcript.clear()
            transcript.addAll(kept)

            val runList = kept.toMutableList() // engine mutates this with tool turns
            val extra = folded.summary
                ?.takeIf { it.isNotBlank() }
                ?.let { "Earlier in this conversation (summary): $it" }

            val result = withContext(Dispatchers.IO) { agentEngine.run(runList, extraSystem = extra, sentAt = sentAt) }
            // Cards are filled from the DATABASE (alarm state, real fire time), never from the reply text.
            val newCards = if (result is AgentResult.Answer) withContext(Dispatchers.IO) { cardsFrom(result).map { withLiveState(it) } } else emptyList()

            _uiState.update { state ->
                when (result) {
                    is AgentResult.Answer -> {
                        // Keep what was actually done (ids, fire times, alarm) in the model's memory,
                        // so a follow-up ("make it 30 min later") targets the right reminder.
                        transcript.add(AgentMessage.assistant(result.text + actionNotes(newCards)))
                        state.copy(
                            messages = state.messages + ChatMessage(ChatMessage.Role.ASSISTANT, result.text, newCards),
                            isSending = false,
                        )
                    }
                    is AgentResult.Question -> {
                        val q = questionText(result)
                        transcript.add(AgentMessage.assistant(q))
                        state.copy(
                            messages = state.messages + ChatMessage(ChatMessage.Role.ASSISTANT, q),
                            isSending = false,
                        )
                    }
                    is AgentResult.Failed ->
                        state.copy(isSending = false, error = result.message)
                }
            }
            // The assistant may have changed a reminder shown on an EARLIER card — refresh them all.
            refreshCards()
        }
    }

    /**
     * The card's Alarm ON/OFF switch. Writes straight to the reminder (the engine re-arms on the
     * write), then tells the assistant so it respects the user's choice, and refreshes every card.
     */
    fun setAlarm(card: ActionCard, on: Boolean) {
        val id = card.taskId ?: return
        viewModelScope.launch {
            val changed = withContext(Dispatchers.IO) {
                val t = taskRepository.getById(id)
                if (t == null || t.deletedAt != null || t.type == TaskType.SOMEDAY) {
                    false
                } else {
                    if (t.alarmMode != on) taskRepository.update(t.copy(alarmMode = on))
                    true
                }
            }
            if (!changed) return@launch
            transcript.add(
                AgentMessage.assistant(
                    "[app note: the user switched the alarm ${if (on) "ON" else "OFF"} for \"${card.title}\" " +
                        "(id=$id) with the switch on the card. Respect this choice.]",
                ),
            )
            refreshCards()
        }
    }

    /** Re-read every card's reminder (alarm state, fire time, permission) from the database. */
    fun refreshCards() {
        viewModelScope.launch {
            val current = _uiState.value.messages
            if (current.none { m -> m.cards.any { it.taskId != null } }) return@launch
            val fresh: Map<String, ActionCard> = withContext(Dispatchers.IO) {
                current.flatMap { it.cards }.associate { it.actionId to withLiveState(it) }
            }
            _uiState.update { state ->
                state.copy(messages = state.messages.map { m ->
                    if (m.cards.isEmpty()) {
                        m
                    } else {
                        // Merge only the live fields: undo/undone flags may have changed meanwhile.
                        m.copy(cards = m.cards.map { c ->
                            val f = fresh[c.actionId] ?: return@map c
                            if (c.undone) c.copy(alarmSwitchable = false, firesAt = null, wontRing = false, alarmBlocked = false)
                            else c.copy(
                                title = f.title,
                                alarmOn = f.alarmOn,
                                alarmSwitchable = f.alarmSwitchable,
                                firesAt = f.firesAt,
                                wontRing = f.wontRing,
                                alarmBlocked = f.alarmBlocked,
                            )
                        })
                    }
                })
            }
        }
    }

    /** Reverse a change from its confirm card (backed by the agent's action log). */
    fun undo(card: ActionCard) {
        if (card.undone || !card.reversible) return
        viewModelScope.launch {
            val outcome = withContext(Dispatchers.IO) {
                // A list card may stand for several actions: reverse them newest first.
                val ids = card.groupActionIds.ifEmpty { listOf(card.actionId) }
                ids.reversed().map { agentEngine.undo(it) }.let { all -> all.firstOrNull { it.ok } ?: all.first() }
            }
            if (!outcome.ok) {
                _uiState.update { it.copy(error = outcome.message) }
                return@launch
            }
            val note = "Undone — restored \"${card.title}\"."
            transcript.add(AgentMessage.assistant(note))
            _uiState.update { state ->
                state.copy(
                    messages = state.messages.map { m ->
                        if (m.cards.any { it.actionId == card.actionId }) {
                            m.copy(cards = m.cards.map { c ->
                                if (c.actionId == card.actionId) c.copy(undone = true, reversible = false) else c
                            })
                        } else {
                            m
                        }
                    } + ChatMessage(ChatMessage.Role.ASSISTANT, note),
                )
            }
            refreshCards()
        }
    }

    /** Start a fresh conversation — clears the multi-turn memory (the reminders themselves stay). */
    fun newChat() {
        transcript.clear()
        summary = null
        _uiState.value = AssistantUiState()
    }

    fun dismissError() = _uiState.update { it.copy(error = null) }

    /** Only the changes worth surfacing as a card; routine ones (complete/skip/snooze/meter) stay silent. */
    private fun cardsFrom(answer: AgentResult.Answer): List<ActionCard> {
        val shown = answer.actions.filter { it.kind in CARD_KINDS }
        val reminderCards = shown
            .filter { it.listId == null }
            // Several edits to one reminder in a single reply → one card (the latest state).
            .let { list -> list.filterIndexed { i, a -> a.taskId == null || list.subList(i + 1, list.size).none { it.taskId == a.taskId } } }
            .map {
                ActionCard(
                    actionId = it.id,
                    kind = it.kind.name,
                    title = it.title,
                    summary = it.summary,
                    high = it.high,
                    reversible = it.reversible,
                    taskId = it.taskId,
                )
            }
        // Lists feature: everything one reply did to one list → one card showing the latest state,
        // whose Undo reverses all of it (e.g. create + add more items).
        val listCards = shown
            .filter { it.listId != null }
            .groupBy { it.listId }
            .map { (listId, acts) ->
                val last = acts.last()
                val kind = when {
                    last.kind == ActionKind.LIST_DELETE -> ActionKind.LIST_DELETE
                    acts.any { it.kind == ActionKind.LIST_CREATE } -> ActionKind.LIST_CREATE
                    else -> ActionKind.LIST_EDIT
                }
                ActionCard(
                    actionId = last.id,
                    kind = kind.name,
                    title = last.title,
                    summary = last.summary,
                    high = false,
                    reversible = acts.any { it.reversible },
                    listId = listId,
                    groupActionIds = acts.map { it.id },
                )
            }
        return reminderCards + listCards
    }

    /** Call on IO: fill a card's alarm/fire-time fields from the reminder as stored now. */
    private suspend fun withLiveState(card: ActionCard): ActionCard {
        val id = card.taskId
        val task = id?.let { taskRepository.getById(it) }
        val live = task != null && task.deletedAt == null && task.status == TaskStatus.ACTIVE && card.kind != ActionKind.DELETE.name && !card.undone
        if (task == null || !live) return card.copy(alarmSwitchable = false, firesAt = null, wontRing = false, alarmBlocked = false)
        val zone = ZoneId.systemDefault()
        val now = ZonedDateTime.now(zone)
        val at = fireTimeOf(task, zone, now)
        val timed = task.type != TaskType.SOMEDAY && task.meterInterval == null
        val alarmOn = task.alarmMode && task.type != TaskType.SOMEDAY
        return card.copy(
            title = task.title,
            alarmOn = alarmOn,
            alarmSwitchable = task.type != TaskType.SOMEDAY,
            firesAt = at?.let { formatForUser(it, now) },
            wontRing = timed && at == null,
            alarmBlocked = alarmOn && !canRingExactAlarms(),
        )
    }

    /** Snooze first, then the engine's stored next fire, then a fresh engine computation. */
    private fun fireTimeOf(t: TaskEntity, zone: ZoneId, now: ZonedDateTime): ZonedDateTime? {
        t.snoozedUntil?.let { Instant.ofEpochMilli(it).atZone(zone) }?.takeIf { it.isAfter(now) }?.let { return it }
        t.nextFireAt?.let { return Instant.ofEpochMilli(it).atZone(zone) }
        return (FireCheck.check(t, zone, now, rejectPast = false) as? FireCheck.Result.Fires)?.at
    }

    private fun formatForUser(at: ZonedDateTime, now: ZonedDateTime): String {
        val sameDay = at.toLocalDate() == now.toLocalDate()
        val pattern = if (sameDay) "HH:mm" else "EEE d MMM, HH:mm"
        return at.format(DateTimeFormatter.ofPattern(pattern, Locale.getDefault()))
    }

    /** What the app actually did, appended to the model's copy of the reply (not shown to the user). */
    private fun actionNotes(cards: List<ActionCard>): String {
        val notes = cards.filter { it.taskId != null }.map { c ->
            val fires = c.firesAt ?: if (c.wontRing) "WILL NOT RING (no time)" else "no clock time"
            "[app note: ${c.kind.lowercase()} \"${c.title}\" id=${c.taskId}; fires $fires; alarm ${if (c.alarmOn) "ON" else "OFF"}]"
        } + cards.filter { it.listId != null }.map { c ->
            "[app note: ${c.kind.lowercase()} list \"${c.title}\" list_id=${c.listId}; ${c.summary}]"
        }
        return if (notes.isEmpty()) "" else "\n" + notes.joinToString("\n")
    }

    private fun questionText(q: AgentResult.Question): String =
        if (q.options.isEmpty()) q.question else "${q.question}\n(${q.options.joinToString(" / ")})"

    private companion object {
        val CARD_KINDS = setOf(
            ActionKind.CREATE, ActionKind.EDIT, ActionKind.DELETE, ActionKind.CONVERT, ActionKind.RESTOCK,
            ActionKind.LIST_CREATE, ActionKind.LIST_EDIT, ActionKind.LIST_DELETE,
        )
    }
}
