package com.smartremind.agent.tools

import com.smartremind.agent.ActionKind
import com.smartremind.agent.AgentAction
import com.smartremind.agent.AgentActionLog
import com.smartremind.agent.ToolSpec
import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.repo.ChecklistRepository
import com.smartremind.data.repo.CompletionRepository
import com.smartremind.data.repo.ReminderRuleRepository
import com.smartremind.data.repo.TagRepository
import com.smartremind.data.repo.TaskRepository
import com.smartremind.data.repo.toCsv
import com.smartremind.data.repo.toSchedule
import com.smartremind.engine.CompletionAction
import com.smartremind.engine.RecurrenceAnchor
import com.smartremind.engine.RecurrenceFrequency
import com.smartremind.engine.TaskType
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.UUID

/**
 * The core reminder tools (M-C1). Each is a thin wrapper over ShuRemind's existing repositories: it
 * validates args, writes through the repo (which triggers RecomputeAndRearm), and returns a compact
 * JSON result. NO tool computes a fire instant — they only pass schedule *fields*; the engine times
 * everything. The tools bridge the synchronous [Tool] interface to the suspend repos with
 * runBlocking (the agent loop already runs on a background dispatcher).
 *
 * Every mutation is also recorded to the shared [AgentActionLog], which powers "undo that" (M-E) and
 * the smart-confirm card (doc 02 §3). Recording never fails the mutation — the reminder is already
 * saved by the time we log it.
 */

