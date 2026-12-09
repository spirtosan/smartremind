package com.smartremind.data.repo

import com.smartremind.engine.EngineTuning
import com.smartremind.engine.FireSettings
import com.smartremind.engine.TaskType
import kotlinx.coroutines.flow.Flow
import java.time.Duration
import java.time.LocalTime

/**
 * Which AI backend the assistant talks to. Exactly one is active at a time (the app builds only
 * the selected provider per run). Each provider keeps its own API key in settings, so switching
 * back and forth never loses a key that was already entered.
 */
enum class AiProvider { GEMINI, DEEPSEEK }

/**
 * Which language the assistant answers in. AUTO = the language of the user's latest message (the
 * default); the others pin it regardless of what the user writes. [modelName] is how the prompt names it.
 */
enum class AssistantLanguage(val modelName: String?, val endonym: String?) {
    AUTO(null, null),
    ENGLISH("English", "English"),
    BULGARIAN("Bulgarian", "Български"),
    RUSSIAN("Russian", "Русский")
}

/** Settings (DataStore, not Room) per DATA_MODEL.md. D-21: app_language lives in AppCompat, not here — see [LanguageRepository]. */
data class AppSettings(
    val quietHoursStart: LocalTime = EngineTuning.DEFAULT_QUIET_HOURS_START,
    val quietHoursEnd: LocalTime = EngineTuning.DEFAULT_QUIET_HOURS_END,
    val defaultAllDayTime: LocalTime = EngineTuning.DEFAULT_ALL_DAY_TIME,
    val currency: String = "EUR",
    val snoozePresets: List<Duration> = EngineTuning.SNOOZE_PRESETS,
    val defaultReminderOffsets: Map<TaskType, List<String>> = DEFAULT_REMINDER_OFFSETS,
    /** D-24: applied by the notification Snooze action (no duration chooser on the notification itself). */
    val defaultSnoozeDuration: Duration = Duration.ofHours(1),
    /** D-08: exact alarms are opt-in; default false (inexact setAndAllowWhileIdle) is acceptable. */
    val exactAlarmsOptIn: Boolean = false,
    /** Session 3: the assistant's Google Gemini API key, entered by the user (no key is shipped). */
    val geminiApiKey: String = "",
    /** Session 3: true once the first-run "add your key" prompt has been shown, so it appears once. */
    val apiKeyPromptSeen: Boolean = false,
    /** Which AI backend is active. Only this provider's key is used on a run. */
    val aiProvider: AiProvider = AiProvider.GEMINI,
    /** The assistant's DeepSeek API key, entered by the user (no key is shipped). */
    val deepSeekApiKey: String = "",
    /** The assistant's reply language; AUTO = match the user's latest message. */
    val assistantLanguage: AssistantLanguage = AssistantLanguage.AUTO
) {
    companion object {
        /** D-43: EVENT was empty (no default lead reminder) until a зъболекар-shaped EVENT fired only at due. */
        val DEFAULT_REMINDER_OFFSETS: Map<TaskType, List<String>> = mapOf(
            TaskType.EVENT to listOf("P1D", "PT2H"),
            TaskType.ANNIVERSARY to listOf("P14D", "P1D"),
            TaskType.DEADLINE to listOf("P14D", "P7D", "P1D")
        )
    }
}

/** UI/ViewModels talk only to this repo, never DataStore directly (from M2 on). Fakeable for ViewModel unit tests. */
interface SettingsRepository {

    val settings: Flow<AppSettings>

    suspend fun setQuietHours(start: LocalTime, end: LocalTime)

    suspend fun setDefaultAllDayTime(time: LocalTime)

    suspend fun setCurrency(code: String)

    suspend fun setSnoozePresets(presets: List<Duration>)

    suspend fun setDefaultReminderOffsets(type: TaskType, offsets: List<String>)

    suspend fun setDefaultSnoozeDuration(duration: Duration)

    suspend fun setExactAlarmsOptIn(optIn: Boolean)

    /** Session 3: store the user-supplied Gemini API key (empty string clears it). */
    suspend fun setGeminiApiKey(key: String)

    /** Store the user-supplied DeepSeek API key (empty string clears it). */
    suspend fun setDeepSeekApiKey(key: String)

    /** Select which AI backend the assistant uses (exactly one active at a time). */
    suspend fun setAiProvider(provider: AiProvider)

    /** Pin the assistant's reply language, or AUTO to match the user's message. */
    suspend fun setAssistantLanguage(language: AssistantLanguage)

    /** Session 3: mark the first-run key prompt as shown. */
    suspend fun setApiKeyPromptSeen(seen: Boolean)

    /**
     * D-43: one-time correction for installs where EVENT's default_reminder_offsets was persisted as
     * empty (either from the pre-D-43 code default, or a settings import/restore that wrote it back).
     * Only [DataStoreSettingsRepository] can distinguish "never set" from "persisted empty" against
     * real DataStore state, so it does the actual work; default no-op here keeps every fake/in-memory
     * implementation (which has no such stale-persisted-value problem to correct) unaffected.
     */
    suspend fun migrateEventDefaultOffsetsIfNeeded() {}
}

/** Bridges DataStore-backed settings to the engine's Room/Android-free FireSettings. */
fun AppSettings.toFireSettings(): FireSettings =
    FireSettings(quietHoursStart = quietHoursStart, quietHoursEnd = quietHoursEnd, defaultAllDayTime = defaultAllDayTime)
