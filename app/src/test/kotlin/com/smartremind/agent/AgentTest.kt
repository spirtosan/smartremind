package com.smartremind.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Exercises the loop and the engine with a fake provider — no network, no org.json, no Android.
 * (The Gemini JSON wire is verified on device, since org.json is unavailable in JVM unit tests.)
 */
class AgentTest {

    private class FakeBrain : BrainSource {
        override fun brain(name: String) = if (name == "brain.md") "never invent a schedule" else "x"
        override fun profile() = ""
        override fun rules() = ""
    }

    /** Returns a scripted sequence of replies, one per step call. */
    private class ScriptedProvider(private val replies: List<ProviderReply>) : AgentProvider {
        private var calls = 0
        override fun step(system: String, messages: List<AgentMessage>, tools: List<ToolSpec>, effort: String): ProviderReply =
            replies[calls++]
    }

    private class ThrowingProvider : AgentProvider {
        override fun step(system: String, messages: List<AgentMessage>, tools: List<ToolSpec>, effort: String): ProviderReply =
            throw java.io.IOException("network down")
    }

    private fun engine(provider: AgentProvider) =
        AgentEngine(brain = FakeBrain(), providerOverride = provider)

    @Test
    fun `plain text reply becomes an Answer`() {
        val result = engine(ScriptedProvider(listOf(ProviderReply(text = "Set for Friday.", toolCalls = emptyList()))))
            .ask("remind me Friday")
        assertTrue(result is AgentResult.Answer)
        assertEquals("Set for Friday.", (result as AgentResult.Answer).text)
    }

    @Test
    fun `blank reply still completes with a Done fallback`() {
        val result = engine(ScriptedProvider(listOf(ProviderReply(text = null, toolCalls = emptyList()))))
            .ask("ok")
        assertTrue(result is AgentResult.Answer)
        assertEquals("Done.", (result as AgentResult.Answer).text)
    }

    @Test
    fun `provider failure surfaces as Failed, never throws`() {
        val result = engine(ThrowingProvider()).ask("anything")
        assertTrue(result is AgentResult.Failed)
        assertTrue((result as AgentResult.Failed).message.isNotBlank())
    }

    @Test
    fun `default effort is strong`() {
        val probe = object : AgentProvider {
            var seen = ""
            override fun step(system: String, messages: List<AgentMessage>, tools: List<ToolSpec>, effort: String): ProviderReply {
                seen = effort
                return ProviderReply(text = "ok", toolCalls = emptyList())
            }
        }
        engine(probe).ask("hi")
        assertEquals("strong", probe.seen)
    }
}
