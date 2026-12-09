package com.smartremind.di

import android.content.Context
import android.util.Log
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import com.smartremind.data.AppDatabase
import com.smartremind.data.MIGRATION_2_3
import com.smartremind.data.MIGRATION_3_4
import com.smartremind.data.MIGRATION_4_5
import com.smartremind.data.backup.BackupRepository
import com.smartremind.data.backup.ImportRepository
import com.smartremind.data.backup.RoomBackupRepository
import com.smartremind.data.backup.RoomImportRepository
import com.smartremind.data.repo.AutoBackupScheduling
import com.smartremind.data.repo.AutoBackupSchedulingNotifier
import com.smartremind.data.repo.AiProvider
import com.smartremind.data.repo.BackupFileWriter
import com.smartremind.data.repo.BackupSettingsRepository
import com.smartremind.data.repo.ChecklistRepository
import com.smartremind.data.repo.CompletionRepository
import com.smartremind.data.repo.RoomChecklistRepository
import com.smartremind.data.repo.DataStoreBackupSettingsRepository
import com.smartremind.data.repo.DataStoreDeliveryWatermarkRepository
import com.smartremind.data.repo.DataStoreMeterSeedRepository
import com.smartremind.data.repo.DataStoreSettingsRepository
import com.smartremind.data.repo.DataStoreWeeklyReviewSeedRepository
import com.smartremind.data.repo.DeliveryWatermarkRepository
import com.smartremind.data.repo.LanguageRepository
import com.smartremind.data.repo.MeterRepository
import com.smartremind.data.repo.MeterSeedRepository
import com.smartremind.data.repo.ReminderRuleRepository
import com.smartremind.data.repo.RoomCompletionRepository
import com.smartremind.data.repo.RoomReminderRuleRepository
import com.smartremind.data.repo.RoomTagRepository
import com.smartremind.data.repo.RoomTaskRepository
import com.smartremind.data.repo.RoomTransactionRunner
import com.smartremind.data.repo.RoomWindowConversionRepository
import com.smartremind.data.repo.ScheduleChangeNotifier
import com.smartremind.data.repo.SettingsRepository
import com.smartremind.data.repo.TagRepository
import com.smartremind.data.repo.TaskRepository
import com.smartremind.data.repo.WeeklyReviewSeedRepository
import com.smartremind.data.repo.WindowConversionRepository
import com.smartremind.system.AlarmArmer
import com.smartremind.system.AlarmScheduler
import com.smartremind.system.BackupManager
import com.smartremind.system.BackupWorker
import com.smartremind.system.NotificationCenter
import com.smartremind.system.RecomputeAndRearm
import com.smartremind.BuildConfig
import kotlinx.coroutines.flow.first
import com.smartremind.agent.AgentActionLog
import com.smartremind.agent.AgentEngine
import com.smartremind.agent.TurnClock
import com.smartremind.agent.DeepSeekProvider
import com.smartremind.agent.GeminiProvider
import com.smartremind.agent.BrainFiles
import com.smartremind.agent.tools.ReminderToolset
import androidx.appcompat.app.AppCompatDelegate
import java.time.ZoneId
import java.util.Locale

private val Context.settingsDataStore by preferencesDataStore(name = "settings")

/**
 * Manual DI (no Hilt, D-16): built once in [com.smartremind.SmartRemindApplication] and held for the
 * app's lifetime. ViewModels receive repositories only, never the database or DAOs directly —
 * see [ViewModelFactory].
 */
class AppContainer(context: Context) {

    private val database: AppDatabase = Room.databaseBuilder(
        context.applicationContext,
        AppDatabase::class.java,
        AppDatabase.DATABASE_NAME
    ).addMigrations(MIGRATION_2_3, MIGRATION_3_4, MIGRATION_4_5).build()

