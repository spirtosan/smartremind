package com.smartremind.agent

import com.smartremind.agent.tools.ToolRegistry
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * The app-facing entry point to the one agent (ported from SmartBudget, reminder version). The UI
 * goes through here: build the system prompt from the current brain + a live snapshot, run the tool
 * loop over a conversation, and hand back an [AgentResult].
 *
 * Dependencies are injected so the engine is unit-testable without Android: a [BrainSource], a key
 * provider, a clock, a reply-language provider and the shared [AgentActionLog]. A [providerOverride]
 * lets tests inject a fake [AgentProvider]. Effort is "strong" everywhere — one wrong reminder costs
 * more than any token saving. Blocking; call from Dispatchers.IO.
 *
 * The [AgentActionLog] serves two features: the run's mutations are attached to [AgentResult.Answer]
 * (so the UI can show a confirm card), and [undo] reverses one by id (the card's Undo button).
 */
class AgentEngine(
    private val brain: BrainSource,
    /**
     * Builds the active provider for one run. Called once per [run] so a mid-session provider
     * or key change in Settings takes effect on the next message. Injected (rather than a bare
     * key) so the choice of Gemini vs DeepSeek lives in one place — see [com.smartremind.di.AppContainer].
     */
    private val providerFactory: () -> AgentProvider = {
        throw IllegalStateException("No AgentProvider configured")
    },
    private val providerOverride: AgentProvider? = null,
    private val toolRegistry: ToolRegistry = ToolRegistry(emptyList()),
    private val actionLog: AgentActionLog = AgentActionLog(),
    private val clock: () -> ZonedDateTime = { ZonedDateTime.now() },
    /** The app's UI language — only a last-resort fallback for the reply language. */
    private val replyLanguageProvider: () -> String = { "English" },
    /** Settings → "Assistant replies in": a fixed language, or null for Auto (match the user's message). */
    private val forcedReplyLanguageProvider: () -> String? = { null },
    private val logger: (String) -> Unit = {},
    /** Shared with the reminder tools: the send time of the message being handled (anchors in_minutes). */
    private val turnClock: TurnClock = TurnClock(),
) {
    /**
     * @param sentAt when the user sent the latest message. Relative times ("in 20 minutes") are
     *   anchored here, not at tool-execution time, so a slow model round-trip never delays a timer.
     */
    fun run(
        conversation: MutableList<AgentMessage>,
        effort: String = "strong",
        extraSystem: String? = null,
        sentAt: ZonedDateTime? = null,
    ): AgentResult =
        try {
            turnClock.set(sentAt ?: clock())
            val provider = providerOverride ?: providerFactory()
            val agent = Agent(provider, toolRegistry, log = logger)
            val system = AgentPrompt.system(brain, snapshot(conversation), extraSystem)
            val marker = actionLog.mark()
            when (val result = agent.run(system, conversation, effort)) {
                is AgentResult.Answer -> result.copy(actions = actionLog.since(marker))
                else -> result
            }
        } catch (e: Exception) {
            AgentResult.Failed(e.message ?: "Something went wrong — please try again.")
        }

    /** One-shot: send a single user message on a fresh conversation, return the result. */
    fun ask(userText: String, effort: String = "strong", extraSystem: String? = null): AgentResult =
        run(mutableListOf(AgentMessage.user(userText)), effort, extraSystem)

    /** Reverse a logged action (the confirm card's Undo). Blocking; call from Dispatchers.IO. */
    fun undo(actionId: String): UndoOutcome =
        try {
            kotlinx.coroutines.runBlocking { actionLog.undo(actionId) }
        } catch (e: Exception) {
            UndoOutcome(false, e.message ?: "Couldn't undo that.")
        }

    private fun snapshot(conversation: List<AgentMessage>): AgentSnapshot {
        val now = clock()
        val appLanguage = replyLanguageProvider()
        val userTexts = conversation.filter { it.role == AgentMessage.Role.USER }.mapNotNull { it.text }
        return AgentSnapshot(
            // English on purpose (like FireCheck.describe): model-facing text in the phone's language
            // pulled replies into that language even when the user wrote in another.
            nowText = now.format(DateTimeFormatter.ofPattern("EEEE, d MMMM yyyy, HH:mm", Locale.ENGLISH)),
            timezone = now.zone.id,
            replyLanguage = appLanguage,
            replyRule = ReplyLanguage.directive(forcedReplyLanguageProvider(), userTexts, appLanguage),
        )
    }
}
