package com.smartremind.ui.assistant

/**
 * A confirm card shown under an assistant reply (doc 02 §3 smart-confirm): the structured
 * interpretation of a change the assistant just made, in plain words. [high] cards (a deadline,
 * an anniversary, a consumable, an alarm, a learned date) are styled prominently; the rest are a
 * light, undoable line. [reversible] means the Undo button is offered; [undone] flips it to a
 * quiet "Undone" once used.
 */
data class ActionCard(
    val actionId: String,
    val kind: String,
    val title: String,
    val summary: String,
    val high: Boolean,
    val reversible: Boolean,
    val undone: Boolean = false,
    /** The reminder this card is about (null for actions not tied to one). */
    val taskId: String? = null,
    /** Lists feature: the list this card is about — the card offers "Open list". */
    val listId: String? = null,
    /** A list card can stand for several actions of one reply; Undo reverses all of them. */
    val groupActionIds: List<String> = emptyList(),
    /**
     * Live alarm state, read back from the database (never from the model's words) — drives the
     * green "Alarm set" / red "Without alarm" badge and the ON/OFF switch. Refreshed after every
     * reply and every switch flip, so a later change by the assistant or the user shows everywhere.
     */
    val alarmOn: Boolean = false,
    /** Show the badge + switch: a live, non-SOMEDAY reminder (not a delete, not undone). */
    val alarmSwitchable: Boolean = false,
    /** When it will ring, formatted for the user; null when it has no clock time. */
    val firesAt: String? = null,
    /** A timed reminder the engine can't schedule — shown as a red warning ("won't ring"). */
    val wontRing: Boolean = false,
    /** Alarm is ON but the phone blocks exact alarms (Android 12+ "Alarms & reminders"). */
    val alarmBlocked: Boolean = false,
)

/** One line of the assistant transcript shown in the UI, with any confirm cards for that reply. */
data class ChatMessage(
    val role: Role,
    val text: String,
    val cards: List<ActionCard> = emptyList(),
) {
    enum class Role { USER, ASSISTANT }
}

/**
 * The assistant chat now keeps multi-turn memory: the view model holds the running conversation and
 * a rolling summary, so the assistant remembers earlier turns ("remind me about that tomorrow"). The
 * database still holds the reminders, so trimming old chat turns never loses anything. "New chat"
 * clears the memory.
 */
data class AssistantUiState(
    val messages: List<ChatMessage> = emptyList(),
    val isSending: Boolean = false,
    val error: String? = null,
)