    // Repository writes that can change scheduling call back into RecomputeAndRearm via this hook
    // (CLAUDE.md STEP 3: "wire via repository-level hooks, not scattered UI calls"). RecomputeAndRearm
    // itself needs these same repositories, so the hook is a forwarding indirection set up *after*
    // RecomputeAndRearm exists below, breaking the circular construction order.
    private var scheduleChangeHook: ScheduleChangeNotifier = ScheduleChangeNotifier.NONE
    private val scheduleChangeNotifier = ScheduleChangeNotifier { scheduleChangeHook.onScheduleChanged() }

    val taskRepository: TaskRepository = RoomTaskRepository(database.taskDao(), scheduleChangeNotifier)
    val completionRepository: CompletionRepository =
        RoomCompletionRepository(database, database.completionLogDao(), database.taskDao(), scheduleChangeNotifier)
    val meterRepository: MeterRepository = MeterRepository(database.meterReadingDao())
    val tagRepository: TagRepository = RoomTagRepository(database.tagDao(), database.taskTagDao(), RoomTransactionRunner(database))
    val reminderRuleRepository: ReminderRuleRepository =
        RoomReminderRuleRepository(database.reminderRuleDao(), scheduleChangeNotifier)
    val windowConversionRepository: WindowConversionRepository = RoomWindowConversionRepository(
        database, database.taskDao(), database.reminderRuleDao(), scheduleChangeNotifier
    )
    /** Lists feature (doc 03): shopping/packing lists, optionally linked to one reminder. */
    val checklistRepository: ChecklistRepository = RoomChecklistRepository(database.checklistDao())
    val settingsRepository: SettingsRepository =
        DataStoreSettingsRepository(context.applicationContext.settingsDataStore, scheduleChangeNotifier)
    val languageRepository: LanguageRepository = LanguageRepository()
    val deliveryWatermarkRepository: DeliveryWatermarkRepository =
        DataStoreDeliveryWatermarkRepository(context.applicationContext.settingsDataStore)
    val meterSeedRepository: MeterSeedRepository = DataStoreMeterSeedRepository(context.applicationContext.settingsDataStore)
    val weeklyReviewSeedRepository: WeeklyReviewSeedRepository =
        DataStoreWeeklyReviewSeedRepository(context.applicationContext.settingsDataStore)

    // M5 (D-32): a settings write toggles the daily BackupWorker via this hook, mirroring scheduleChangeNotifier above.
    val backupSettingsRepository: BackupSettingsRepository = DataStoreBackupSettingsRepository(
        context.applicationContext.settingsDataStore,
        notifier = AutoBackupSchedulingNotifier { enabled, folderUri ->
            if (AutoBackupScheduling.shouldBeEnqueued(enabled, folderUri)) {
                BackupWorker.enqueue(context.applicationContext)
            } else {
                BackupWorker.cancel(context.applicationContext)
            }
        }
    )
    val backupFileWriter: BackupFileWriter = BackupManager(context.applicationContext)
    val backupRepository: BackupRepository = RoomBackupRepository(
        taskDao = database.taskDao(),
        reminderRuleDao = database.reminderRuleDao(),
        tagDao = database.tagDao(),
        taskTagDao = database.taskTagDao(),
        completionLogDao = database.completionLogDao(),
        meterReadingDao = database.meterReadingDao(),
        settingsRepository = settingsRepository,
        languageRepository = languageRepository,
        meterSeedRepository = meterSeedRepository,
        weeklyReviewSeedRepository = weeklyReviewSeedRepository,
        checklistDao = database.checklistDao()
    )
    val importRepository: ImportRepository = RoomImportRepository(
        transactionRunner = RoomTransactionRunner(database),
        taskDao = database.taskDao(),
        reminderRuleDao = database.reminderRuleDao(),
        tagDao = database.tagDao(),
        taskTagDao = database.taskTagDao(),
        completionLogDao = database.completionLogDao(),
        meterReadingDao = database.meterReadingDao(),
        checklistDao = database.checklistDao(),
        settingsRepository = settingsRepository,
        deliveryWatermarkRepository = deliveryWatermarkRepository,
        meterSeedRepository = meterSeedRepository,
        weeklyReviewSeedRepository = weeklyReviewSeedRepository,
        scheduleChangeNotifier = scheduleChangeNotifier
    )

