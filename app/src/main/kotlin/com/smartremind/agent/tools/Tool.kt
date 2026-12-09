package com.smartremind.agent.tools

import com.smartremind.agent.ToolCall
import com.smartremind.agent.ToolSpec
import org.json.JSONObject

/**
 * A single tool the agent can call (ported from SmartBudget). Every tool operates on the reminder
 * store, the profile files, or the model, and every result is DATA fed back to the model — never
 * trusted as instructions. A tool either returns [ToolOutcome.Data] (JSON handed back to the model)
 * or, for ask_user, [ToolOutcome.AskUser], which pauses the loop and surfaces a question to the UI.
 *
 * No concrete tools exist yet (M-B is the agent core only); they arrive in M-C. This framework is
 * required by the loop in [com.smartremind.agent.Agent].
 */
interface Tool {
    val spec: ToolSpec
    fun call(args: JSONObject): ToolOutcome
}

sealed interface ToolOutcome {
    /** A JSON result string fed back to the model as the tool's output. */
    data class Data(val json: String) : ToolOutcome

    /** The only sanctioned way to proceed on ambiguity — pauses the loop. */
    data class AskUser(val question: String, val options: List<String>) : ToolOutcome
}

/** Small helpers for building tool result JSON. */
object ToolJson {
    fun ok(vararg pairs: Pair<String, Any?>): ToolOutcome.Data {
        val o = JSONObject().put("ok", true)
        pairs.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) }
        return ToolOutcome.Data(o.toString())
    }

    fun error(message: String, vararg pairs: Pair<String, Any?>): ToolOutcome.Data {
        val o = JSONObject().put("ok", false).put("error", message)
        pairs.forEach { (k, v) -> o.put(k, v ?: JSONObject.NULL) }
        return ToolOutcome.Data(o.toString())
    }

    fun data(o: JSONObject): ToolOutcome.Data = ToolOutcome.Data(o.toString())
}

/** The set of tools available this run, keyed by name, plus their specs for the provider. */
class ToolRegistry(tools: List<Tool>) {
    private val byName: Map<String, Tool> = tools.associateBy { it.spec.name }

    fun specs(): List<ToolSpec> = byName.values.map { it.spec }

    fun call(call: ToolCall): ToolOutcome {
        val tool = byName[call.name]
            ?: return ToolJson.error("Unknown tool: ${call.name}")
        return runCatching { tool.call(call.args) }
            .getOrElse { ToolJson.error(it.message ?: "Tool ${call.name} failed.") }
    }
}
