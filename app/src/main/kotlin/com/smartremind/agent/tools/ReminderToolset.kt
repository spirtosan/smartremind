package com.smartremind.agent.tools

import com.smartremind.agent.AgentActionLog
import com.smartremind.agent.ProfileStore
import com.smartremind.agent.TurnClock
import com.smartremind.data.repo.ChecklistRepository
import com.smartremind.data.repo.CompletionRepository
import com.smartremind.data.repo.MeterRepository
import com.smartremind.data.repo.ReminderRuleRepository
import com.smartremind.data.repo.TagRepository
import com.smartremind.data.repo.TaskRepository
import com.smartremind.data.repo.WindowConversionRepository
import java.time.LocalDate
import java.time.ZoneId

/**
 * Assembles the reminder tool set into a [ToolRegistry] for one agent run. Wired in AppContainer.
 * Every mutating tool records to the shared [actionLog] (undo + smart-confirm); the memory tools
 * (M-E flywheel) write the user's [profileStore]; [UndoTool] reverses through the same log.
 */
object ReminderToolset {
    fun build(
        taskRepo: TaskRepository,
        reminderRuleRepo: ReminderRuleRepository,
        tagRepo: TagRepository,
        completionRepo: CompletionRepository,
        windowConversionRepo: WindowConversionRepository,
        meterRepo: MeterRepository,
        profileStore: ProfileStore,
        actionLog: AgentActionLog,
        /** Lists feature (doc 03). */
        checklistRepo: ChecklistRepository,
        zone: () -> ZoneId = { ZoneId.systemDefault() },
        today: () -> LocalDate = { LocalDate.now(zone()) },
        /** Send time of the current message — shared with AgentEngine, anchors in_minutes. */
        turnClock: TurnClock = TurnClock(),
        /** Whether the phone lets us ring exact alarms right now (Android 12+ "Alarms & reminders"). */
        alarmPermission: () -> Boolean = { true },
    ): ToolRegistry = ToolRegistry(
        listOf(
            // Core CRUD (M-C1)
            CreateReminderTool(taskRepo, reminderRuleRepo, tagRepo, actionLog, zone, turnClock::sentAt, alarmPermission, checklistRepo),
            EditReminderTool(taskRepo, reminderRuleRepo, tagRepo, actionLog, zone, turnClock::sentAt, alarmPermission),
            DeleteReminderTool(taskRepo, actionLog),
            CompleteTool(taskRepo, completionRepo, actionLog, zone),
            SkipTool(taskRepo, completionRepo, actionLog, zone),
            SkipDatesTool(taskRepo, completionRepo, actionLog, zone),
            SnoozeTool(taskRepo, actionLog),
            QueryTasksTool(taskRepo),
            GetTaskTool(taskRepo, completionRepo),
            // Domain (M-C2)
            ConvertWindowToDeadlineTool(windowConversionRepo, actionLog),
            RestockConsumableTool(taskRepo, actionLog, zone),
            RecordMeterTool(meterRepo, actionLog),
            // Memory — the correction->rule flywheel (M-E)
            UpsertRuleTool(profileStore, today),
            RemoveRuleTool(profileStore),
            SetPreferenceTool(profileStore, today),
            // Lists (doc 03): shopping / packing checklists, optionally attached to a reminder
            QueryListsTool(checklistRepo, taskRepo),
            GetListTool(checklistRepo),
            CreateListTool(checklistRepo, taskRepo, actionLog),
            AddListItemsTool(checklistRepo, actionLog),
            CheckListItemsTool(checklistRepo, actionLog),
            EditListItemTool(checklistRepo, actionLog),
            RemoveListItemsTool(checklistRepo, actionLog),
            EditListTool(checklistRepo, taskRepo, actionLog),
            DeleteListTool(checklistRepo, actionLog),
            // Interaction + reversibility
            AskUserTool(),
            UndoTool(actionLog),
        ),
    )
}
