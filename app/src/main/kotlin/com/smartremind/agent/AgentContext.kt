package com.smartremind.agent

/**
 * Silent context management for a long chat (ported from SmartBudget): no token meter. Once the
 * visible conversation grows past a budget, the oldest turns are folded into a short running
 * summary and dropped, keeping the most recent turns intact. Because the reminders themselves live
 * in the database, nothing important is lost when old chat turns are trimmed. "Start fresh" (in the
 * UI) simply clears the list.
 *
 * This trims only USER/ASSISTANT text turns (the visible transcript). Tool turns belong to a single
 * in-flight run and are never persisted here.
 */
object AgentContext {

    private const val KEEP_RECENT = 12          // recent turns always kept verbatim
    private const val CHAR_BUDGET = 12_000      // approx; trims when the transcript exceeds this

    data class Trimmed(val summary: String?, val messages: List<AgentMessage>)

    /** Return a trimmed transcript: a rolling summary line plus the most recent turns. */
    fun trim(all: List<AgentMessage>, priorSummary: String?): Trimmed {
        val visible = all.filter { it.role != AgentMessage.Role.TOOL }
        val totalChars = visible.sumOf { (it.text?.length ?: 0) }
        if (visible.size <= KEEP_RECENT && totalChars <= CHAR_BUDGET) {
            // Defensive copy: never hand back the caller's own list. A caller that clears its
            // transcript after trimming (to store the kept turns) would otherwise empty this too.
            return Trimmed(priorSummary, all.toList())
        }
        val recent = visible.takeLast(KEEP_RECENT)
        val older = visible.dropLast(KEEP_RECENT)
        val summary = buildSummary(priorSummary, older)
        return Trimmed(summary, recent)
    }

    private fun buildSummary(prior: String?, older: List<AgentMessage>): String {
        val sb = StringBuilder()
        if (!prior.isNullOrBlank()) sb.append(prior.trim()).append(' ')
        val gist = older.joinToString(" ") { m ->
            val who = if (m.role == AgentMessage.Role.USER) "User" else "Assistant"
            "$who: ${m.text?.take(160).orEmpty()}"
        }
        sb.append(gist)
        return sb.toString().take(1500)
    }
}
