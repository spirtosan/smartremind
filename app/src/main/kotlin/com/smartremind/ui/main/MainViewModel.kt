package com.smartremind.ui.main

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.repo.AiProvider
import com.smartremind.data.repo.ChecklistRepository
import com.smartremind.data.repo.CompletionRepository
import com.smartremind.data.repo.MeterRepository
import com.smartremind.data.repo.NextFireAtCalculator
import com.smartremind.data.repo.ReminderRuleRepository
import com.smartremind.data.repo.SettingsRepository
import com.smartremind.data.repo.TagRepository
import com.smartremind.data.repo.TaskRepository
import com.smartremind.engine.CompletionAction
import com.smartremind.engine.FireInstantEngine
import com.smartremind.engine.MeterEngine
import com.smartremind.engine.PriorityEngine
import com.smartremind.engine.TaskStatus
import com.smartremind.engine.TaskType
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.UUID

class MainViewModel(
    private val taskRepository: TaskRepository,
    private val completionRepository: CompletionRepository,
    private val tagRepository: TagRepository,
    private val reminderRuleRepository: ReminderRuleRepository,
    private val settingsRepository: SettingsRepository,
    private val meterRepository: MeterRepository,
    private val checklistRepository: ChecklistRepository,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val nowProvider: () -> Long = System::currentTimeMillis
) : ViewModel() {

    private val selectedTagId = MutableStateFlow<String?>(null)

    private data class Sources(
        val tasks: List<TaskEntity>,
        val tagMap: Map<String, List<com.smartremind.data.entity.TagEntity>>,
        val allTags: List<com.smartremind.data.entity.TagEntity>,
        val snoozePresetsMinutes: List<Long>,
        val selectedTag: String?
    )

    val uiState: StateFlow<MainUiState> = combine(
        taskRepository.observeActive(),
        tagRepository.observeTaskTagMap(),
        tagRepository.observeAll(),
        settingsRepository.settings,
        selectedTagId
    ) { tasks, tagMap, allTags, settings, selectedTag ->
        Sources(tasks, tagMap, allTags, settings.snoozePresets.map { it.toMinutes() }, selectedTag)
    }.combine(meterRepository.observeAll()) { sources, meterReadings ->
        val latestMeterValues = meterReadings.groupBy { it.meterName }
            .mapValues { (_, readings) -> readings.maxBy { it.recordedAt }.value }
        buildUiState(sources.tasks, sources.tagMap, sources.allTags, sources.snoozePresetsMinutes, sources.selectedTag, latestMeterValues)
    }.combine(checklistRepository.observeProgressByTask()) { state, progress ->
        state.withListProgress(progress)
    }.stateIn(viewModelScope, SharingStarted.Eagerly, MainUiState())

    /** Lists feature: a list just created from the capture bar's "With list" switch — the screen opens it. */
    private val _openListRequest = MutableStateFlow<String?>(null)
    val openListRequest: StateFlow<String?> = _openListRequest

    fun consumeOpenListRequest() {
        _openListRequest.value = null
    }

    private val _capture = MutableStateFlow(QuickCaptureState())
    val capture: StateFlow<QuickCaptureState> = _capture

    // First-run onboarding: show the "add your Gemini key" prompt when no key is stored yet and the
    // prompt has not been dismissed. Initial value is false so the dialog never flashes before the
    // real settings load (the default AppSettings would otherwise read as "blank key, not seen").
    val showApiKeyPrompt: StateFlow<Boolean> = settingsRepository.settings
        .map { settings ->
            val activeKeyBlank = when (settings.aiProvider) {
                AiProvider.DEEPSEEK -> settings.deepSeekApiKey.isBlank()
                AiProvider.GEMINI -> settings.geminiApiKey.isBlank()
            }
            activeKeyBlank && !settings.apiKeyPromptSeen
        }
        .stateIn(viewModelScope, SharingStarted.Eagerly, false)

    /** First-run prompt: save the key the user pasted and mark the prompt handled. */
    fun saveApiKey(key: String) = viewModelScope.launch {
        val trimmed = key.trim()
        when (settingsRepository.settings.first().aiProvider) {
            AiProvider.DEEPSEEK -> settingsRepository.setDeepSeekApiKey(trimmed)
            AiProvider.GEMINI -> settingsRepository.setGeminiApiKey(trimmed)
        }
        settingsRepository.setApiKeyPromptSeen(true)
    }

    /** First-run prompt: user chose "Later" — dismiss it (they can add the key in Settings). */
    fun dismissApiKeyPrompt() = viewModelScope.launch {
        settingsRepository.setApiKeyPromptSeen(true)
    }

    private fun buildUiState(
        tasks: List<TaskEntity>,
        tagMap: Map<String, List<com.smartremind.data.entity.TagEntity>>,
        allTags: List<com.smartremind.data.entity.TagEntity>,
        snoozePresetsMinutes: List<Long>,
        selectedTag: String?,
        latestMeterValues: Map<String, Double>
    ): MainUiState {
        val now = nowProvider()
        val nowZdt = Instant.ofEpochMilli(now).atZone(zone)
        val today = nowZdt.toLocalDate()

        // Completed (status DONE) tasks live on the dedicated Completed screen now, not the main
        // list. Recurring tasks never become DONE (they stay ACTIVE and re-arm), so they remain here.
        val active = tasks.filter { it.status != TaskStatus.DONE }
        val visible = if (selectedTag == null) active else active.filter { selectedTag in tagMap[it.id].orEmpty().map { t -> t.id } }

        val overdue = mutableListOf<TaskListItem>()
        val todayList = mutableListOf<TaskListItem>()
        val upcoming = mutableListOf<TaskListItem>()
        val someday = mutableListOf<TaskListItem>()

        for (task in visible) {
            val tags = tagMap[task.id].orEmpty()
            val isSnoozedActive = task.snoozedUntil != null && task.snoozedUntil > now
            val nextFireAt = task.nextFireAt
            // D-27: meter-due (km-since-last-done OR-logic) surfaces in Overdue at read time even
            // when the task's own time-based next_fire_at hasn't arrived yet — no alarm instant is
            // ever created for this (by design, Session 2 note); this is purely a list-placement check.
            val meterDue = isMeterDue(task, latestMeterValues)
            if (task.type == TaskType.SOMEDAY || (nextFireAt == null && !meterDue)) {
                someday += TaskListItem(task, tags, score = null, isSnoozedActive = isSnoozedActive)
                continue
            }
            if (meterDue) {
                val score = PriorityEngine.computeScore(task.impact, task.urgency, daysToDue = -1)
                overdue += TaskListItem(task, tags, score, isSnoozedActive)
                continue
            }
            val dueDate = Instant.ofEpochMilli(nextFireAt!!).atZone(zone).toLocalDate()
            val daysToDue = ChronoUnit.DAYS.between(today, dueDate)
            val score = PriorityEngine.computeScore(task.impact, task.urgency, daysToDue)
            val item = TaskListItem(task, tags, score, isSnoozedActive)
            when {
                nextFireAt <= now -> overdue += item
                dueDate == today -> todayList += item
                else -> upcoming += item
            }
        }

        val byScoreThenDue = compareByDescending<TaskListItem> { it.score ?: -1 }
            .thenBy { it.task.nextFireAt ?: Long.MAX_VALUE }

        return MainUiState(
            overdue = overdue.sortedWith(byScoreThenDue),
            today = todayList.sortedWith(byScoreThenDue),
            upcoming = upcoming.sortedWith(byScoreThenDue),
            someday = someday.sortedBy { it.task.title.lowercase() },
            allTags = allTags,
            selectedTagId = selectedTag,
            snoozePresetsMinutes = snoozePresetsMinutes
        )
    }

    private fun isMeterDue(task: TaskEntity, latestMeterValues: Map<String, Double>): Boolean {
        val meterName = task.meterName ?: return false
        val latest = latestMeterValues[meterName] ?: return false
        val lastDone = task.lastDoneMeter ?: return false
        val interval = task.meterInterval ?: return false
        return MeterEngine.isMeterDue(latest, lastDone, interval)
    }

    fun selectTag(tagId: String?) {
        selectedTagId.value = tagId
    }

    // --- Quick capture (task 3) ---

    fun setCaptureTitle(title: String) = updateCapture { it.copy(title = title) }
    fun setCaptureNotes(notes: String) = updateCapture { it.copy(notes = notes) }
    fun setCaptureExpanded(expanded: Boolean) = updateCapture { it.copy(expanded = expanded) }
    fun setCaptureType(type: TaskType) = updateCapture { it.copy(type = type) }
    fun setCaptureImpact(impact: Int) = updateCapture { it.copy(impact = impact) }
    fun setCaptureUrgency(urgency: Int) = updateCapture { it.copy(urgency = urgency) }
    fun setCaptureTagInput(text: String) = updateCapture { it.copy(tagInput = text) }
    fun setCaptureDueDate(isoDate: String?) = updateCapture { it.copy(dueLocalDate = isoDate) }
    fun setCaptureDueTime(isoTime: String?) = updateCapture { it.copy(dueLocalTime = isoTime) }
    fun setCaptureCost(cost: String) = updateCapture { it.copy(estimatedCost = cost) }
    fun setCaptureAlarmMode(alarmMode: Boolean) = updateCapture { it.copy(alarmMode = alarmMode) }
    fun setCaptureWithList(withList: Boolean) = updateCapture { it.copy(withList = withList) }

    fun addCaptureTag() {
        val name = _capture.value.tagInput.trim()
        if (name.isEmpty()) return
        updateCapture { it.copy(tags = (it.tags + name).distinct(), tagInput = "") }
    }

    fun removeCaptureTag(name: String) = updateCapture { it.copy(tags = it.tags - name) }

    /** D-39 tag picker (M6 part 1.5): toggling an existing tag chip on/off the in-progress capture. */
    fun toggleCaptureTag(name: String) = updateCapture { it.copy(tags = if (name in it.tags) it.tags - name else it.tags + name) }

    private fun updateCapture(block: (QuickCaptureState) -> QuickCaptureState) {
        _capture.value = block(_capture.value)
    }

    fun saveCapture() {
        val state = _capture.value
        if (!state.canSave) return
        viewModelScope.launch {
            val now = nowProvider()
            val nowZdt = Instant.ofEpochMilli(now).atZone(zone)
            val id = UUID.randomUUID().toString()
            var entity = TaskEntity(
                id = id,
                title = state.title.trim(),
                notes = state.notes.trim().ifBlank { null },
                type = state.type,
                status = TaskStatus.ACTIVE,
                impact = state.impact,
                urgency = state.urgency,
                estimatedCost = state.estimatedCost.toDoubleOrNull(),
                dueLocalDate = state.dueLocalDate,
                dueLocalTime = state.dueLocalTime,
                notBefore = null,
                recFreq = null,
                recInterval = 1,
                recAnchor = null,
                recDaysOfWeek = null,
                recDayOfMonth = null,
                recTimesOfDay = null,
                recEndDate = null,
                nagIntervalHours = null,
                stockQty = null,
                dosePerIntake = null,
                restockLeadDays = null,
                stockRecordedAt = null,
                meterName = null,
                meterInterval = null,
                lastDoneMeter = null,
                windowHint = null,
                alarmMode = state.alarmMode,
                snoozedUntil = null,
                nextFireAt = null,
                createdAt = now,
                updatedAt = now,
                deletedAt = null,
                dirty = 1
            )
            entity = entity.copy(nextFireAt = NextFireAtCalculator.compute(entity, zone, nowZdt, lastDoneAt = null))
            taskRepository.upsert(entity, now)
            if (state.tags.isNotEmpty()) {
                val tagIds = state.tags.map { tagRepository.getOrCreate(it).id }.toSet()
                tagRepository.setTagsForTask(id, tagIds)
            }
            // D-43: mirror TaskDetailViewModel's default-offset population so a quick-captured
            // EVENT/ANNIVERSARY/DEADLINE gets its type's lead-time reminders, not zero.
            if (state.type in FireInstantEngine.LEAD_REMINDER_TYPES) {
                val defaultOffsets = settingsRepository.settings.first().defaultReminderOffsets[state.type].orEmpty()
                reminderRuleRepository.setForTask(id, defaultOffsets)
            }
            // Lists feature: "With list" ON -> an empty list named like the task, attached to it, opened next.
            if (state.withList) {
                val list = checklistRepository.createList(entity.title, taskId = id, itemTexts = emptyList(), now = now)
                _openListRequest.value = list.id
            }
            _capture.value = QuickCaptureState()
        }
    }

    // --- List item actions (task 4) ---

    fun onDone(task: TaskEntity) = settle(task, CompletionAction.DONE)

    fun onSkip(task: TaskEntity) = settle(task, CompletionAction.SKIPPED)

    /**
     * Done/Skip happen immediately; the screen then offers a 5-second UNDO (2026-09-26 — an accidental
     * tap on ✓ used to be unrecoverable from the list). [PendingUndo] carries the task exactly as it
     * was plus the completion row the tap wrote, so undo is an exact reversal.
     */
    private fun settle(task: TaskEntity, action: CompletionAction) = viewModelScope.launch {
        val completionId = completionRepository.completeTask(task, action, nowProvider(), zone)
        undoCounter += 1
        _pendingUndo.value = PendingUndo(
            id = undoCounter,
            title = task.title,
            skipped = action == CompletionAction.SKIPPED,
            before = task,
            completionId = completionId,
        )
    }

    private var undoCounter = 0L
    private val _pendingUndo = MutableStateFlow<PendingUndo?>(null)
    val pendingUndo: StateFlow<PendingUndo?> = _pendingUndo

    /** The snackbar's UNDO: put the task back and drop the completion row the tap wrote. */
    fun undo(undo: PendingUndo) = viewModelScope.launch {
        completionRepository.undoCompletion(undo.completionId, undo.before, nowProvider())
        clearUndo(undo)
    }

    /** The snackbar timed out or was replaced — forget it (only if it's still the current one). */
    fun clearUndo(undo: PendingUndo) {
        if (_pendingUndo.value?.id == undo.id) _pendingUndo.value = null
    }

    fun onSnooze(task: TaskEntity, presetMinutes: Long) = viewModelScope.launch {
        val now = nowProvider()
        taskRepository.snooze(task, until = now + presetMinutes * 60_000L, now = now)
    }
}

/** A just-made Done/Skip that the main screen can still reverse for a few seconds. */
data class PendingUndo(
    val id: Long,
    val title: String,
    val skipped: Boolean,
    val before: TaskEntity,
    val completionId: String,
)
