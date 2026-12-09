package com.smartremind.agent

import com.smartremind.agent.tools.ToolOutcome
import com.smartremind.agent.tools.ToolRegistry

/**
 * The one tool-using loop (ported from SmartBudget). Each turn: ask the provider for the next move;
 * if it wants tools, run them and feed the results back; repeat until it answers with plain text or
 * asks the user. ask_user pauses the run and returns a [AgentResult.Question] the UI must answer (by
 * appending the answer as a user turn and calling run again).
 *
 * The [conversation] list is mutated in place with the assistant/tool turns, so a caller can persist
 * it and resume. Blocking; call from a background dispatcher.
 */
class Agent(
    private val provider: AgentProvider,
    private val registry: ToolRegistry,
    private val maxSteps: Int = 8,
    private val log: (String) -> Unit = {},
) {
    /** Start (or continue) a run over [conversation], which must end with the user's latest turn. */
    fun run(system: String, conversation: MutableList<AgentMessage>, effort: String): AgentResult {
        var lastTokens = 0
        var steps = 0
        val runStart = System.currentTimeMillis()
        while (steps < maxSteps) {
            steps++
            val reply = try {
                provider.step(system, conversation, registry.specs(), effort)
            } catch (e: Exception) {
                log("agent run: steps=$steps wallMs=${System.currentTimeMillis() - runStart} outcome=failed")
                return AgentResult.Failed(e.message ?: "The assistant couldn't be reached — please try again.")
            }
            lastTokens = reply.promptTokens.takeIf { it > 0 } ?: lastTokens

            if (reply.toolCalls.isEmpty()) {
                val text = reply.text?.trim().orEmpty()
                log("agent run: steps=$steps wallMs=${System.currentTimeMillis() - runStart} outcome=answer")
                return AgentResult.Answer(text.ifBlank { "Done." }, lastTokens)
            }

            // Record the assistant's tool-call turn. reasoningContent is carried so a thinking-mode
            // provider (DeepSeek) can resend it on the next round-trip — required once tools are in play.
            conversation.add(AgentMessage.assistant(reply.text, reply.toolCalls, reply.reasoningContent))

            for (call in reply.toolCalls) {
                when (val outcome = registry.call(call)) {
                    is ToolOutcome.AskUser -> {
                        log("agent run: steps=$steps wallMs=${System.currentTimeMillis() - runStart} outcome=question")
                        return AgentResult.Question(outcome.question, outcome.options, call.id)
                    }
                    is ToolOutcome.Data ->
                        conversation.add(AgentMessage.tool(call.id, call.name, outcome.json))
                }
            }
        }
        log("agent run: steps=$steps wallMs=${System.currentTimeMillis() - runStart} outcome=maxSteps")
        return AgentResult.Answer("I've done what I can for now — could you tell me the next step?", lastTokens)
    }
}