class CreateReminderTool(
    private val taskRepo: TaskRepository,
    private val reminderRuleRepo: ReminderRuleRepository,
    private val tagRepo: TagRepository,
    private val actionLog: AgentActionLog,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    /** When the user sent the current message — the anchor for in_minutes (see TurnClock). */
    private val sentAt: () -> ZonedDateTime = { ZonedDateTime.now() },
    /** Whether the phone currently lets the app ring exact alarms (Android 12+ permission). */
    private val alarmPermission: () -> Boolean = { true },
    /** Lists feature: lets the new reminder carry an existing list (list_id). */
    private val checklistRepo: ChecklistRepository? = null,
) : Tool {
    override val spec = ToolSpec(
        name = "create_reminder",
        description = "Create a new reminder. Pick the right type (one of the 8 in brain.md) and " +
            "fill only that type's fields. For a relative time ('in 20 minutes', 'in 2 hours') pass " +
            "in_minutes and NO due_date/due_time — the app adds it to the moment the user sent the " +
            "message. alarm_mode is REQUIRED: decide it by brain.md's alarm policy. Include " +
            "lead_offsets (ISO-8601 like P1D, PT2H) per brain.md's defaults for the type unless the " +
            "user says otherwise. The result gives fires_at — check it, and tell the user that time " +
            "and whether the alarm is set. ok:false means nothing was saved.",
        parameters = Schema.obj(
            properties = mapOf(
                "type" to Schema.enumStr("The reminder behavior.", TaskType.entries.map { it.name }),
                "title" to Schema.str("Short title, in the user's words."),
                "notes" to Schema.str("Optional extra detail."),
                "impact" to Schema.int("0-3, 'what happens if I skip it' (default 1)."),
                "urgency" to Schema.int("0-3 base urgency (default 1)."),
                "estimated_cost" to Schema.num("Optional cost (currency from settings, default EUR)."),
                "due_date" to Schema.str("EVENT/ANNIVERSARY/DEADLINE date, 'YYYY-MM-DD'."),
                "due_time" to Schema.str("Time 'HH:MM'; omit for all-day."),
                "in_minutes" to Schema.int("EVENT/DEADLINE: fire this many minutes after the user sent the message ('in 1 hour' = 60). Use instead of due_date/due_time for any relative time."),
                "not_before" to Schema.str("'YYYY-MM-DD'; task is silent before this (NAG etc.)."),
                "rec_freq" to Schema.enumStr("RECURRING frequency.", RecurrenceFrequency.entries.map { it.name }),
                "rec_interval" to Schema.int("Every N units (default 1)."),
                "rec_anchor" to Schema.enumStr("CALENDAR (fixed grid) or COMPLETION (since last done).", RecurrenceAnchor.entries.map { it.name }),
                "rec_days_of_week" to Schema.arr("WEEKLY days, e.g. ['MO','WE','FR'].", Schema.str("Day: MO,TU,WE,TH,FR,SA,SU")),
                "rec_day_of_month" to Schema.int("MONTHLY day 1-31 (clamped to month end)."),
                "rec_times_of_day" to Schema.arr("Times, e.g. ['08:00','20:00'] for multi-dose days.", Schema.str("'HH:MM'")),
                "rec_end_date" to Schema.str("Last day the repeat may fire, 'YYYY-MM-DD' (inclusive). SET IT whenever the user bounds the repeat ('this week', 'until Friday', 'for 2 weeks'); omit only for open-ended repeats."),
                "nag_interval_hours" to Schema.num("NAG: repeat every N hours until done."),
                "stock_qty" to Schema.num("CONSUMABLE: current units in stock."),
                "dose_per_intake" to Schema.num("CONSUMABLE: units per intake."),
                "restock_lead_days" to Schema.int("CONSUMABLE: remind this many days before run-out."),
                "meter_name" to Schema.str("Meter task: e.g. 'car'."),
                "meter_interval" to Schema.num("Meter task: e.g. 10000 (km since last done)."),
                "window_hint" to Schema.str("WINDOW: free text, e.g. 'usually Sep-Nov'."),
                "alarm_mode" to Schema.bool("REQUIRED. true = loud exact alarm at the reminder's moment (rings through quiet hours); false = normal notification. Decide by brain.md's alarm policy. Always false for SOMEDAY."),
                "alarm_reason" to Schema.str("A few words on why alarm_mode is on/off, e.g. 'stove - safety', 'birthday - leads suffice'."),
                "tags" to Schema.arr("Context tags without '#', e.g. ['shop','home'].", Schema.str("tag")),
                "lead_offsets" to Schema.arr("Lead reminders as ISO-8601 durations before due, e.g. ['P1D','PT2H'].", Schema.str("ISO-8601 duration")),
                "list_id" to Schema.str("Optional: attach this existing list to the new reminder (e.g. the list the user has open — LIST FOCUS). Its notification then shows and opens the list."),
            ),
            required = listOf("type", "title", "alarm_mode"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val type = args.enumOrNull("type") { TaskType.valueOf(it) }
            ?: return ToolJson.error("Unknown or missing 'type'; must be one of the 8 behaviors.")
        val title = args.strOrNull("title") ?: return ToolJson.error("'title' is required.")
        if (!args.has("alarm_mode") || args.isNull("alarm_mode")) {
            return ToolJson.error("Nothing was saved: 'alarm_mode' is required. Decide it by brain.md's alarm policy (true = loud exact alarm, false = notification) and call again.")
        }
        val zoneNow = zone()
        val sent = sentAt().withZoneSameInstant(zoneNow)
        // Relative time: the app does the arithmetic from the moment the user sent the message.
        val inMinutes = args.intOrNull("in_minutes")
        val relative = when {
            inMinutes == null -> null
            inMinutes <= 0 -> return ToolJson.error("Nothing was saved: in_minutes must be a positive number of minutes.")
            type != TaskType.EVENT && type != TaskType.DEADLINE ->
                return ToolJson.error("Nothing was saved: in_minutes only applies to EVENT or DEADLINE.")
            else -> FireCheck.fromNow(sent, inMinutes.toLong())
        }
        val req = ReminderFactory.NewReminder(
            type = type,
            title = title,
            notes = args.strOrNull("notes"),
            impact = args.intOrNull("impact") ?: 1,
            urgency = args.intOrNull("urgency") ?: 1,
            estimatedCost = args.doubleOrNull("estimated_cost"),
            dueLocalDate = relative?.toLocalDate() ?: args.dateOrNull("due_date"),
            dueLocalTime = relative?.toLocalTime() ?: args.timeOrNull("due_time"),
            notBefore = args.dateOrNull("not_before"),
            recFreq = args.enumOrNull("rec_freq") { RecurrenceFrequency.valueOf(it) },
            recInterval = args.intOrNull("rec_interval") ?: 1,
            recAnchor = args.enumOrNull("rec_anchor") { RecurrenceAnchor.valueOf(it) },
            recDaysOfWeek = args.daysOrEmpty("rec_days_of_week"),
            recDayOfMonth = args.intOrNull("rec_day_of_month"),
            recTimesOfDay = args.timesOrEmpty("rec_times_of_day"),
            recEndDate = args.dateOrNull("rec_end_date"),
            nagIntervalHours = args.doubleOrNull("nag_interval_hours"),
            stockQty = args.doubleOrNull("stock_qty"),
            dosePerIntake = args.doubleOrNull("dose_per_intake"),
            restockLeadDays = args.intOrNull("restock_lead_days"),
            meterName = args.strOrNull("meter_name"),
            meterInterval = args.doubleOrNull("meter_interval"),
            windowHint = args.strOrNull("window_hint"),
            alarmMode = args.optBoolean("alarm_mode", false),
        )
        val id = UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val entity = ReminderFactory.build(req, id, now, LocalDate.now(zoneNow))
        // Ask the real engine when this would fire BEFORE saving: never save a reminder that can't ring.
        val nowZoned = ZonedDateTime.now(zoneNow)
        val fire = FireCheck.check(entity, zoneNow, nowZoned)
        if (fire is FireCheck.Result.Problem) return ToolJson.error(fire.message)
        val leadOffsets = args.stringListOrNull("lead_offsets")
        val tags = args.stringListOrNull("tags")
        return runCatching {
            runBlocking {
                taskRepo.upsert(entity, now)
                if (leadOffsets != null) reminderRuleRepo.setForTask(id, leadOffsets)
                if (!tags.isNullOrEmpty()) {
                    val ids = tags.map { tagRepo.getOrCreate(it).id }.toSet()
                    tagRepo.setTagsForTask(id, ids)
                }
            }
            // Lists feature: attach the requested list (the reminder is already saved; a bad list id
            // never fails it — the result just says the list wasn't attached).
            val listRef = args.strOrNull("list_id")
            val repo = checklistRepo
            val listBefore = if (listRef != null && repo != null) {
                runCatching { runBlocking { if (repo.getWithItems(listRef) != null) repo.linkTask(listRef, id) else null } }.getOrNull()
            } else {
                null
            }
            actionLog.record(
                AgentAction(
                    id = UUID.randomUUID().toString(),
                    kind = ActionKind.CREATE,
                    taskId = id,
                    title = title,
                    summary = ReminderSummary.of(entity),
                    high = ReminderSummary.isHighStakes(entity),
                    reverse = {
                        taskRepo.softDelete(id)
                        if (listBefore != null && repo != null) repo.restore(lists = listBefore)
                    },
                ),
            )
            ToolJson.ok(
                "id" to id, "type" to type.name, "title" to title,
                "list_attached" to (if (listRef == null) null else listBefore != null),
                *fireEcho(entity, fire, nowZoned, alarmPermission()),
            )
        }.getOrElse { ToolJson.error(it.message ?: "Could not save the reminder.") }
    }
}

class EditReminderTool(
    private val taskRepo: TaskRepository,
    private val reminderRuleRepo: ReminderRuleRepository,
    private val tagRepo: TagRepository,
    private val actionLog: AgentActionLog,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
    private val sentAt: () -> ZonedDateTime = { ZonedDateTime.now() },
    private val alarmPermission: () -> Boolean = { true },
) : Tool {
    override val spec = ToolSpec(
        name = "edit_reminder",
        description = "Change fields on an existing reminder by id. Only the fields you pass are " +
            "changed. To change the type or clear a field, delete and recreate instead. For 'N " +
            "minutes later/earlier' use shift_minutes; for 'in N minutes from now' use in_minutes — " +
            "never add minutes yourself. The result gives fires_at and the alarm state: check them " +
            "and tell the user both. ok:false means nothing was changed. To cancel or bring back " +
            "specific days of a repeating reminder use skip_dates, NOT rec_end_date.",
        parameters = Schema.obj(
            properties = mapOf(
                "task_id" to Schema.str("The reminder's id (from query_tasks/get_task)."),
                "title" to Schema.str("New title."),
                "notes" to Schema.str("New notes."),
                "impact" to Schema.int("0-3."),
                "urgency" to Schema.int("0-3."),
                "alarm_mode" to Schema.bool("Ring as a loud alarm (ignored for SOMEDAY). Reconsider it by brain.md's alarm policy when the time changes."),
                "alarm_reason" to Schema.str("A few words on why the alarm is on/off."),
                "due_date" to Schema.str("'YYYY-MM-DD'."),
                "due_time" to Schema.str("'HH:MM'."),
                "in_minutes" to Schema.int("EVENT/DEADLINE: move it to this many minutes after the user sent the message."),
                "shift_minutes" to Schema.int("EVENT/DEADLINE: move the current due time by this many minutes (negative = earlier)."),
                "not_before" to Schema.str("'YYYY-MM-DD'."),
                "window_hint" to Schema.str("WINDOW hint text."),
                "rec_interval" to Schema.int("Every N units."),
                "rec_times_of_day" to Schema.arr("Times ['08:00','20:00'].", Schema.str("'HH:MM'")),
                "rec_days_of_week" to Schema.arr("Days ['MO','WE'].", Schema.str("day")),
                "rec_end_date" to Schema.str("RECURRING: last day it may fire, 'YYYY-MM-DD' (inclusive). Pass an empty string to remove the end date (repeat forever)."),
                "nag_interval_hours" to Schema.num("NAG cadence."),
                "tags" to Schema.arr("Replace tags with these (without '#').", Schema.str("tag")),
                "lead_offsets" to Schema.arr("Replace lead reminders, e.g. ['P1D','PT2H'].", Schema.str("ISO duration")),
            ),
            required = listOf("task_id"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val id = args.strOrNull("task_id") ?: return ToolJson.error("'task_id' is required.")
        return runCatching {
            runBlocking {
                val before: TaskEntity = taskRepo.getById(id) ?: return@runBlocking ToolJson.error("No reminder with that id.")
                val zoneNow = zone()
                var t: TaskEntity = before
                args.strOrNull("title")?.let { t = t.copy(title = it) }
                if (args.has("notes")) t = t.copy(notes = args.strOrNull("notes"))
                args.intOrNull("impact")?.let { t = t.copy(impact = it.coerceIn(0, 3)) }
                args.intOrNull("urgency")?.let { t = t.copy(urgency = it.coerceIn(0, 3)) }
                if (args.has("alarm_mode")) t = t.copy(alarmMode = args.optBoolean("alarm_mode") && t.type != TaskType.SOMEDAY)
                args.dateOrNull("due_date")?.let { t = t.copy(dueLocalDate = it.toString()) }
                args.timeOrNull("due_time")?.let { t = t.copy(dueLocalTime = it.toString()) }
                val timed = t.type == TaskType.EVENT || t.type == TaskType.DEADLINE
                args.intOrNull("in_minutes")?.let { n ->
                    if (!timed || n <= 0) return@runBlocking ToolJson.error("Nothing was changed: in_minutes needs a positive number on an EVENT or DEADLINE.")
                    val at = FireCheck.fromNow(sentAt().withZoneSameInstant(zoneNow), n.toLong())
                    t = t.copy(dueLocalDate = at.toLocalDate().toString(), dueLocalTime = at.toLocalTime().toString())
                }
                args.intOrNull("shift_minutes")?.let { n ->
                    val date = t.dueLocalDate?.let { LocalDate.parse(it) }
                    if (!timed || date == null) return@runBlocking ToolJson.error("Nothing was changed: shift_minutes needs an EVENT or DEADLINE that already has a date.")
                    val at = FireCheck.shift(date, t.dueLocalTime?.let { LocalTime.parse(it) }, n.toLong())
                    t = t.copy(dueLocalDate = at.toLocalDate().toString(), dueLocalTime = at.toLocalTime().toString())
                }
                args.dateOrNull("not_before")?.let { t = t.copy(notBefore = it.toString()) }
                args.strOrNull("window_hint")?.let { t = t.copy(windowHint = it) }
                args.intOrNull("rec_interval")?.let { t = t.copy(recInterval = if (it >= 1) it else 1) }
                if (args.has("rec_times_of_day")) t = t.copy(recTimesOfDay = args.timesOrEmpty("rec_times_of_day").toCsv())
                if (args.has("rec_days_of_week")) t = t.copy(recDaysOfWeek = args.daysOrEmpty("rec_days_of_week").toCsv())
                if (args.has("rec_end_date")) {
                    val raw = args.strOrNull("rec_end_date")
                    t = if (raw.isNullOrBlank()) t.copy(recEndDate = null) else {
                        val end = args.dateOrNull("rec_end_date")
                            ?: return@runBlocking ToolJson.error("Nothing was changed: rec_end_date must be 'YYYY-MM-DD'.")
                        t.copy(recEndDate = end.toString())
                    }
                }
                args.doubleOrNull("nag_interval_hours")?.let { t = t.copy(nagIntervalHours = it) }
                // Never leave a reminder unable to ring: check the edited schedule before saving.
                val nowZoned = ZonedDateTime.now(zoneNow)
                val timeChanged = t.dueLocalDate != before.dueLocalDate || t.dueLocalTime != before.dueLocalTime
                // A new time replaces any pending snooze (otherwise the old snooze would fire first).
                if (timeChanged) t = t.copy(snoozedUntil = null)
                val fire = FireCheck.check(t, zoneNow, nowZoned, rejectPast = timeChanged)
                if (fire is FireCheck.Result.Problem) return@runBlocking ToolJson.error(fire.message)
                taskRepo.update(t)
                args.stringListOrNull("lead_offsets")?.let { reminderRuleRepo.setForTask(id, it) }
                args.stringListOrNull("tags")?.let { names ->
                    val ids = names.map { tagRepo.getOrCreate(it).id }.toSet()
                    tagRepo.setTagsForTask(id, ids)
                }
                actionLog.record(
                    AgentAction(
                        id = UUID.randomUUID().toString(),
                        kind = ActionKind.EDIT,
                        taskId = id,
                        title = t.title,
                        summary = ReminderSummary.of(t),
                        high = ReminderSummary.isHighStakes(t),
                        reverse = { taskRepo.upsert(before) }, // restores the reminder's fields
                    ),
                )
                ToolJson.ok("id" to id, "title" to t.title, *fireEcho(t, fire, nowZoned, alarmPermission()))
            }
        }.getOrElse { ToolJson.error(it.message ?: "Could not edit the reminder.") }
    }
}

class DeleteReminderTool(
    private val taskRepo: TaskRepository,
    private val actionLog: AgentActionLog,
) : Tool {
    override val spec = ToolSpec(
        name = "delete_reminder",
        description = "Delete a reminder by id (soft delete — recoverable). Use for 'cancel/remove that reminder'.",
        parameters = Schema.obj(mapOf("task_id" to Schema.str("The reminder's id.")), required = listOf("task_id")),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val id = args.strOrNull("task_id") ?: return ToolJson.error("'task_id' is required.")
        return runCatching {
            runBlocking {
                val before = taskRepo.getById(id) ?: return@runBlocking ToolJson.error("No reminder with that id.")
                taskRepo.softDelete(id)
                actionLog.record(
                    AgentAction(
                        id = UUID.randomUUID().toString(),
                        kind = ActionKind.DELETE,
                        taskId = id,
                        title = before.title,
                        summary = "Deleted \"${before.title}\"",
                        high = false,
                        reverse = { taskRepo.upsert(before) }, // un-delete: restores the row
                    ),
                )
                ToolJson.ok("id" to id, "deleted" to true)
            }
        }.getOrElse { ToolJson.error(it.message ?: "Could not delete the reminder.") }
    }
}

class CompleteTool(
    private val taskRepo: TaskRepository,
    private val completionRepo: CompletionRepository,
    private val actionLog: AgentActionLog,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) : Tool {
    override val spec = ToolSpec(
        name = "complete",
        description = "Mark a reminder done ('I did it'). One-shot types finish; recurring types advance to the next occurrence.",
        parameters = Schema.obj(mapOf("task_id" to Schema.str("The reminder's id.")), required = listOf("task_id")),
    )

    override fun call(args: JSONObject): ToolOutcome =
        settle(args, CompletionAction.DONE, ActionKind.COMPLETE, taskRepo, completionRepo, actionLog, zone)
}

class SkipTool(
    private val taskRepo: TaskRepository,
    private val completionRepo: CompletionRepository,
    private val actionLog: AgentActionLog,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) : Tool {
    override val spec = ToolSpec(
        name = "skip",
        description = "Skip the reminder's CURRENT/NEXT due occurrence only (not done, but move past it) — " +
            "typically one that is ringing or overdue now. Recurring types advance; one-shot types are marked " +
            "handled. To cancel any specific future day(s) — 'tomorrow', 'next Tuesday', several dates — use " +
            "skip_dates instead. The result gives skipped_occurrence and next_fires: report exactly those.",
        parameters = Schema.obj(mapOf("task_id" to Schema.str("The reminder's id.")), required = listOf("task_id")),
    )

    override fun call(args: JSONObject): ToolOutcome =
        settle(args, CompletionAction.SKIPPED, ActionKind.SKIP, taskRepo, completionRepo, actionLog, zone)
}

class SnoozeTool(
    private val taskRepo: TaskRepository,
    private val actionLog: AgentActionLog,
) : Tool {
    override val spec = ToolSpec(
        name = "snooze",
        description = "Silence a reminder for a while ('remind me later'). Give minutes or hours from now.",
        parameters = Schema.obj(
            properties = mapOf(
                "task_id" to Schema.str("The reminder's id."),
                "minutes" to Schema.int("How many minutes from now to snooze."),
                "hours" to Schema.num("Alternative to minutes."),
            ),
            required = listOf("task_id"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val id = args.strOrNull("task_id") ?: return ToolJson.error("'task_id' is required.")
        val minutes = args.intOrNull("minutes") ?: args.doubleOrNull("hours")?.let { (it * 60).toInt() }
        ?: return ToolJson.error("Give 'minutes' or 'hours' to snooze.")
        if (minutes <= 0) return ToolJson.error("Snooze duration must be positive.")
        val now = System.currentTimeMillis()
        val until = now + minutes * 60_000L
        return runCatching {
            runBlocking {
                val before = taskRepo.getById(id) ?: return@runBlocking ToolJson.error("No reminder with that id.")
                taskRepo.snooze(before, until, now)
                actionLog.record(
                    AgentAction(
                        id = UUID.randomUUID().toString(),
                        kind = ActionKind.SNOOZE,
                        taskId = id,
                        title = before.title,
                        summary = "Snoozed \"${before.title}\" for $minutes min",
                        high = false,
                        reverse = { taskRepo.upsert(before) }, // restores the prior snooze state
                    ),
                )
                ToolJson.ok("id" to id, "snoozed_minutes" to minutes)
            }
        }.getOrElse { ToolJson.error(it.message ?: "Could not snooze the reminder.") }
    }
}

/**
 * Shared Done/Skip body for [CompleteTool]/[SkipTool]. Completions write an append-only history row
 * and advance the schedule, so they are logged for audit but marked not auto-reversible (reverse =
 * null) — undoing a completion cleanly would mean unwinding that history row too.
 */
private fun settle(
    args: JSONObject,
    action: CompletionAction,
    kind: ActionKind,
    taskRepo: TaskRepository,
    completionRepo: CompletionRepository,
    actionLog: AgentActionLog,
    zone: () -> ZoneId,
): ToolOutcome {
    val id = args.strOrNull("task_id") ?: return ToolJson.error("'task_id' is required.")
    return runCatching {
        runBlocking {
            val task = taskRepo.getById(id) ?: return@runBlocking ToolJson.error("No reminder with that id.")
            val zoneNow = zone()
            val acted = task.nextFireAt?.let { java.time.Instant.ofEpochMilli(it).atZone(zoneNow) }
            completionRepo.completeTask(task, action, System.currentTimeMillis(), zoneNow)
            actionLog.record(
                AgentAction(
                    id = UUID.randomUUID().toString(),
                    kind = kind,
                    taskId = id,
                    title = task.title,
                    summary = (if (action == CompletionAction.DONE) "Completed \"" else "Skipped \"") + task.title + "\"",
                    high = false,
                    reverse = null,
                ),
            )
            // Echo the real state after the change so the reply can only state facts.
            val after = taskRepo.getById(id)
            val nowZoned = ZonedDateTime.now(zoneNow)
            val next = after?.takeIf { it.status == com.smartremind.engine.TaskStatus.ACTIVE }?.let { t ->
                val lastDone = completionRepo.getLastByAction(id, CompletionAction.DONE)?.completedAt
                    ?.let { java.time.Instant.ofEpochMilli(it).atZone(zoneNow) }
                runCatching {
                    com.smartremind.engine.OccurrenceEngine.upcoming(
                        t.toSchedule(), zoneNow, nowZoned, java.time.Instant.ofEpochMilli(t.createdAt).atZone(zoneNow), lastDone, limit = 3,
                    )
                }.getOrDefault(emptyList())
            }.orEmpty()
            ToolJson.ok(
                "id" to id, "action" to action.name,
                (if (action == CompletionAction.DONE) "done_occurrence" else "skipped_occurrence") to acted?.let(FireCheck::describe),
                "finished" to (after?.status == com.smartremind.engine.TaskStatus.DONE),
                "next_fires" to JSONArray(next.map(FireCheck::describe)),
                "now" to FireCheck.describe(nowZoned),
            )
        }
    }.getOrElse { ToolJson.error(it.message ?: "Could not update the reminder.") }
}

/**
 * The fire-time echo every create/edit result carries, so the model can verify what it set and
 * tell the user the real time + alarm state (brain.md). Pure pairs; the caller wraps them in JSON.
 */
internal fun fireEcho(t: TaskEntity, fire: FireCheck.Result, now: ZonedDateTime, alarmPermission: Boolean): Array<Pair<String, Any?>> {
    val alarmOn = t.alarmMode && t.type != TaskType.SOMEDAY
    val base = when (fire) {
        is FireCheck.Result.Fires -> arrayOf<Pair<String, Any?>>(
            "fires_at" to FireCheck.describe(fire.at),
            "fires_in_minutes" to FireCheck.minutesUntil(fire.at, now),
        )
        is FireCheck.Result.NoClockFire -> arrayOf<Pair<String, Any?>>("fires_at" to null, "fires_note" to fire.note)
        is FireCheck.Result.Problem -> arrayOf<Pair<String, Any?>>("fires_at" to null, "fires_note" to fire.message)
    }
    val alarm = arrayOf<Pair<String, Any?>>(
        "alarm" to alarmOn,
        "alarm_permission" to (!alarmOn || alarmPermission),
        "now" to FireCheck.describe(now),
    )
    return base + alarm
}

// --- org.json parsing helpers (used only at runtime; org.json is unavailable in JVM unit tests) ---

private val DAY_ABBR: Map<String, DayOfWeek> = mapOf(
    "MO" to DayOfWeek.MONDAY, "TU" to DayOfWeek.TUESDAY, "WE" to DayOfWeek.WEDNESDAY,
    "TH" to DayOfWeek.THURSDAY, "FR" to DayOfWeek.FRIDAY, "SA" to DayOfWeek.SATURDAY, "SU" to DayOfWeek.SUNDAY,
)

internal fun JSONObject.strOrNull(key: String): String? =
    if (has(key) && !isNull(key)) optString(key).ifBlank { null } else null

internal fun JSONObject.intOrNull(key: String): Int? =
    if (has(key) && !isNull(key)) optInt(key) else null

internal fun JSONObject.doubleOrNull(key: String): Double? =
    if (has(key) && !isNull(key)) optDouble(key).let { if (it.isNaN()) null else it } else null

internal fun JSONObject.dateOrNull(key: String): LocalDate? =
    strOrNull(key)?.let { runCatching { LocalDate.parse(it) }.getOrNull() }

internal fun JSONObject.timeOrNull(key: String): LocalTime? =
    strOrNull(key)?.let { runCatching { LocalTime.parse(it) }.getOrNull() }

internal fun <T> JSONObject.enumOrNull(key: String, parse: (String) -> T): T? =
    strOrNull(key)?.let { runCatching { parse(it.trim().uppercase()) }.getOrNull() }

internal fun JSONObject.stringListOrNull(key: String): List<String>? {
    if (!has(key) || isNull(key)) return null
    val a: JSONArray = optJSONArray(key) ?: return null
    return (0 until a.length()).mapNotNull { a.optString(it).ifBlank { null } }
}

internal fun JSONObject.daysOrEmpty(key: String): Set<DayOfWeek> =
    (stringListOrNull(key) ?: emptyList()).mapNotNull { DAY_ABBR[it.trim().uppercase()] }.toSet()

internal fun JSONObject.timesOrEmpty(key: String): List<LocalTime> =
    (stringListOrNull(key) ?: emptyList()).mapNotNull { runCatching { LocalTime.parse(it.trim()) }.getOrNull() }
