package com.smartremind.agent

/**
 * The append-only agent-action log (doc 02 §1 Layer 3) — one small, shared record of every mutation
 * the assistant makes in a session. It powers two features at once:
 *
 *  - **Undo** ("undo that" / "no, put it back"): each reversible action carries an inverse closure,
 *    so the `undo` tool and the confirm-card Undo button both just replay it.
 *  - **Smart-confirm** (doc 02 §3): the UI renders the most recent create/edit/delete/convert/restock
 *    as a confirm card (a prominent one when [AgentAction.high]), so the user sees the structured
 *    interpretation in plain words and can reverse it in one tap.
 *
 * Kept in memory for the app's lifetime (built once in AppContainer). This is deliberately NOT a Room
 * table: it never gates a reminder, and reminders are already recoverable on their own (soft-delete +
 * the full JSON export), so an in-session log is enough for "undo by asking". Persisting it across
 * restarts is a later call.
 */

enum class ActionKind {
    CREATE, EDIT, DELETE, COMPLETE, SKIP, SNOOZE, RESTOCK, CONVERT, RECORD_METER,
    /** Lists feature (doc 03): a checklist was created / changed / deleted. */
    LIST_CREATE, LIST_EDIT, LIST_DELETE,
}

/**
 * One logged mutation. [reverse] is the inverse operation (null when the action can't be cleanly
 * undone, e.g. a completion that also wrote a history row); running it flips [undone]. [summary] is a
 * plain-language description of the resulting reminder/change for the confirm card; [high] marks a
 * high-stakes result (a deadline, an anniversary, a consumable, or an alarm) that always deserves a card.
 */
class AgentAction(
    val id: String,
    val kind: ActionKind,
    val taskId: String?,
    val title: String,
    val summary: String,
    val high: Boolean,
    private val reverse: (suspend () -> Unit)?,
    /** The checklist this action is about (Lists feature); null for reminder actions. */
    val listId: String? = null,
) {
    @Volatile
    var undone: Boolean = false
        private set

    val reversible: Boolean get() = reverse != null && !undone

    internal suspend fun runReverse() {
        val r = reverse ?: return
        r()
        undone = true
    }
}

/** The outcome of an undo attempt, surfaced to the UI and (as JSON) to the model. */
data class UndoOutcome(val ok: Boolean, val message: String, val title: String? = null)

/** Bounded, thread-safe, append-only. Newest last. */
class AgentActionLog(private val capacity: Int = 50) {

    private val lock = Any()
    private val ordinals = ArrayList<Long>()
    private val items = ArrayList<AgentAction>()
    private var counter = 0L

    /** A marker for "everything up to now"; pass to [since] to collect a single run's actions. */
    fun mark(): Long = synchronized(lock) { counter }

    fun record(action: AgentAction) = synchronized(lock) {
        counter += 1
        ordinals.add(counter)
        items.add(action)
        while (items.size > capacity) {
            items.removeAt(0)
            ordinals.removeAt(0)
        }
    }

    /** Actions recorded after [marker], oldest first. */
    fun since(marker: Long): List<AgentAction> = synchronized(lock) {
        items.filterIndexed { i, _ -> ordinals[i] > marker }
    }

    fun findById(actionId: String): AgentAction? = synchronized(lock) {
        items.lastOrNull { it.id == actionId }
    }

    fun lastReversible(): AgentAction? = synchronized(lock) {
        items.lastOrNull { it.reversible }
    }

    /**
     * Reverse a specific action (by [actionId]) or, when null, the most recent reversible one.
     * Idempotent: an already-undone or unknown action returns a friendly non-ok outcome.
     */
    suspend fun undo(actionId: String?): UndoOutcome {
        val action = if (actionId != null) findById(actionId) else lastReversible()
        return when {
            action == null -> UndoOutcome(false, "There's nothing I can undo.")
            action.undone -> UndoOutcome(false, "That was already undone.", action.title)
            !action.reversible -> UndoOutcome(false, "I can't automatically undo that one.", action.title)
            else -> try {
                action.runReverse()
                UndoOutcome(true, "Undone.", action.title)
            } catch (e: Exception) {
                UndoOutcome(false, e.message ?: "Couldn't undo that.", action.title)
            }
        }
    }
}
