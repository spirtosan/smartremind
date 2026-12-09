package com.smartremind.agent

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** The Lists screens' multi-turn chat: memory across turns + a fresh context note every turn. */
class ChatSessionTest {

    private class FakeBrain : BrainSource {
        override fun brain(name: String) = "x"
        override fun profile() = ""
        override fun rules() = ""
    }

    private class RecordingProvider(private val replies: List<String>) : AgentProvider {
        val systems = mutableListOf<String>()
        val conversations = mutableListOf<List<AgentMessage>>()
        override fun step(system: String, messages: List<AgentMessage>, tools: List<ToolSpec>, effort: String): ProviderReply {
            systems += system
            conversations += messages.toList()
            return ProviderReply(text = replies[conversations.size - 1], toolCalls = emptyList())
        }
    }

    @Test
    fun `second turn sees the first, and each turn carries its own context`() {
        val provider = RecordingProvider(listOf("Added milk.", "Made it 2."))
        val session = ChatSession(AgentEngine(brain = FakeBrain(), providerOverride = provider))

        val r1 = session.send("add milk", context = "LIST FOCUS v1")
        val r2 = session.send("make it 2", context = "LIST FOCUS v2")

        assertEquals("Added milk.", (r1 as AgentResult.Answer).text)
        assertEquals("Made it 2.", (r2 as AgentResult.Answer).text)
        val second = provider.conversations[1]
        assertEquals(3, second.size) // user, assistant, user
        assertTrue(second[0].text!!.endsWith("add milk"))
        assertEquals("Added milk.", second[1].text)
        assertTrue(second[2].text!!.endsWith("make it 2"))
        assertTrue(provider.systems[0].contains("LIST FOCUS v1"))
        assertTrue(provider.systems[1].contains("LIST FOCUS v2"))
        assertTrue(!provider.systems[1].contains("LIST FOCUS v1"))
    }

    @Test
    fun `clear forgets the conversation`() {
        val provider = RecordingProvider(listOf("a", "b"))
        val session = ChatSession(AgentEngine(brain = FakeBrain(), providerOverride = provider))
        session.send("one")
        session.clear()
        session.send("two")
        assertEquals(1, provider.conversations[1].size)
    }
}
