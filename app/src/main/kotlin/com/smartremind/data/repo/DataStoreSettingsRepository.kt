package com.smartremind.data.repo

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import com.smartremind.engine.EngineTuning
import com.smartremind.engine.TaskType
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.time.Duration
import java.time.LocalTime

internal class DataStoreSettingsRepository(
    private val dataStore: DataStore<Preferences>,
    private val scheduleChangeNotifier: ScheduleChangeNotifier = ScheduleChangeNotifier.NONE
) : SettingsRepository {

    override val settings: Flow<AppSettings> = dataStore.data.map { prefs ->
        AppSettings(
            quietHoursStart = prefs[QUIET_HOURS_START]?.let(LocalTime::parse) ?: EngineTuning.DEFAULT_QUIET_HOURS_START,
            quietHoursEnd = prefs[QUIET_HOURS_END]?.let(LocalTime::parse) ?: EngineTuning.DEFAULT_QUIET_HOURS_END,
            defaultAllDayTime = prefs[DEFAULT_ALL_DAY_TIME]?.let(LocalTime::parse) ?: EngineTuning.DEFAULT_ALL_DAY_TIME,
            currency = prefs[CURRENCY] ?: "EUR",
            snoozePresets = prefs[SNOOZE_PRESETS]?.let(::parseDurations) ?: EngineTuning.SNOOZE_PRESETS,
            defaultReminderOffsets = AppSettings.DEFAULT_REMINDER_OFFSETS.keys.associateWith { type ->
                prefs[reminderOffsetsKey(type)]?.split(",")?.filter { it.isNotBlank() }
                    ?: AppSettings.DEFAULT_REMINDER_OFFSETS[type].orEmpty()
            },
            defaultSnoozeDuration = prefs[DEFAULT_SNOOZE_DURATION_MINUTES]?.let { Duration.ofMinutes(it.toLong()) }
                ?: AppSettings().defaultSnoozeDuration,
            exactAlarmsOptIn = prefs[EXACT_ALARMS_OPT_IN] ?: false,
            geminiApiKey = prefs[GEMINI_API_KEY] ?: "",
            apiKeyPromptSeen = prefs[API_KEY_PROMPT_SEEN] ?: false,
            deepSeekApiKey = prefs[DEEPSEEK_API_KEY] ?: "",
            aiProvider = prefs[AI_PROVIDER]?.let { runCatching { AiProvider.valueOf(it) }.getOrNull() } ?: AiProvider.GEMINI,
            assistantLanguage = prefs[ASSISTANT_LANGUAGE]?.let { runCatching { AssistantLanguage.valueOf(it) }.getOrNull() }
                ?: AssistantLanguage.AUTO
        )
    }

    override suspend fun setQuietHours(start: LocalTime, end: LocalTime) {
        dataStore.edit { it[QUIET_HOURS_START] = start.toString(); it[QUIET_HOURS_END] = end.toString() }
        scheduleChangeNotifier.onScheduleChanged()
    }

    override suspend fun setDefaultAllDayTime(time: LocalTime) {
        dataStore.edit { it[DEFAULT_ALL_DAY_TIME] = time.toString() }
    }

    override suspend fun setCurrency(code: String) {
        dataStore.edit { it[CURRENCY] = code }
    }

    override suspend fun setSnoozePresets(presets: List<Duration>) {
        dataStore.edit { it[SNOOZE_PRESETS] = presets.joinToString(",") { d -> d.toMinutes().toString() } }
    }

    override suspend fun setDefaultReminderOffsets(type: TaskType, offsets: List<String>) {
        dataStore.edit { it[reminderOffsetsKey(type)] = offsets.joinToString(",") }
    }

    override suspend fun setDefaultSnoozeDuration(duration: Duration) {
        dataStore.edit { it[DEFAULT_SNOOZE_DURATION_MINUTES] = duration.toMinutes().toString() }
    }

    override suspend fun setExactAlarmsOptIn(optIn: Boolean) {
        dataStore.edit { it[EXACT_ALARMS_OPT_IN] = optIn }
        scheduleChangeNotifier.onScheduleChanged()
    }

    override suspend fun setGeminiApiKey(key: String) {
        dataStore.edit { it[GEMINI_API_KEY] = key }
    }

    override suspend fun setDeepSeekApiKey(key: String) {
        dataStore.edit { it[DEEPSEEK_API_KEY] = key }
    }

    override suspend fun setAiProvider(provider: AiProvider) {
        dataStore.edit { it[AI_PROVIDER] = provider.name }
    }

    override suspend fun setAssistantLanguage(language: AssistantLanguage) {
        dataStore.edit { it[ASSISTANT_LANGUAGE] = language.name }
    }

    override suspend fun setApiKeyPromptSeen(seen: Boolean) {
        dataStore.edit { it[API_KEY_PROMPT_SEEN] = seen }
    }

    override suspend fun migrateEventDefaultOffsetsIfNeeded() {
        if (dataStore.data.first()[EVENT_OFFSETS_D43_MIGRATED] == true) {
            return
        }
        val currentEventOffsets = settings.first().defaultReminderOffsets[TaskType.EVENT].orEmpty()
        if (currentEventOffsets.isEmpty()) {
            setDefaultReminderOffsets(TaskType.EVENT, AppSettings.DEFAULT_REMINDER_OFFSETS.getValue(TaskType.EVENT))
        }
        dataStore.edit { it[EVENT_OFFSETS_D43_MIGRATED] = true }
    }

    private companion object {
        val QUIET_HOURS_START = stringPreferencesKey("quiet_hours_start")
        val QUIET_HOURS_END = stringPreferencesKey("quiet_hours_end")
        val DEFAULT_ALL_DAY_TIME = stringPreferencesKey("default_all_day_time")
        val CURRENCY = stringPreferencesKey("currency")
        val SNOOZE_PRESETS = stringPreferencesKey("snooze_presets_minutes")
        val DEFAULT_SNOOZE_DURATION_MINUTES = stringPreferencesKey("default_snooze_duration_minutes")
        val EXACT_ALARMS_OPT_IN = booleanPreferencesKey("exact_alarms_opt_in")
        val EVENT_OFFSETS_D43_MIGRATED = booleanPreferencesKey("event_offsets_d43_migrated")
        val GEMINI_API_KEY = stringPreferencesKey("gemini_api_key")
        val DEEPSEEK_API_KEY = stringPreferencesKey("deepseek_api_key")
        val AI_PROVIDER = stringPreferencesKey("ai_provider")
        val ASSISTANT_LANGUAGE = stringPreferencesKey("assistant_language")
        val API_KEY_PROMPT_SEEN = booleanPreferencesKey("api_key_prompt_seen")

        fun reminderOffsetsKey(type: TaskType) = stringPreferencesKey("default_reminder_offsets_${type.name}")

        fun parseDurations(csv: String): List<Duration> =
            csv.split(",").filter { it.isNotBlank() }.map { Duration.ofMinutes(it.toLong()) }
    }
}
