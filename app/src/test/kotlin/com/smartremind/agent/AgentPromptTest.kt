package com.smartremind.agent

import org.junit.Assert.assertTrue
import org.junit.Test

class AgentPromptTest {

    private class FakeBrain(
        private val files: Map<String, String> = emptyMap(),
        private val profileText: String = "",
        private val rulesText: String = "",
    ) : BrainSource {
        override fun brain(name: String): String = files[name].orEmpty()
        override fun profile(): String = profileText
        override fun rules(): String = rulesText
    }

    private val snapshot = AgentSnapshot(
        nowText = "Thursday, 17 September 2026, 15:00",
        timezone = "Europe/Sofia",
        replyLanguage = "Bulgarian",
    )

    @Test
    fun `includes brain files, snapshot and reply-language directive`() {
        val brain = FakeBrain(
            files = mapOf(
                "INDEX.md" to "INDEX_MARKER protocol",
                "brain.md" to "BRAIN_MARKER never invent a schedule",
            ),
            profileText = "PROFILE_MARKER",
            rulesText = "RULES_MARKER",
        )
        val out = AgentPrompt.system(brain, snapshot)

        assertTrue(out.contains("INDEX_MARKER"))
        assertTrue(out.contains("BRAIN_MARKER"))
        assertTrue(out.contains("PROFILE_MARKER"))
        assertTrue(out.contains("RULES_MARKER"))
        assertTrue(out.contains("Europe/Sofia"))
        assertTrue(out.contains("REPLY LANGUAGE"))
        assertTrue(out.contains("Bulgarian"))
        // The safety spine must be stated in the preamble.
        assertTrue(out.contains("never invent a schedule"))
    }

    @Test
    fun `stable brain prefix comes before the volatile live values (cache-friendly order)`() {
        val brain = FakeBrain(files = mapOf("INDEX.md" to "INDEX_MARKER", "brain.md" to "BRAIN_MARKER"))
        val out = AgentPrompt.system(brain, snapshot)
        val brainIdx = out.indexOf("BRAIN_MARKER")
        val liveIdx = out.indexOf("live values")
        assertTrue(brainIdx in 0 until liveIdx)
    }

    @Test
    fun `missing files degrade to placeholders, never crash`() {
        val out = AgentPrompt.system(FakeBrain(), snapshot)
        assertTrue(out.contains("missing INDEX.md"))
        assertTrue(out.contains("missing brain.md"))
        assertTrue(out.contains("no profile yet"))
        assertTrue(out.contains("no learned rules yet"))
    }
}
