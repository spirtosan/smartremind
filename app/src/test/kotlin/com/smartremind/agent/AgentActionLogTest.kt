package com.smartremind.agent

import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The in-memory undo log: run-scoping via mark/since, reversal, and the not-reversible path. */
class AgentActionLogTest {

    private fun action(id: String, reverse: (suspend () -> Unit)?): AgentAction =
        AgentAction(id = id, kind = ActionKind.CREATE, taskId = id, title = id, summary = id, high = false, reverse = reverse)

    @Test
    fun `since returns only the actions recorded after the mark`() {
        val log = AgentActionLog()
        log.record(action("before") {})
        val mark = log.mark()
        log.record(action("a") {})
        log.record(action("b") {})
        assertEquals(listOf("a", "b"), log.since(mark).map { it.title })
    }

    @Test
    fun `undo runs the inverse and flips undone; repeating is a no-op`() = runTest {
        val log = AgentActionLog()
        var reversed = 0
        log.record(action("x") { reversed++ })
        val first = log.undo("x")
        assertTrue(first.ok)
        assertEquals(1, reversed)
        // Second attempt: already undone, does not run the inverse again.
        val second = log.undo("x")
        assertFalse(second.ok)
        assertEquals(1, reversed)
    }

    @Test
    fun `undo with no id reverses the most recent reversible action`() = runTest {
        val log = AgentActionLog()
        val undone = mutableListOf<String>()
        log.record(action("first") { undone += "first" })
        log.record(action("second") { undone += "second" })
        log.undo(null)
        assertEquals(listOf("second"), undone)
    }

    @Test
    fun `a null-inverse action is logged but not reversible`() = runTest {
        val log = AgentActionLog()
        log.record(action("completion", reverse = null))
        assertNull(log.lastReversible())
        val outcome = log.undo("completion")
        assertFalse(outcome.ok)
    }

    @Test
    fun `capacity drops the oldest actions`() {
        val log = AgentActionLog(capacity = 2)
        log.record(action("1") {})
        log.record(action("2") {})
        log.record(action("3") {})
        assertNull(log.findById("1"))
        assertTrue(log.findById("3") != null)
    }
}
