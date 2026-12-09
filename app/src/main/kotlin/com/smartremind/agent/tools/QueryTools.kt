package com.smartremind.agent.tools

import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.repo.CompletionRepository
import com.smartremind.data.repo.TaskRepository
import com.smartremind.data.repo.toSchedule
import com.smartremind.engine.TaskType
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject

/** Read-only tools: list and inspect reminders. Return DATA the model reasons over. */

class QueryTasksTool(private val taskRepo: TaskRepository) : Tool {
    override val spec = com.smartremind.agent.ToolSpec(
        name = "query_tasks",
        description = "List active reminders to answer 'what's on?', 'what's overdue?', etc. " +
            "Optionally filter by type or only overdue ones. Returns a compact list you reason over.",
        parameters = Schema.obj(
            properties = mapOf(
                "type" to Schema.enumStr("Optional: only this behavior.", TaskType.entries.map { it.name }),
                "only_overdue" to Schema.bool("Optional: only reminders whose next fire is in the past."),
                "limit" to Schema.int("Optional cap on how many to return (default 50)."),
            ),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val type = args.enumOrNull("type") { TaskType.valueOf(it) }
        val onlyOverdue = args.optBoolean("only_overdue", false)
        val limit = (args.intOrNull("limit") ?: 50).coerceIn(1, 200)
        val now = System.currentTimeMillis()
        return runCatching {
            val all = runBlocking { taskRepo.observeActive().first() }
            val filtered = all.asSequence()
                .filter { type == null || it.type == type }
                .filter { !onlyOverdue || (it.nextFireAt != null && it.nextFireAt < now) }
                .sortedBy { it.nextFireAt ?: Long.MAX_VALUE }
                .take(limit)
                .toList()
            val arr = JSONArray()
            filtered.forEach { arr.put(taskJson(it)) }
            ToolJson.data(JSONObject().put("ok", true).put("count", filtered.size).put("tasks", arr))
        }.getOrElse { ToolJson.error(it.message ?: "Could not read reminders.") }
    }
}

class GetTaskTool(
    private val taskRepo: TaskRepository,
    private val completionRepo: CompletionRepository,
) : Tool {
    override val spec = com.smartremind.agent.ToolSpec(
        name = "get_task",
        description = "Full detail of one reminder by id, plus its recent completion history (e.g. 'when did I last change the oil?').",
        parameters = Schema.obj(mapOf("task_id" to Schema.str("The reminder's id.")), required = listOf("task_id")),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val id = args.strOrNull("task_id") ?: return ToolJson.error("'task_id' is required.")
        return runCatching {
            runBlocking {
                val task = taskRepo.getById(id) ?: return@runBlocking ToolJson.error("No reminder with that id.")
                val history = JSONArray()
                completionRepo.observeForTask(id).first().takeLast(10).forEach { c ->
                    history.put(
                        JSONObject()
                            .put("occurrence", c.occurrenceLocal)
                            .put("action", c.action.name)
                            .put("completed_at", c.completedAt)
                            .put("meter_value", c.meterValue ?: JSONObject.NULL),
                    )
                }
                val zone = java.time.ZoneId.systemDefault()
                val lastDone = completionRepo.getLastByAction(id, com.smartremind.engine.CompletionAction.DONE)?.completedAt
                    ?.let { java.time.Instant.ofEpochMilli(it).atZone(zone) }
                val next = runCatching {
                    com.smartremind.engine.OccurrenceEngine.upcoming(
                        task.toSchedule(), zone, java.time.ZonedDateTime.now(zone),
                        java.time.Instant.ofEpochMilli(task.createdAt).atZone(zone), lastDone, limit = 5,
                    )
                }.getOrDefault(emptyList())
                ToolJson.data(
                    taskJson(task)
                        .put("next_fires", JSONArray(next.map(FireCheck::describe)))
                        .put("completions", history),
                )
            }
        }.getOrElse { ToolJson.error(it.message ?: "Could not read the reminder.") }
    }
}

/** Compact, model-friendly view of a task. Never invents values; all fields are as stored. */
internal fun taskJson(t: TaskEntity): JSONObject = JSONObject()
    .put("id", t.id)
    .put("title", t.title)
    .put("type", t.type.name)
    .put("status", t.status.name)
    .put("impact", t.impact)
    .put("urgency", t.urgency)
    .put("due_date", t.dueLocalDate ?: JSONObject.NULL)
    .put("due_time", t.dueLocalTime ?: JSONObject.NULL)
    .put("not_before", t.notBefore ?: JSONObject.NULL)
    .put("rec_freq", t.recFreq?.name ?: JSONObject.NULL)
    .put("rec_interval", t.recInterval)
    .put("rec_anchor", t.recAnchor?.name ?: JSONObject.NULL)
    .put("rec_days_of_week", t.recDaysOfWeek ?: JSONObject.NULL)
    .put("rec_times_of_day", t.recTimesOfDay ?: JSONObject.NULL)
    .put("nag_interval_hours", t.nagIntervalHours ?: JSONObject.NULL)
    .put("window_hint", t.windowHint ?: JSONObject.NULL)
    .put("alarm_mode", t.alarmMode)
    .put("next_fire_at", t.nextFireAt ?: JSONObject.NULL)
    .put(
        "next_fire_local",
        t.nextFireAt?.let { FireCheck.describe(java.time.Instant.ofEpochMilli(it).atZone(java.time.ZoneId.systemDefault())) }
            ?: JSONObject.NULL,
    )
    .put("snoozed_until", t.snoozedUntil ?: JSONObject.NULL)
    .put("rec_end_date", t.recEndDate ?: JSONObject.NULL)
    .put(
        "skipped_days",
        com.smartremind.engine.SkipSet.parse(t.skipDates)
            .upcoming(java.time.LocalDate.now())
            .let { entries -> if (entries.isEmpty()) JSONObject.NULL else JSONArray(entries.map { SkipPlanner.describeEntry(it, java.time.ZoneId.systemDefault()) }) },
    )
