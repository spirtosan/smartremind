package com.smartremind.system

/** Testable seam over AlarmManager so RecomputeAndRearm can be unit tested with a fake. */
interface AlarmArmer {

    /**
     * Arms exactly one alarm at [atEpochMillis], replacing whatever was previously armed. [isAlarm]
     * (D-42) is true when the globally-nearest instant belongs to an alarm-mode task's occurrence
     * fire — that branch uses setAlarmClock() (exact; needs the OS exact-alarm access on Android 12+) regardless of
     * [exactAlarmsOptedIn], which only governs the normal Section-E exact/inexact choice.
     */
    fun arm(atEpochMillis: Long, exactAlarmsOptedIn: Boolean, isAlarm: Boolean = false)

    fun cancel()

    /**
     * Arms (or, with null, clears) a SECOND, dedicated slot for the next alarm-mode fire via
     * setAlarmClock(), independent of [arm]'s single slot. Without it an alarm could only be armed
     * once every earlier (possibly inexact, battery-saver-delayed) notification had been delivered,
     * so the alarm itself could ring late. Default no-op keeps test fakes source-compatible.
     */
    fun armAlarmClock(atEpochMillis: Long?) {}

    /**
     * Whether the OS currently allows exact alarms (Android 12+: the "Alarms & reminders" special
     * access). When false, setAlarmClock() would throw, so alarm-mode reminders can't ring on time —
     * the assistant and the chat card warn the user. Default true for test fakes.
     */
    fun canRingExactAlarms(): Boolean = true
}