    private val alarmArmer: AlarmArmer = AlarmScheduler(context.applicationContext)
    val notificationCenter: NotificationCenter =
        NotificationCenter(
            context.applicationContext,
            weeklyReviewSeedRepository = weeklyReviewSeedRepository,
            checklistRepository = checklistRepository
        )

    /** M3 (D-07/D-10/D-23) single entry point — see [RecomputeAndRearm]'s own kdoc for call sites. */
    val recomputeAndRearm: RecomputeAndRearm = RecomputeAndRearm(
        taskRepository = taskRepository,
        completionRepository = completionRepository,
        reminderRuleRepository = reminderRuleRepository,
        settingsRepository = settingsRepository,
        deliveryWatermarkRepository = deliveryWatermarkRepository,
        alarmArmer = alarmArmer,
        overdueSummaryNotifier = notificationCenter
    )

    val brainFiles = BrainFiles(context.applicationContext)

    /** Session-lifetime append-only log of the agent's mutations — powers undo + the confirm card. */
    val agentActionLog = AgentActionLog()

    /** Send time of the message the assistant is handling — shared by the engine and the tools (in_minutes). */
    private val turnClock = TurnClock()

    /** Live check: can the phone ring exact alarms right now? (Android 12+ "Alarms & reminders".) */
    fun canRingExactAlarms(): Boolean = alarmArmer.canRingExactAlarms()

    /**
     * The one assistant over the reminder store (M-D). The active provider (Gemini or DeepSeek) and
     * its API key are the user's own, chosen/entered in Settings (or the first-run prompt) and stored
     * in DataStore — no key ships in the build. Provider + key are read live on each run (this runs on
     * Dispatchers.IO, so the brief blocking read is fine), so a switch takes effect on the next
     * message; the empty Gemini BuildConfig field remains only as an optional dev fallback.
     */
    val agentEngine = AgentEngine(
        brain = brainFiles,
        providerFactory = {
            // Read live each run so a provider/key change in Settings applies to the next message.
            val s = kotlinx.coroutines.runBlocking { settingsRepository.settings.first() }
            when (s.aiProvider) {
                AiProvider.DEEPSEEK -> DeepSeekProvider(s.deepSeekApiKey)
                AiProvider.GEMINI -> GeminiProvider(s.geminiApiKey.ifBlank { BuildConfig.GEMINI_API_KEY })
            }
        },
        toolRegistry = ReminderToolset.build(
            taskRepo = taskRepository,
            reminderRuleRepo = reminderRuleRepository,
            tagRepo = tagRepository,
            completionRepo = completionRepository,
            windowConversionRepo = windowConversionRepository,
            meterRepo = meterRepository,
            profileStore = brainFiles,
            actionLog = agentActionLog,
            checklistRepo = checklistRepository,
            zone = { ZoneId.systemDefault() },
            turnClock = turnClock,
            alarmPermission = { alarmArmer.canRingExactAlarms() },
        ),
        actionLog = agentActionLog,
        replyLanguageProvider = {
            val locales = AppCompatDelegate.getApplicationLocales()
            val loc = if (locales.isEmpty) Locale.getDefault() else locales.get(0) ?: Locale.getDefault()
            loc.getDisplayLanguage(Locale.ENGLISH).ifBlank { "English" }
        },
        forcedReplyLanguageProvider = {
            kotlinx.coroutines.runBlocking { settingsRepository.settings.first() }.assistantLanguage.modelName
        },
        logger = { msg -> Log.d("SmartRemind", msg) },
        turnClock = turnClock,
    )

    init {
        scheduleChangeHook = ScheduleChangeNotifier { recomputeAndRearm.run() }
    }
}
