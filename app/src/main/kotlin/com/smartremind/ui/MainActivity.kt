package com.smartremind.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.lifecycle.lifecycleScope
import com.smartremind.SmartRemindApplication
import com.smartremind.di.ViewModelFactory
import com.smartremind.ui.detail.TaskDetailScreen
import com.smartremind.ui.detail.TaskDetailViewModel
import com.smartremind.ui.main.ApiKeyPromptDialog
import com.smartremind.ui.main.MainScreen
import com.smartremind.ui.main.MainViewModel
import com.smartremind.ui.meter.MeterReadingsScreen
import com.smartremind.ui.meter.MeterReadingsViewModel
import com.smartremind.ui.review.WeeklyReviewScreen
import com.smartremind.ui.review.WeeklyReviewViewModel
import com.smartremind.ui.settings.SettingsScreen
import com.smartremind.ui.assistant.AssistantScreen
import com.smartremind.ui.assistant.AssistantViewModel
import com.smartremind.ui.completed.CompletedScreen
import com.smartremind.ui.completed.CompletedViewModel
import com.smartremind.ui.lists.ListDetailScreen
import com.smartremind.ui.lists.ListDetailViewModel
import com.smartremind.ui.lists.ListsScreen
import com.smartremind.ui.lists.ListsViewModel
import com.smartremind.ui.settings.SettingsViewModel
import com.smartremind.ui.theme.SmartRemindTheme
import kotlinx.coroutines.launch

/**
 * Extends AppCompatActivity (not ComponentActivity) per D-18: AppCompatDelegate.setApplicationLocales
 * needs it. singleTop + onNewIntent (rather than a separate trampoline receiver/activity) is how a
 * notification tap opens task detail directly, per STEP 6's "no trampolines, Android 12+ compliant".
 * D-27/D-28 route two more notification-tap targets through the same extras: a CONSUMABLE run-out
 * notification's Restock action (EXTRA_OPEN_RESTOCK) and the seeded weekly-review task's own tap
 * (EXTRA_OPEN_WEEKLY_REVIEW).
 */
class MainActivity : AppCompatActivity() {

    private val container get() = (application as SmartRemindApplication).container
    private val factory by lazy { ViewModelFactory(container) }

    private val mainViewModel: MainViewModel by viewModels { factory }
    private val taskDetailViewModel: TaskDetailViewModel by viewModels { factory }
    private val settingsViewModel: SettingsViewModel by viewModels { factory }
    private val meterReadingsViewModel: MeterReadingsViewModel by viewModels { factory }
    private val weeklyReviewViewModel: WeeklyReviewViewModel by viewModels { factory }
    private val assistantViewModel: AssistantViewModel by viewModels { factory }
    private val completedViewModel: CompletedViewModel by viewModels { factory }
    private val listsViewModel: ListsViewModel by viewModels { factory }
    private val listDetailViewModel: ListDetailViewModel by viewModels { factory }

    private var pendingTaskId by mutableStateOf<String?>(null)
    private var pendingOpenRestock by mutableStateOf(false)
    private var pendingOpenWeeklyReview by mutableStateOf(false)
    private var pendingListId by mutableStateOf<String?>(null)

