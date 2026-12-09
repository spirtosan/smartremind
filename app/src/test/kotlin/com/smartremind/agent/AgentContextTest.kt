package com.smartremind.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AgentContextTest {

    private fun user(t: String) = AgentMessage.user(t)
    private fun assistant(t: String) = AgentMessage.assistant(t)

    @Test
    fun `short transcript is returned unchanged with no summary`() {
        val msgs = listOf(user("hi"), assistant("hello"))
        val trimmed = AgentContext.trim(msgs, priorSummary = null)
        assertNull(trimmed.summary)
        assertEquals(msgs, trimmed.messages)
    }

    @Test
    fun `long transcript keeps only recent turns and folds the rest into a summary`() {
        val msgs = (1..40).map { if (it % 2 == 0) assistant("a$it") else user("u$it") }
        val trimmed = AgentContext.trim(msgs, priorSummary = null)
        assertTrue(trimmed.messages.size < msgs.size)
        assertTrue(trimmed.summary != null && trimmed.summary!!.isNotBlank())
        // The most recent turn survives verbatim.
        assertEquals("a40", trimmed.messages.last().text)
    }

    @Test
    fun `clearing the source list after trim does not empty the returned messages`() {
        // Regression: trim must not alias the caller's list. AssistantViewModel trims its transcript,
        // then clears it to store the kept turns — if trim returned the same instance, the run would
        // go out with an empty conversation (Gemini 400 "contents is not specified").
        val source = mutableListOf(user("remind me to call the dentist"))
        val trimmed = AgentContext.trim(source, priorSummary = null)
        source.clear()
        assertEquals(1, trimmed.messages.size)
        assertEquals("remind me to call the dentist", trimmed.messages.first().text)
    }

    @Test
    fun `tool turns are never counted in the visible transcript`() {
        val msgs = listOf(user("hi"), AgentMessage.tool("call_0", "create_reminder", "{}"), assistant("done"))
        val trimmed = AgentContext.trim(msgs, priorSummary = null)
        // Under budget, returned unchanged (tool turn preserved for the in-flight run).
        assertEquals(msgs, trimmed.messages)
    }
}
