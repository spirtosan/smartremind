package com.smartremind.agent

import java.time.ZonedDateTime
import java.util.concurrent.atomic.AtomicReference

/**
 * The moment the user SENT the message the agent is currently working on. Relative times
 * ("in 20 minutes") are anchored here rather than at the moment a tool happens to run, so a slow
 * model round-trip (Gemini free tier can take minutes) never makes a quick timer ring late.
 *
 * Shared by [AgentEngine] (which sets it at the start of every run) and the reminder tools (which
 * read it). Falls back to the live clock when no run has set it (e.g. in tests).
 */
class TurnClock(private val fallback: () -> ZonedDateTime = { ZonedDateTime.now() }) {
    private val ref = AtomicReference<ZonedDateTime?>(null)

    fun set(sentAt: ZonedDateTime) = ref.set(sentAt)

    fun sentAt(): ZonedDateTime = ref.get() ?: fallback()
}
