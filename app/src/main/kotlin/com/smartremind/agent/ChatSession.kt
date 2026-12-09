package com.smartremind.agent

import com.smartremind.agent.tools.FireCheck
import java.time.ZonedDateTime

/**
 * One multi-turn conversation with the assistant, reusable by any screen (the Lists screens use it;
 * the main Assistant keeps its own richer view model). Holds the visible USER/ASSISTANT transcript
 * plus a rolling summary ([AgentContext]) so follow-ups ("and add bread too", "no, 2 of them") work.
 *
 * [context] on each [send] is a volatile system note — e.g. the LIST FOCUS block with the open list's
 * current items — rebuilt fresh every turn, so the model always sees the list as it is now. Blocking;
 * call from Dispatchers.IO, one send at a time.
 */
class ChatSession(private val engine: AgentEngine) {

    private val transcript = mutableListOf<AgentMessage>()
    private var summary: String? = null

    val isEmpty: Boolean get() = transcript.isEmpty()

    fun clear() {
        transcript.clear()
        summary = null
    }

    /** Record something the app did (e.g. an Undo tap) so the model's memory matches the screen. */
    fun note(text: String) {
        transcript.add(AgentMessage.assistant(text))
    }

    fun send(text: String, sentAt: ZonedDateTime = ZonedDateTime.now(), context: String? = null): AgentResult {
        transcript.add(AgentMessage.user("[sent: ${FireCheck.describe(sentAt)}] ${text.trim()}"))
        val folded = AgentContext.trim(transcript, summary)
        // Copy BEFORE clearing: trim may hand back the same list instance (see AssistantViewModel).
        val kept = folded.messages.toList()
        summary = folded.summary
        transcript.clear()
        transcript.addAll(kept)

        val extra = listOfNotNull(
            context?.takeIf { it.isNotBlank() },
            summary?.takeIf { it.isNotBlank() }?.let { "Earlier in this conversation (summary): $it" },
        ).joinToString("\n\n").ifBlank { null }

        val result = engine.run(kept.toMutableList(), extraSystem = extra, sentAt = sentAt)
        when (result) {
            is AgentResult.Answer -> transcript.add(AgentMessage.assistant(result.text))
            is AgentResult.Question -> transcript.add(AgentMessage.assistant(questionText(result)))
            is AgentResult.Failed -> Unit
        }
        return result
    }

    companion object {
        fun questionText(q: AgentResult.Question): String =
            if (q.options.isEmpty()) q.question else "${q.question}\n(${q.options.joinToString(" / ")})"
    }
}
