package com.smartremind.agent.tools

import com.smartremind.agent.AgentActionLog
import com.smartremind.agent.ToolSpec
import kotlinx.coroutines.runBlocking
import org.json.JSONObject

/**
 * Reverse the last (or a named) logged action — the model side of "undo that" / "put it back"
 * (doc 02 §2 D + Layer 3). The confirm-card Undo button reverses through the same [AgentActionLog],
 * so both paths behave identically. Completions are audited but not auto-reversible; the log returns
 * a friendly message in that case.
 */
class UndoTool(private val log: AgentActionLog) : Tool {
    override val spec = ToolSpec(
        name = "undo",
        description = "Undo the most recent change you made (creating, editing, deleting, snoozing " +
            "or restocking a reminder, or any change to a list), or a specific one by its action id. Use for 'undo that', " +
            "'no, put it back', 'cancel that last change'.",
        parameters = Schema.obj(
            mapOf("action_id" to Schema.str("Optional id of the action to undo; omit for the last one.")),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val actionId = args.strOrNull("action_id")
        val outcome = runBlocking { log.undo(actionId) }
        return if (outcome.ok) {
            ToolJson.ok("undone" to true, "title" to outcome.title)
        } else {
            ToolJson.error(outcome.message, "title" to outcome.title)
        }
    }
}
