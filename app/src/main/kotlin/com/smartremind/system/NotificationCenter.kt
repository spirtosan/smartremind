package com.smartremind.system

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.smartremind.R
import com.smartremind.data.entity.TaskEntity
import com.smartremind.data.repo.ChecklistOrder
import com.smartremind.data.repo.ChecklistRepository
import com.smartremind.data.repo.ChecklistWithItems
import com.smartremind.data.repo.RECURRING_TYPES
import com.smartremind.data.repo.WeeklyReviewSeedRepository
import com.smartremind.engine.FireInstantEngine.GlobalFire
import com.smartremind.engine.TaskType
import com.smartremind.ui.AlarmRingActivity
import com.smartremind.ui.MainActivity
import com.smartremind.ui.common.formatEpochMillis
import java.time.ZoneId

/**
 * Real STEP 6 implementation of [OccurrenceNotifier] and [OverdueSummaryNotifier], backed by
 * NotificationCompat/NotificationManagerCompat. Both are permission-guarded: on API 33+ without
 * POST_NOTIFICATIONS granted, posting is a silent no-op — the app keeps working, just quieter,
 * per the graceful-degradation philosophy in D-17 (permission onboarding covers asking for it).
 */
class NotificationCenter(
    private val context: Context,
    private val weeklyReviewSeedRepository: WeeklyReviewSeedRepository,
    /** Lists feature: a task with an attached list shows its progress + open items, and a tap opens the list. */
    private val checklistRepository: ChecklistRepository? = null,
    private val zone: ZoneId = ZoneId.systemDefault()
) : OccurrenceNotifier, OverdueSummaryNotifier {

    // hasNotificationPermission() below performs the real check; suppressed because lint can't see
    // through the helper method call to recognize it as an equivalent guard.
    @SuppressLint("MissingPermission")
    override suspend fun postOccurrenceNotification(task: TaskEntity, fire: GlobalFire) {
        if (!hasNotificationPermission()) return
        val list = listFor(task)
        if (fire.isAlarm) {
            postAlarmNotification(task, fire, list)
            return
        }
        val notificationId = occurrenceNotificationId(task.id, fire.occurrenceLocal)
        val channel = if (task.type == TaskType.NAG) NotificationChannels.NAG else NotificationChannels.REMINDERS
        val locale = context.resources.configuration.locales[0]
        // D-28: the seeded weekly-review task's own notification tap opens the review screen, not
        // its (otherwise unremarkable) task detail — recognized by stored task id, not by type/title.
        val isWeeklyReviewTask = weeklyReviewSeedRepository.seededTaskId() == task.id

        val timeText = formatEpochMillis(fire.at.toInstant().toEpochMilli(), zone, locale)
        val builder = NotificationCompat.Builder(context, channel)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(task.title)
            .setContentText(withProgress(timeText, list))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(
                when {
                    isWeeklyReviewTask -> weeklyReviewPendingIntent(notificationId)
                    // Lists feature: the list is what the user needs at this moment (what to pack / buy).
                    list != null -> listPendingIntent(list.list.id, notificationId)
                    else -> taskDetailPendingIntent(task.id, notificationId)
                }
            )
            .addAction(actionCompat(R.string.action_done, NotificationActionReceiver.ACTION_DONE, task.id, fire.occurrenceLocal, notificationId, 0))
        if (list != null) builder.setStyle(NotificationCompat.BigTextStyle().bigText(listBigText(timeText, list)))

        if (task.type in RECURRING_TYPES) {
            builder.addAction(actionCompat(R.string.action_skip, NotificationActionReceiver.ACTION_SKIP, task.id, fire.occurrenceLocal, notificationId, 1))
        }
        builder.addAction(actionCompat(R.string.action_snooze, NotificationActionReceiver.ACTION_SNOOZE, task.id, fire.occurrenceLocal, notificationId, 2))

        // D-26: CONSUMABLE run-out reminders get a Restock action that opens task detail with the
        // restock dialog pre-opened (singleTop/onNewIntent, no trampoline — same pattern as EXTRA_TASK_ID).
        if (task.type == TaskType.CONSUMABLE) {
            builder.addAction(restockActionCompat(task.id, notificationId))
        }

        NotificationManagerCompat.from(context).notify(notificationId, builder.build())
    }

    /**
     * D-42: alarm-mode occurrence fire — dedicated ALARM channel (USAGE_ALARM, insistent looping
     * sound), full-screen intent to [AlarmRingActivity] (which also becomes the tap target so
     * reopening from the shade shows the same ring screen rather than task detail). Auto-silences
     * after [ALARM_AUTO_SILENCE_MILLIS] via a one-shot AlarmManager timer — a sibling mechanism
     * outside the D-07 single-next-alarm slot, analogous to D-32's sibling BackupWorker.
     */
    @SuppressLint("MissingPermission")
    private fun postAlarmNotification(task: TaskEntity, fire: GlobalFire, list: ChecklistWithItems?) {
        val notificationId = occurrenceNotificationId(task.id, fire.occurrenceLocal)
        val locale = context.resources.configuration.locales[0]
        val timeText = formatEpochMillis(fire.at.toInstant().toEpochMilli(), zone, locale)
        val contentText = withProgress(timeText, list)
        val ringIntent = alarmRingPendingIntent(
            task.id, fire.occurrenceLocal, notificationId, task.title, contentText,
            listId = list?.list?.id,
            listText = list?.let { listLines(it) },
        )

        val builder = NotificationCompat.Builder(context, NotificationChannels.ALARM)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(task.title)
            .setContentText(contentText)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(ringIntent)
            .setFullScreenIntent(ringIntent, true)
        if (list != null) builder.setStyle(NotificationCompat.BigTextStyle().bigText(listBigText(timeText, list)))
        val notification = builder.build()
        notification.flags = notification.flags or Notification.FLAG_INSISTENT

        NotificationManagerCompat.from(context).notify(notificationId, notification)
        scheduleAutoSilence(notificationId, task.title, contentText)
    }

    /** D-42: re-posts the same notification id without the alarm channel/insistent flag — stops the looping sound, keeps the notification visible. */
    // hasNotificationPermission() below performs the real check; suppressed for the same reason as
    // postOccurrenceNotification/postOverdueSummary above (lint can't see through the helper call).
    @SuppressLint("MissingPermission")
    fun silenceAlarmNotification(notificationId: Int, title: String, contentText: String) {
        if (!hasNotificationPermission()) return
        val notification = NotificationCompat.Builder(context, NotificationChannels.REMINDERS)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setContentText(contentText)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setOnlyAlertOnce(true)
            .build()
        NotificationManagerCompat.from(context).notify(notificationId, notification)
    }

    private fun scheduleAutoSilence(notificationId: Int, title: String, contentText: String) {
        val alarmManager = ContextCompat.getSystemService(context, AlarmManager::class.java) ?: return
        val pendingIntent = alarmSilencePendingIntent(context, notificationId, title, contentText)
        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, System.currentTimeMillis() + ALARM_AUTO_SILENCE_MILLIS, pendingIntent)
    }

    private fun alarmRingPendingIntent(
        taskId: String,
        occurrenceLocal: String,
        notificationId: Int,
        title: String,
        contentText: String,
        listId: String? = null,
        listText: String? = null,
    ): PendingIntent {
        val intent = Intent(context, AlarmRingActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(AlarmRingActivity.EXTRA_TASK_ID, taskId)
            .putExtra(AlarmRingActivity.EXTRA_OCCURRENCE_LOCAL, occurrenceLocal)
            .putExtra(AlarmRingActivity.EXTRA_NOTIFICATION_ID, notificationId)
            .putExtra(AlarmRingActivity.EXTRA_TITLE, title)
            .putExtra(AlarmRingActivity.EXTRA_CONTENT_TEXT, contentText)
        if (listId != null) {
            intent.putExtra(AlarmRingActivity.EXTRA_LIST_ID, listId)
            intent.putExtra(AlarmRingActivity.EXTRA_LIST_TEXT, listText)
        }
        return PendingIntent.getActivity(context, notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    @SuppressLint("MissingPermission")
    override fun postOverdueSummary(missedCount: Int) {
        if (!hasNotificationPermission()) return
        val title = context.resources.getQuantityString(R.plurals.overdue_summary_title, missedCount, missedCount)
        val contentIntent = PendingIntent.getActivity(
            context,
            overdueSummaryNotificationId(),
            Intent(context, MainActivity::class.java).setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val notification = NotificationCompat.Builder(context, NotificationChannels.OVERDUE_SUMMARY)
            .setSmallIcon(R.drawable.ic_notification)
            .setContentTitle(title)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setAutoCancel(true)
            .setContentIntent(contentIntent)
            .build()
        NotificationManagerCompat.from(context).notify(overdueSummaryNotificationId(), notification)
    }

    private fun taskDetailPendingIntent(taskId: String, notificationId: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(MainActivity.EXTRA_TASK_ID, taskId)
        return PendingIntent.getActivity(context, notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** Lists feature: opens the task's list (MainActivity singleTop, same no-trampoline pattern as task detail). */
    private fun listPendingIntent(listId: String, notificationId: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(MainActivity.EXTRA_OPEN_LIST_ID, listId)
        return PendingIntent.getActivity(context, notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** The task's live list, or null (no list, lists not wired, or any read error — a list never blocks a reminder). */
    private suspend fun listFor(task: TaskEntity): ChecklistWithItems? {
        val repo = checklistRepository ?: return null
        return runCatching { repo.getListForTask(task.id)?.let { repo.getWithItems(it.id) } }.getOrNull()
    }

    /** "Tue 14:30 · ☑ 3/12" */
    private fun withProgress(timeText: String, list: ChecklistWithItems?): String =
        if (list == null) timeText else "$timeText · ☑ ${list.done}/${list.total}"

    /** Open items, one per line, "+N more" at the end; "All checked ✓" when nothing is left. */
    private fun listLines(list: ChecklistWithItems): String {
        if (list.total == 0) return context.getString(R.string.notif_list_empty)
        val preview = ChecklistOrder.preview(list.items)
        if (preview.lines.isEmpty()) return context.getString(R.string.lists_row_all_done)
        val more = if (preview.more > 0) "\n" + context.getString(R.string.notif_list_more, preview.more) else ""
        return preview.lines.joinToString("\n") + more
    }

    private fun listBigText(timeText: String, list: ChecklistWithItems): String =
        withProgress(timeText, list) + "\n" + listLines(list)

    private fun weeklyReviewPendingIntent(notificationId: Int): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(MainActivity.EXTRA_OPEN_WEEKLY_REVIEW, true)
        return PendingIntent.getActivity(context, notificationId, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private fun restockActionCompat(taskId: String, notificationId: Int): NotificationCompat.Action {
        val intent = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
            .putExtra(MainActivity.EXTRA_TASK_ID, taskId)
            .putExtra(MainActivity.EXTRA_OPEN_RESTOCK, true)
        val requestCode = notificationId * 4 + 3
        val pendingIntent = PendingIntent.getActivity(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Action.Builder(R.drawable.ic_notification, context.getString(R.string.detail_restock_action), pendingIntent).build()
    }

    private fun actionCompat(
        titleRes: Int,
        action: String,
        taskId: String,
        occurrenceLocal: String,
        notificationId: Int,
        actionSlot: Int
    ): NotificationCompat.Action {
        val intent = Intent(context, NotificationActionReceiver::class.java)
            .setAction(action)
            .putExtra(NotificationActionReceiver.EXTRA_TASK_ID, taskId)
            .putExtra(NotificationActionReceiver.EXTRA_OCCURRENCE_LOCAL, occurrenceLocal)
        val requestCode = notificationId * 4 + actionSlot
        val pendingIntent = PendingIntent.getBroadcast(context, requestCode, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Action.Builder(R.drawable.ic_notification, context.getString(titleRes), pendingIntent).build()
    }

    private fun hasNotificationPermission(): Boolean {
        if (android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.TIRAMISU) return true
        return ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
    }

    private companion object {
        const val ALARM_AUTO_SILENCE_MILLIS = 5 * 60 * 1000L
    }
}
