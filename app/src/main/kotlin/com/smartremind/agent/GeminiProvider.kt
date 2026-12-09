package com.smartremind.agent

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The Gemini implementation of [AgentProvider] using generateContent with function calling
 * (ported from SmartBudget). Built on the JDK's [HttpURLConnection] — no third-party HTTP
 * dependency, honoring ShuRemind's "no new dependencies" rule. Blocking — call off the main thread.
 *
 * SmartRemind always uses the strong model (one wrong reminder costs more than any token saving);
 * the [effort] param is honored but "strong" is the only tier the app passes. Model names live
 * here and are trivial to bump in one place.
 */
class GeminiProvider(private val apiKey: String) : AgentProvider {

    companion object {
        private const val ENDPOINT = "https://generativelanguage.googleapis.com/v1beta/models"
        private const val STRONG = "gemini-3.6-flash"
        private const val LITE = "gemini-3.5-flash-lite"
        private const val TAG = "SmartRemind"
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 90_000
        private val RETRYABLE = setOf(429, 500, 502, 503, 504)
        private val BACKOFF_MS = longArrayOf(0L, 1000L, 2500L, 6000L)
    }

    override fun step(system: String, messages: List<AgentMessage>, tools: List<ToolSpec>, effort: String): ProviderReply {
        if (apiKey.isBlank()) throw IOException("No AI key yet. Add your Google Gemini API key in Settings \u2192 AI assistant.")
        val model = if (effort == "strong") STRONG else LITE
        val thinking = if (effort == "strong") "high" else "low"

        val body = JSONObject().apply {
            put("system_instruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            put("contents", buildContents(messages))
            if (tools.isNotEmpty()) {
                put("tools", JSONArray().put(JSONObject().put("functionDeclarations", toolDecls(tools))))
                put("toolConfig", JSONObject().put("functionCallingConfig", JSONObject().put("mode", "AUTO")))
            }
            put(
                "generationConfig",
                // No temperature/topP/topK: ignored since Gemini 3.6 Flash and rejected by upcoming
                // models (Google deprecation notice, Oct 2026). Thinking uses thinkingLevel, never
                // the deprecated thinkingBudget.
                JSONObject()
                    .put("thinkingConfig", JSONObject().put("thinkingLevel", thinking)),
            )
        }

        val t0 = System.currentTimeMillis()
        val raw = post(model, body)
        val elapsedMs = System.currentTimeMillis() - t0
        val reply = parseReply(raw)
        Log.d(TAG, "step model=$model elapsedMs=$elapsedMs prompt=${reply.promptTokens} cached=${reply.cachedTokens} total=${reply.totalTokens}")
        return reply
    }

    // --- request building ----------------------------------------------------

    /** Merge consecutive TOOL turns into a single user content of functionResponse parts. */
    private fun buildContents(messages: List<AgentMessage>): JSONArray {
        val arr = JSONArray()
        var i = 0
        while (i < messages.size) {
            val m = messages[i]
            when (m.role) {
                AgentMessage.Role.USER -> {
                    arr.put(
                        JSONObject().put("role", "user")
                            .put("parts", JSONArray().put(JSONObject().put("text", m.text ?: ""))),
                    )
                    i++
                }
                AgentMessage.Role.ASSISTANT -> {
                    val parts = JSONArray()
                    if (!m.text.isNullOrBlank()) parts.put(JSONObject().put("text", m.text))
                    for (c in m.toolCalls) {
                        val part = JSONObject().put(
                            "functionCall",
                            JSONObject().put("name", c.name).put("args", c.args),
                        )
                        if (!c.thoughtSignature.isNullOrEmpty()) part.put("thoughtSignature", c.thoughtSignature)
                        parts.put(part)
                    }
                    arr.put(JSONObject().put("role", "model").put("parts", parts))
                    i++
                }
                AgentMessage.Role.TOOL -> {
                    val parts = JSONArray()
                    while (i < messages.size && messages[i].role == AgentMessage.Role.TOOL) {
                        val t = messages[i]
                        parts.put(
                            JSONObject().put(
                                "functionResponse",
                                JSONObject()
                                    .put("name", t.toolName ?: "tool")
                                    .put("response", asObject(t.text)),
                            ),
                        )
                        i++
                    }
                    arr.put(JSONObject().put("role", "user").put("parts", parts))
                }
            }
        }
        return arr
    }

    private fun toolDecls(tools: List<ToolSpec>): JSONArray {
        val arr = JSONArray()
        for (t in tools) {
            arr.put(
                JSONObject()
                    .put("name", t.name)
                    .put("description", t.description)
                    .put("parameters", t.parameters),
            )
        }
        return arr
    }

    private fun asObject(json: String?): JSONObject =
        runCatching { JSONObject(json ?: "{}") }.getOrElse { JSONObject().put("result", json ?: "") }

    // --- response parsing ----------------------------------------------------

    private fun parseReply(raw: String): ProviderReply {
        val root = JSONObject(raw)
        val cand = root.optJSONArray("candidates")?.optJSONObject(0)
        val parts = cand?.optJSONObject("content")?.optJSONArray("parts")
        val text = StringBuilder()
        val calls = ArrayList<ToolCall>()
        if (parts != null) {
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                p.optString("text").takeIf { it.isNotBlank() }?.let { text.append(it) }
                p.optJSONObject("functionCall")?.let { fc ->
                    calls.add(
                        ToolCall(
                            id = "call_${calls.size}",
                            name = fc.optString("name"),
                            args = fc.optJSONObject("args") ?: JSONObject(),
                            thoughtSignature = p.optString("thoughtSignature").ifBlank { null },
                        ),
                    )
                }
            }
        }
        val usage = root.optJSONObject("usageMetadata")
        return ProviderReply(
            text = text.toString().ifBlank { null },
            toolCalls = calls,
            promptTokens = usage?.optInt("promptTokenCount", 0) ?: 0,
            totalTokens = usage?.optInt("totalTokenCount", 0) ?: 0,
            cachedTokens = usage?.optInt("cachedContentTokenCount", 0) ?: 0,
        )
    }

