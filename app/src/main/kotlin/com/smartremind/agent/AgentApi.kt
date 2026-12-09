package com.smartremind.agent

import org.json.JSONObject

/**
 * Provider-agnostic contract for the one tool-using agent (ported from SmartBudget, adapted to the
 * reminder domain). A provider takes the system prompt, the running conversation, the available
 * tool specs and an effort tier, and returns assistant text and/or tool calls. Two concrete
 * providers exist — [GeminiProvider] and [DeepSeekProvider]; exactly one is active per run,
 * chosen from settings in [com.smartremind.di.AppContainer]. The loop is unchanged either way.
 */

/** JSON-schema description of a tool the model may call. */
data class ToolSpec(val name: String, val description: String, val parameters: JSONObject)

/**
 * A model's request to run a tool. [args] are already parsed to a JSON object. [thoughtSignature]
 * is the opaque token Gemini attaches to a functionCall part; it MUST be echoed back verbatim when
 * the call is resent, or the next request is rejected (HTTP 400).
 */
data class ToolCall(
    val id: String,
    val name: String,
    val args: JSONObject,
    val thoughtSignature: String? = null,
)

/** One turn in the agent conversation, in a provider-neutral shape. */
data class AgentMessage(
    val role: Role,
    val text: String? = null,
    val toolCalls: List<ToolCall> = emptyList(),   // role = ASSISTANT
    val toolCallId: String? = null,                // role = TOOL
    val toolName: String? = null,                  // role = TOOL
    /**
     * The model's chain-of-thought for an ASSISTANT turn, when the provider runs in thinking mode.
     * DeepSeek REQUIRES every prior turn's reasoning_content to be resent verbatim once tools are in
     * play, or the next request is rejected (HTTP 400) — the exact analog of Gemini's
     * [ToolCall.thoughtSignature]. Null for providers/turns without reasoning (e.g. Gemini).
     */
    val reasoningContent: String? = null,          // role = ASSISTANT
) {
    enum class Role { USER, ASSISTANT, TOOL }

    companion object {
        fun user(text: String) = AgentMessage(Role.USER, text = text)
        fun assistant(text: String?, calls: List<ToolCall> = emptyList(), reasoningContent: String? = null) =
            AgentMessage(Role.ASSISTANT, text = text, toolCalls = calls, reasoningContent = reasoningContent)
        fun tool(callId: String, name: String, resultJson: String) =
            AgentMessage(Role.TOOL, text = resultJson, toolCallId = callId, toolName = name)
    }
}

/** One provider round-trip's result. */
data class ProviderReply(
    val text: String?,
    val toolCalls: List<ToolCall>,
    val promptTokens: Int = 0,
    val totalTokens: Int = 0,
    /** Prompt tokens served from Gemini's implicit cache (usageMetadata.cachedContentTokenCount). */
    val cachedTokens: Int = 0,
    /**
     * The reasoning trace for a thinking-mode turn (DeepSeek's `reasoning_content`). Carried onto the
     * recorded assistant turn so it can be resent on the next tool round-trip. Null for non-thinking
     * providers. See [AgentMessage.reasoningContent].
     */
    val reasoningContent: String? = null,
)

/** The provider abstraction (one blocking call; run off the main thread). */
interface AgentProvider {
    /**
     * @param effort "strong" everywhere in SmartRemind — one wrong reminder costs more than any
     *   token saving (matches ShuRemind/SmartBudget). The param is kept for provider flexibility.
     * @return the model's next move: text and/or tool calls.
     */
    fun step(system: String, messages: List<AgentMessage>, tools: List<ToolSpec>, effort: String): ProviderReply
}

/** The outcome of one agent run surfaced to the UI. */
sealed interface AgentResult {
    /** A finished, brief answer to show the user. [tokens] is the last prompt size (for auto-trim). */
    data class Answer(val text: String, val tokens: Int = 0, val actions: List<AgentAction> = emptyList()) : AgentResult

    /**
     * The agent needs a decision before proceeding (the ask_user tool). The UI shows the question;
     * the user's answer is fed back as the tool response for [callId] on resume.
     */
    data class Question(val question: String, val options: List<String>, val callId: String) : AgentResult

    /** Something went wrong (network, key, provider) — a plain message to show. */
    data class Failed(val message: String) : AgentResult
}
