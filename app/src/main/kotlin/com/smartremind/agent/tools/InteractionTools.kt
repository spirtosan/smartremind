package com.smartremind.agent.tools

import com.smartremind.agent.ToolSpec
import org.json.JSONObject

/**
 * The only sanctioned way to proceed on ambiguity (brain.md: ask, don't guess). Pauses the loop and
 * surfaces a question with tappable options; the user's answer is fed back as this call's result.
 */
class AskUserTool : Tool {
    override val spec = ToolSpec(
        name = "ask_user",
        description = "Ask the user ONE short question when you genuinely can't tell what they mean " +
            "(which type, an unclear date, one-off vs recurring). Offer 2-4 short options when you can. " +
            "Never use this to confirm something you already understand — just do it.",
        parameters = Schema.obj(
            properties = mapOf(
                "question" to Schema.str("The single, short question to ask."),
                "options" to Schema.arr("2-4 short tappable answers, if applicable.", Schema.str("option")),
            ),
            required = listOf("question"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val question = args.strOrNull("question") ?: return ToolJson.error("'question' is required.")
        val options = args.stringListOrNull("options") ?: emptyList()
        return ToolOutcome.AskUser(question, options)
    }
}