    // --- HTTP with retry (HttpURLConnection) ---------------------------------

    private fun post(model: String, body: JSONObject): String {
        val url = URL("$ENDPOINT/$model:generateContent?key=$apiKey")
        val payload = body.toString().toByteArray(Charsets.UTF_8)
        var last: Exception? = null
        var lastDetail = ""
        var lastCode = 0
        var retries = 0
        Log.d(TAG, "post model=$model payloadBytes=${payload.size}")
        for (attempt in BACKOFF_MS.indices) {
            if (BACKOFF_MS[attempt] > 0) runCatching { Thread.sleep(BACKOFF_MS[attempt]) }
            var conn: HttpURLConnection? = null
            val callStart = System.currentTimeMillis()
            try {
                conn = (url.openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = CONNECT_TIMEOUT_MS
                    readTimeout = READ_TIMEOUT_MS
                    doOutput = true
                    setRequestProperty("Content-Type", "application/json; charset=utf-8")
                }
                conn.outputStream.use { it.write(payload) }
                val code = conn.responseCode
                val callMs = System.currentTimeMillis() - callStart
                if (code in 200..299) {
                    Log.d(TAG, "post ok model=$model attempt=$attempt callMs=$callMs retries=$retries status=$code")
                    return conn.inputStream.bufferedReader().use { it.readText() }
                }
                val err = (conn.errorStream ?: conn.inputStream)?.bufferedReader()?.use { it.readText() }.orEmpty()
                lastDetail = "HTTP $code on $model: ${err.take(800)}"
                if (code !in RETRYABLE) {
                    Log.w(TAG, "post fail model=$model attempt=$attempt callMs=$callMs status=$code (non-retryable)")
                    Log.w(TAG, lastDetail)
                    throw IOException("AI error $code: ${err.take(300)}")
                }
                lastCode = code
                last = IOException("AI busy $code")
                retries++
                Log.d(TAG, "agent retry on $code attempt=$attempt callMs=$callMs retries=$retries")
            } catch (e: IOException) {
                val callMs = System.currentTimeMillis() - callStart
                last = e
                if (lastDetail.isEmpty()) lastDetail = "network on $model: ${e.message}"
                Log.d(TAG, "post exception model=$model attempt=$attempt callMs=$callMs err=${e.javaClass.simpleName}: ${e.message}")
            } finally {
                conn?.disconnect()
            }
        }
        Log.w(TAG, "gave up after ${BACKOFF_MS.size} tries. $lastDetail", last)
        val hint = when {
            lastCode > 0 -> " (HTTP $lastCode)"
            last != null -> " (${last.javaClass.simpleName})"
            else -> " (no network response)"
        }
        throw IOException("The assistant was busy or slow$hint — please try again.", last)
    }
}
