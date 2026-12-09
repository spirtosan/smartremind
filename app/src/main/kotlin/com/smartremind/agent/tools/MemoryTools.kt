package com.smartremind.agent.tools

import com.smartremind.agent.ProfileStore
import com.smartremind.agent.ToolSpec
import org.json.JSONObject
import java.time.LocalDate
import java.util.Locale

/**
 * The correction→rule flywheel (M-E, doc 02 §2 C). When the user teaches the assistant something
 * that should stick — how to read a phrase ("the usual meds" = 08:00 & 20:00), or a standing
 * preference ("always warn me a day before birthdays") — the model records it here so it stops
 * getting it wrong. The rules and preferences are loaded back into the prompt every turn (via
 * [com.smartremind.agent.AgentPrompt]), so a saved rule takes effect on the next message.
 *
 * These write only the user's own plain files ([ProfileStore]); they never touch the reminder store.
 */

class UpsertRuleTool(
    private val store: ProfileStore,
    private val today: () -> LocalDate = { LocalDate.now() },
) : Tool {
    override val spec = ToolSpec(
        name = "upsert_rule",
        description = "Remember a standing rule the user taught you, so you apply it from now on " +
            "(e.g. \"'the usual meds' means a RECURRING reminder at 08:00 and 20:00\"). Use a stable, " +
            "short id (like 'usual-meds') so teaching it again updates the same rule instead of " +
            "duplicating it. Only save durable rules, not one-off details.",
        parameters = Schema.obj(
            properties = mapOf(
                "id" to Schema.str("Short stable id for the rule, e.g. 'usual-meds'. Reuse it to update."),
                "rule" to Schema.str("The rule in one plain sentence, in the user's own terms."),
            ),
            required = listOf("rule"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val rule = args.strOrNull("rule") ?: return ToolJson.error("'rule' is required.")
        val id = args.strOrNull("id")?.let(::slug) ?: slug(rule).take(40)
        return runCatching {
            val updated = RulesJsonl.upsert(store.readRules(), id, rule, today().toString())
            store.writeRules(updated)
            ToolJson.ok("id" to id, "saved" to true)
        }.getOrElse { ToolJson.error(it.message ?: "Could not save the rule.") }
    }
}

class RemoveRuleTool(private val store: ProfileStore) : Tool {
    override val spec = ToolSpec(
        name = "remove_rule",
        description = "Forget a standing rule the user no longer wants, by its id.",
        parameters = Schema.obj(
            mapOf("id" to Schema.str("The rule's id.")),
            required = listOf("id"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val id = args.strOrNull("id")?.let(::slug) ?: return ToolJson.error("'id' is required.")
        return runCatching {
            store.writeRules(RulesJsonl.remove(store.readRules(), id))
            ToolJson.ok("id" to id, "removed" to true)
        }.getOrElse { ToolJson.error(it.message ?: "Could not remove the rule.") }
    }
}

class SetPreferenceTool(
    private val store: ProfileStore,
    private val today: () -> LocalDate = { LocalDate.now() },
) : Tool {
    override val spec = ToolSpec(
        name = "set_preference",
        description = "Record a standing preference about how the user wants reminders handled " +
            "(e.g. 'prefers alarms for morning medicine', 'quiet after 22:00'). Saved to their " +
            "profile and applied going forward. For a phrase-to-reminder shortcut, use upsert_rule instead.",
        parameters = Schema.obj(
            mapOf("preference" to Schema.str("The preference in one plain sentence.")),
            required = listOf("preference"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val pref = args.strOrNull("preference") ?: return ToolJson.error("'preference' is required.")
        return runCatching {
            store.writeProfile(ProfileMd.addPreference(store.readProfile(), pref, today().toString()))
            ToolJson.ok("saved" to true)
        }.getOrElse { ToolJson.error(it.message ?: "Could not save the preference.") }
    }
}

/** Lower-case, hyphenated, ascii-ish id so rule ids stay stable and file-safe. */
private fun slug(s: String): String =
    s.trim().lowercase(Locale.ROOT)
        .replace(Regex("[^a-z0-9]+"), "-")
        .trim('-')
        .ifBlank { "rule" }
