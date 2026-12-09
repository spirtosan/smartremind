package com.smartremind.agent.tools

import com.smartremind.agent.ActionKind
import com.smartremind.agent.AgentAction
import com.smartremind.agent.AgentActionLog
import com.smartremind.agent.ToolSpec
import com.smartremind.data.entity.MeterReadingEntity
import com.smartremind.data.repo.MeterRepository
import com.smartremind.data.repo.TaskRepository
import com.smartremind.data.repo.WindowConversionRepository
import com.smartremind.data.repo.parseTimesOfDayCsv
import com.smartremind.engine.ConsumableEngine
import com.smartremind.engine.TaskType
import kotlinx.coroutines.runBlocking
import org.json.JSONObject
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID

/**
 * Domain tools (M-C2): the type-specific updates. Like the core tools, each is a thin wrapper over
 * ShuRemind's existing repositories/engine, never computes a fire instant itself, and records to the
 * shared [AgentActionLog] for undo + the confirm card.
 */

/** DEADLINE's standard lead reminders (D-43), used when the caller doesn't supply their own. */
private val DEADLINE_DEFAULT_OFFSETS = listOf("P14D", "P7D", "P1D")

class ConvertWindowToDeadlineTool(
    private val windowConversionRepo: WindowConversionRepository,
    private val actionLog: AgentActionLog,
) : Tool {
    override val spec = ToolSpec(
        name = "convert_window_to_deadline",
        description = "When the user learns a WINDOW reminder's real date, turn it into a DEADLINE. " +
            "Clears the recurring 'check' and sets the deadline; the app reschedules with escalating reminders.",
        parameters = Schema.obj(
            properties = mapOf(
                "task_id" to Schema.str("The WINDOW reminder's id."),
                "due_date" to Schema.str("The learned deadline, 'YYYY-MM-DD'."),
                "due_time" to Schema.str("Optional time 'HH:MM'; omit for all-day."),
                "lead_offsets" to Schema.arr("Optional lead reminders (default P14D,P7D,P1D).", Schema.str("ISO-8601 duration")),
            ),
            required = listOf("task_id", "due_date"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val id = args.strOrNull("task_id") ?: return ToolJson.error("'task_id' is required.")
        val due = args.dateOrNull("due_date") ?: return ToolJson.error("'due_date' (YYYY-MM-DD) is required.")
        val dueTime = args.timeOrNull("due_time")
        val offsets = args.stringListOrNull("lead_offsets") ?: DEADLINE_DEFAULT_OFFSETS
        return runCatching {
            runBlocking {
                val updated = windowConversionRepo.convertWindowToDeadline(id, due, dueTime, offsets)
                    ?: return@runBlocking ToolJson.error("No reminder with that id.")
                actionLog.record(
                    AgentAction(
                        id = UUID.randomUUID().toString(),
                        kind = ActionKind.CONVERT,
                        taskId = id,
                        title = updated.title,
                        summary = ReminderSummary.of(updated),
                        high = true, // a real deadline just appeared — always confirm it
                        reverse = null, // conversion also rewrites the lead rules; not cleanly reversible yet
                    ),
                )
                ToolJson.ok("id" to id, "type" to "DEADLINE", "due_date" to due.toString())
            }
        }.getOrElse { ToolJson.error(it.message ?: "Could not convert the reminder.") }
    }
}

class RestockConsumableTool(
    private val taskRepo: TaskRepository,
    private val actionLog: AgentActionLog,
    private val zone: () -> ZoneId = { ZoneId.systemDefault() },
) : Tool {
    override val spec = ToolSpec(
        name = "restock_consumable",
        description = "Record buying more of a CONSUMABLE ('I bought 30 more pills'). Adds to the " +
            "current remaining stock and re-anchors the run-out date to today; the app reschedules the restock reminder.",
        parameters = Schema.obj(
            properties = mapOf(
                "task_id" to Schema.str("The CONSUMABLE reminder's id."),
                "bought" to Schema.num("How many units were bought."),
            ),
            required = listOf("task_id", "bought"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val id = args.strOrNull("task_id") ?: return ToolJson.error("'task_id' is required.")
        val bought = args.doubleOrNull("bought") ?: return ToolJson.error("'bought' (how many) is required.")
        if (bought <= 0) return ToolJson.error("'bought' must be positive.")
        return runCatching {
            runBlocking {
                val before = taskRepo.getById(id) ?: return@runBlocking ToolJson.error("No reminder with that id.")
                if (before.type != TaskType.CONSUMABLE) return@runBlocking ToolJson.error("That reminder is not a consumable.")
                val today = LocalDate.now(zone())
                val dose = before.dosePerIntake ?: 1.0
                val intakes = before.recTimesOfDay.parseTimesOfDayCsv().size.coerceAtLeast(1)
                val recorded = before.stockRecordedAt?.let(LocalDate::parse) ?: today
                val remaining = before.stockQty?.let {
                    ConsumableEngine.remainingStock(recorded, it, dose, intakes, today)
                } ?: 0.0
                val newStock = remaining + bought
                taskRepo.update(before.copy(stockQty = newStock, stockRecordedAt = today.toString()))
                actionLog.record(
                    AgentAction(
                        id = UUID.randomUUID().toString(),
                        kind = ActionKind.RESTOCK,
                        taskId = id,
                        title = before.title,
                        summary = "Restocked \"${before.title}\" — ${trimNum(newStock)} in stock",
                        high = false,
                        reverse = { taskRepo.upsert(before) }, // restores the prior stock + anchor
                    ),
                )
                ToolJson.ok("id" to id, "new_stock" to newStock)
            }
        }.getOrElse { ToolJson.error(it.message ?: "Could not restock.") }
    }
}

class RecordMeterTool(
    private val meterRepo: MeterRepository,
    private val actionLog: AgentActionLog,
) : Tool {
    override val spec = ToolSpec(
        name = "record_meter",
        description = "Log a new meter reading, e.g. the car's odometer ('car is at 152000 km'). " +
            "Meter-based reminders (like oil changes) use the latest reading to decide when they're due.",
        parameters = Schema.obj(
            properties = mapOf(
                "meter_name" to Schema.str("The meter, e.g. 'car'."),
                "value" to Schema.num("The reading, e.g. 152000."),
            ),
            required = listOf("meter_name", "value"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome {
        val meter = args.strOrNull("meter_name") ?: return ToolJson.error("'meter_name' is required.")
        val value = args.doubleOrNull("value") ?: return ToolJson.error("'value' is required.")
        return runCatching {
            runBlocking {
                meterRepo.record(
                    MeterReadingEntity(
                        id = UUID.randomUUID().toString(),
                        meterName = meter,
                        value = value,
                        recordedAt = System.currentTimeMillis(),
                    ),
                )
            }
            actionLog.record(
                AgentAction(
                    id = UUID.randomUUID().toString(),
                    kind = ActionKind.RECORD_METER,
                    taskId = null,
                    title = meter,
                    summary = "Recorded $meter at ${trimNum(value)}",
                    high = false,
                    reverse = null, // readings are append-only history, like completions
                ),
            )
            ToolJson.ok("meter_name" to meter, "value" to value)
        }.getOrElse { ToolJson.error(it.message ?: "Could not record the reading.") }
    }
}

/** Drop a trailing ".0" so "30.0" reads as "30". */
private fun trimNum(v: Double): String =
    if (v == v.toLong().toDouble()) v.toLong().toString() else v.toString()