    // STEP 7: POST_NOTIFICATIONS runtime request (API 33+ only). Registered before STARTED, as required.
    private val notificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { /* graceful either way, D-17 */ }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        readPendingExtras(intent)
        requestNotificationPermissionIfNeeded()
        setContent {
            SmartRemindTheme {
                SmartRemindApp(
                    mainViewModel = mainViewModel,
                    taskDetailViewModel = taskDetailViewModel,
                    settingsViewModel = settingsViewModel,
                    meterReadingsViewModel = meterReadingsViewModel,
                    weeklyReviewViewModel = weeklyReviewViewModel,
                    assistantViewModel = assistantViewModel,
                    completedViewModel = completedViewModel,
                    listsViewModel = listsViewModel,
                    listDetailViewModel = listDetailViewModel,
                    pendingTaskId = pendingTaskId,
                    pendingOpenRestock = pendingOpenRestock,
                    pendingOpenWeeklyReview = pendingOpenWeeklyReview,
                    pendingListId = pendingListId
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        readPendingExtras(intent)
    }

    private fun readPendingExtras(intent: Intent?) {
        pendingTaskId = intent?.getStringExtra(EXTRA_TASK_ID)
        pendingOpenRestock = intent?.getBooleanExtra(EXTRA_OPEN_RESTOCK, false) ?: false
        pendingOpenWeeklyReview = intent?.getBooleanExtra(EXTRA_OPEN_WEEKLY_REVIEW, false) ?: false
        pendingListId = intent?.getStringExtra(EXTRA_OPEN_LIST_ID)
    }

    // CLAUDE.md M3: recompute/re-arm on app open, not just alarm fire/boot/housekeeping.
    override fun onStart() {
        super.onStart()
        lifecycleScope.launch { container.recomputeAndRearm.run() }
    }

    private fun requestNotificationPermissionIfNeeded() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val granted = ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        if (!granted) notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }

    companion object {
        const val EXTRA_TASK_ID = "task_id"
        const val EXTRA_OPEN_RESTOCK = "open_restock"
        const val EXTRA_OPEN_WEEKLY_REVIEW = "open_weekly_review"
        /** Lists feature: a notification of a task with a list opens that list. */
        const val EXTRA_OPEN_LIST_ID = "open_list_id"
    }
}

private sealed interface Screen {
    data object MainList : Screen
    /** [fromList]: opened from that list's "attached to" link — Back returns to the list. */
    data class TaskDetail(
        val taskId: String,
        val openRestock: Boolean = false,
        val fromCompleted: Boolean = false,
        val fromList: String? = null,
    ) : Screen
    data object Settings : Screen
    data object MeterReadings : Screen
    data object WeeklyReview : Screen
    data object Assistant : Screen
    data object Completed : Screen
    /** Lists feature (doc 03). */
    data object Lists : Screen
    /** [backTo] is a [backCode] of the screen that opened it: "lists", "main", "assistant" or "task:<id>". */
    data class ListDetail(val listId: String, val backTo: String = "lists") : Screen
}

/** Where Back goes from each screen. */
private fun backOf(screen: Screen): Screen = when (screen) {
    is Screen.TaskDetail -> when {
        screen.fromCompleted -> Screen.Completed
        screen.fromList != null -> Screen.ListDetail(screen.fromList)
        else -> Screen.MainList
    }
    is Screen.ListDetail -> when {
        screen.backTo == "main" -> Screen.MainList
        screen.backTo == "assistant" -> Screen.Assistant
        screen.backTo.startsWith("task:") -> Screen.TaskDetail(screen.backTo.removePrefix("task:"))
        else -> Screen.Lists
    }
    else -> Screen.MainList
}

@Composable
private fun SmartRemindApp(
    mainViewModel: MainViewModel,
    taskDetailViewModel: TaskDetailViewModel,
    settingsViewModel: SettingsViewModel,
    meterReadingsViewModel: MeterReadingsViewModel,
    weeklyReviewViewModel: WeeklyReviewViewModel,
    assistantViewModel: AssistantViewModel,
    completedViewModel: CompletedViewModel,
    listsViewModel: ListsViewModel,
    listDetailViewModel: ListDetailViewModel,
    pendingTaskId: String? = null,
    pendingOpenRestock: Boolean = false,
    pendingOpenWeeklyReview: Boolean = false,
    pendingListId: String? = null
) {
    var screen by rememberSaveable(stateSaver = ScreenSaver) {
        mutableStateOf(
            when {
                pendingOpenWeeklyReview -> Screen.WeeklyReview
                pendingListId != null -> Screen.ListDetail(pendingListId, backTo = "main")
                pendingTaskId != null -> Screen.TaskDetail(pendingTaskId, pendingOpenRestock)
                else -> Screen.MainList
            }
        )
    }

    // Covers the app-already-running case (singleTop -> onNewIntent): first composition already
    // picked up the initial pending extras above, this reacts to subsequent notification taps.
    LaunchedEffect(pendingTaskId, pendingOpenRestock, pendingOpenWeeklyReview, pendingListId) {
        if (pendingOpenWeeklyReview) {
            screen = Screen.WeeklyReview
        } else if (pendingListId != null) {
            screen = Screen.ListDetail(pendingListId, backTo = "main")
        } else if (pendingTaskId != null) {
            screen = Screen.TaskDetail(pendingTaskId, pendingOpenRestock)
        }
    }

    BackHandler(enabled = screen != Screen.MainList) {
        screen = backOf(screen)
    }

    when (val current = screen) {
        is Screen.MainList -> MainScreen(
            viewModel = mainViewModel,
            onOpenSettings = { screen = Screen.Settings },
            onOpenTask = { taskId -> screen = Screen.TaskDetail(taskId) },
            onOpenMeterReadings = { screen = Screen.MeterReadings },
            onOpenWeeklyReview = { screen = Screen.WeeklyReview },
            onOpenAssistant = { screen = Screen.Assistant },
            onOpenCompleted = { screen = Screen.Completed },
            onOpenLists = { screen = Screen.Lists },
            onOpenList = { listId -> screen = Screen.ListDetail(listId, backTo = "main") }
        )
        is Screen.TaskDetail -> TaskDetailScreen(
            taskId = current.taskId,
            viewModel = taskDetailViewModel,
            onBack = { screen = backOf(current) },
            autoOpenRestock = current.openRestock,
            onOpenList = { listId -> screen = Screen.ListDetail(listId, backTo = "task:" + current.taskId) }
        )
        is Screen.Settings -> SettingsScreen(
            viewModel = settingsViewModel,
            onBack = { screen = Screen.MainList }
        )
        is Screen.MeterReadings -> MeterReadingsScreen(
            viewModel = meterReadingsViewModel,
            onBack = { screen = Screen.MainList }
        )
        is Screen.WeeklyReview -> WeeklyReviewScreen(
            viewModel = weeklyReviewViewModel,
            onBack = { screen = Screen.MainList },
            onOpenTask = { taskId -> screen = Screen.TaskDetail(taskId) }
        )
        is Screen.Assistant -> AssistantScreen(
            viewModel = assistantViewModel,
            onBack = { screen = Screen.MainList },
            onOpenList = { listId -> screen = Screen.ListDetail(listId, backTo = "assistant") }
        )
        is Screen.Completed -> CompletedScreen(
            viewModel = completedViewModel,
            onBack = { screen = Screen.MainList },
            onOpenTask = { taskId -> screen = Screen.TaskDetail(taskId, fromCompleted = true) }
        )
        is Screen.Lists -> ListsScreen(
            viewModel = listsViewModel,
            onBack = { screen = Screen.MainList },
            onOpenList = { listId -> screen = Screen.ListDetail(listId) }
        )
        is Screen.ListDetail -> ListDetailScreen(
            listId = current.listId,
            viewModel = listDetailViewModel,
            onBack = { screen = backOf(current) },
            onOpenTask = { taskId -> screen = Screen.TaskDetail(taskId, fromList = current.listId) }
        )
    }

    // First-run onboarding: prompt for the Gemini API key when none is stored yet.
    val showApiKeyPrompt by mainViewModel.showApiKeyPrompt.collectAsState()
    if (showApiKeyPrompt) {
        ApiKeyPromptDialog(
            onSave = { key -> mainViewModel.saveApiKey(key) },
            onLater = { mainViewModel.dismissApiKeyPrompt() }
        )
    }
}

private val ScreenSaver = androidx.compose.runtime.saveable.Saver<Screen, String>(
    save = { screen ->
        when (screen) {
            is Screen.MainList -> "main"
            is Screen.Settings -> "settings"
            is Screen.MeterReadings -> "meters"
            is Screen.WeeklyReview -> "review"
            is Screen.Assistant -> "assistant"
            is Screen.Completed -> "completed"
            is Screen.Lists -> "lists"
            is Screen.ListDetail -> "list:" + screen.backTo + "|" + screen.listId
            is Screen.TaskDetail -> when {
                screen.openRestock -> "restock:" + screen.taskId
                screen.fromCompleted -> "completedtask:" + screen.taskId
                screen.fromList != null -> "listtask:" + screen.fromList + "|" + screen.taskId
                else -> "task:" + screen.taskId
            }
        }
    },
    restore = { value ->
        when {
            value == "main" -> Screen.MainList
            value == "settings" -> Screen.Settings
            value == "meters" -> Screen.MeterReadings
            value == "review" -> Screen.WeeklyReview
            value == "assistant" -> Screen.Assistant
            value == "completed" -> Screen.Completed
            value == "lists" -> Screen.Lists
            value.startsWith("list:") -> value.removePrefix("list:").split("|", limit = 2)
                .let { p -> if (p.size == 2) Screen.ListDetail(p[1], backTo = p[0]) else Screen.Lists }
            value.startsWith("listtask:") -> value.removePrefix("listtask:").split("|", limit = 2)
                .let { p -> if (p.size == 2) Screen.TaskDetail(p[1], fromList = p[0]) else Screen.MainList }
            value.startsWith("restock:") -> Screen.TaskDetail(value.removePrefix("restock:"), openRestock = true)
            value.startsWith("completedtask:") -> Screen.TaskDetail(value.removePrefix("completedtask:"), fromCompleted = true)
            value.startsWith("task:") -> Screen.TaskDetail(value.removePrefix("task:"))
            else -> Screen.MainList
        }
    }
)
