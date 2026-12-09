package com.smartremind.agent.tools

import com.smartremind.agent.ActionKind
import com.smartremind.agent.AgentAction
import com.smartremind.agent.AgentActionLog
import com.smartremind.agent.ToolSpec
import com.smartremind.data.repo.CompletionRepository
import com.smartremind.data.repo.TaskRepository
import com.smartremind.engine.CompletionAction
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/**
 * Cancel (or bring back) specific days / single times of a repeating reminder without touching its
 * schedule — any number of dates, any spread: tomorrow; Tue+Wed+Fri next week; three days in the
 * second week of next month; a whole range; just the 20:00 dose on Friday. All the logic and every
 * check lives in the pure, tested [SkipPlanner]; this is the org.json wrapper. The result lists an
 * outcome per date plus the real next fires, so the reply can only state what actually happened.
 */
class SkipDatesTool(
    private val taskRepo: TaskRepository,
    private val completionRepo: CompletionRepository,
    private val actionLog: AgentActionLog,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) : Tool {
    override val spec = ToolSpec(
        name = "skip_dates",
        description = "Cancel specific days (or single times) of a REPEATING reminder, keeping its " +
            "schedule: 'no lesson tomorrow', 'skip Tue, Wed and Fri next week', 'skip the 9th to " +
            "13th of November', 'skip only the 20:00 pill on Friday'. Also brings cancelled days back " +
            "(restore). Resolve every day the user means to a real date yourself and pass them ALL in " +
            "one call. The result has an outcome per date (skipped / already_skipped / not_scheduled / " +
            "past / restored / was_not_skipped / invalid) and next_fires: tell the user exactly which " +
            "dates were cancelled, which were NOT and why, and the real next fire. Never use " +
            "rec_end_date or delete for this.",
        parameters = Schema.obj(
            properties = mapOf(
                "task_id" to Schema.str("The reminder's id (from query_tasks)."),
                "skip" to Schema.arr(
                    "Days/times to cancel: 'YYYY-MM-DD' = the whole day; 'YYYY-MM-DD HH:MM' = only that one time; " +
                        "'YYYY-MM-DD..YYYY-MM-DD' = every scheduled day in that range.",
                    Schema.str("date, date+time, or date range"),
                ),
                "restore" to Schema.arr(
                    "Cancelled days/times to bring back, same formats as skip (no ranges).",
                    Schema.str("date or date+time"),
                ),
                "restore_all" to Schema.bool("Bring back every cancelled day still ahead."),
            ),
            required = listOf("task_id"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val id = args.strOrNull("task_id") ?: return ToolJson.error("'task_id' is required.")
        val add = args.stringListOrNull("skip").orEmpty()
        val restore = args.stringListOrNull("restore").orEmpty()
        val restoreAll = args.optBoolean("restore_all", false)
        if (add.isEmpty() && restore.isEmpty() && !restoreAll) {
            return ToolJson.error("Nothing was changed: pass 'skip' and/or 'restore' dates (or restore_all).")
        }
        return runCatching {
            runBlocking {
                val before = taskRepo.getById(id) ?: return@runBlocking ToolJson.error("No reminder with that id.")
                val zoneNow = zone()
                val now = ZonedDateTime.now(zoneNow)
                val lastDoneAt = completionRepo.getLastByAction(id, CompletionAction.DONE)?.completedAt
                    ?.let { Instant.ofEpochMilli(it).atZone(zoneNow) }
                val plan = SkipPlanner.plan(before, add, restore, restoreAll, zoneNow, now, lastDoneAt)
                plan.error?.let { return@runBlocking ToolJson.error(it) }

                val updated = plan.updated
                if (updated != null) {
                    taskRepo.update(updated) // the repo's schedule hook recomputes next_fire_at + re-arms
                    actionLog.record(
                        AgentAction(
                            id = UUID.randomUUID().toString(),
                            kind = ActionKind.EDIT,
                            taskId = id,
                            title = updated.title,
                            summary = ReminderSummary.of(updated, now.toLocalDate()),
                            high = ReminderSummary.isHighStakes(updated),
                            reverse = { taskRepo.upsert(before) }, // brings the old skip set back
                        ),
                    )
                }
                val results = JSONArray()
                plan.outcomes.forEach { o ->
                    results.put(
                        JSONObject()
                            .put("input", o.input)
                            .put("status", o.status.name.lowercase())
                            .put("day", o.label ?: JSONObject.NULL)
                            .put("occurrences", JSONArray(o.occurrences))
                            .put("note", o.note ?: JSONObject.NULL),
                    )
                }
                ToolJson.data(
                    JSONObject()
                        .put("ok", true)
                        .put("changed", updated != null)
                        .put("id", id)
                        .put("title", before.title)
                        .put("results", results)
                        .put("skipped_ahead", JSONArray(plan.skippedAhead))
                        .put("next_fires", JSONArray(plan.nextFires))
                        .put("rec_end_date", before.recEndDate ?: JSONObject.NULL)
                        .put("alarm", before.alarmMode)
                        .put("now", FireCheck.describe(now)),
                )
            }
        }.getOrElse { ToolJson.error(it.message ?: "Could not change the skipped dates.") }
    }
}
