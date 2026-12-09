package com.smartremind.system

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import com.smartremind.ui.MainActivity

/**
 * D-07/D-08: exactly one AlarmManager alarm armed at a time, at the globally nearest pending fire
 * instant. Section-E branch (lifted from fshu, per D-17): exact alarms are opt-in and only actually
 * used when the OS also currently permits them; otherwise falls back to inexact-but-idle-tolerant.
 * D-42: an alarm-mode occurrence fire instead always arms via setAlarmClock() — always exact,
 * shows the status-bar alarm icon (tapping it opens MainActivity via [showIntent]). On Android 12+
 * it still needs the OS exact-alarm access; without it we fall back rather than crash.
 * 2026-09-26: a second, independent setAlarmClock slot ([armAlarmClock]) always holds the next
 * alarm-mode fire, so an alarm is never queued behind an earlier inexact notification.
 */
class AlarmScheduler(private val context: Context) : AlarmArmer {

    private val alarmManager: AlarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager

    // canUseExactAlarms() below performs the real canScheduleExactAlarms()/opt-in guard; suppressed
    // because lint can't see through the helper method call to recognize it as an equivalent check.
    @SuppressLint("MissingPermission")
    override fun arm(atEpochMillis: Long, exactAlarmsOptedIn: Boolean, isAlarm: Boolean) {
        cancel()
        val pendingIntent = alarmPendingIntent()
        // On Android 12+ setAlarmClock()/setExact*() throw SecurityException without the exact-alarm
        // special access. Never let that crash the re-arm pass (it would leave NOTHING armed): fall
        // back to the inexact-but-idle-tolerant alarm instead. The chat card warns the user.
        try {
            if (isAlarm && canRingExactAlarms()) {
                alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(atEpochMillis, showIntent()), pendingIntent)
            } else if (canUseExactAlarms(exactAlarmsOptedIn || isAlarm)) {
                alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atEpochMillis, pendingIntent)
            } else {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atEpochMillis, pendingIntent)
            }
        } catch (e: SecurityException) {
            alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, atEpochMillis, pendingIntent)
        }
    }

    override fun cancel() {
        alarmManager.cancel(alarmPendingIntent())
    }

    @SuppressLint("MissingPermission")
    override fun armAlarmClock(atEpochMillis: Long?) {
        val pendingIntent = alarmClockPendingIntent()
        alarmManager.cancel(pendingIntent)
        if (atEpochMillis == null || !canRingExactAlarms()) return
        try {
            alarmManager.setAlarmClock(AlarmManager.AlarmClockInfo(atEpochMillis, showIntent()), pendingIntent)
        } catch (e: SecurityException) {
            // Permission revoked between the check and the call — the main slot still covers it.
        }
    }

    override fun canRingExactAlarms(): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) alarmManager.canScheduleExactAlarms() else true

    private fun canUseExactAlarms(exactAlarmsOptedIn: Boolean): Boolean {
        if (!exactAlarmsOptedIn) return false
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) alarmManager.canScheduleExactAlarms() else true
    }

    private fun alarmPendingIntent(): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java)
        return PendingIntent.getBroadcast(
            context,
            REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    /** Same receiver as the main slot, different request code → an independent PendingIntent. */
    private fun alarmClockPendingIntent(): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java)
        return PendingIntent.getBroadcast(
            context,
            ALARM_CLOCK_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun showIntent(): PendingIntent {
        val intent = Intent(context, MainActivity::class.java)
            .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
        return PendingIntent.getActivity(context, SHOW_REQUEST_CODE, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    private companion object {
        const val REQUEST_CODE = 1001
        const val SHOW_REQUEST_CODE = 1002
        const val ALARM_CLOCK_REQUEST_CODE = 1003
    }
}
