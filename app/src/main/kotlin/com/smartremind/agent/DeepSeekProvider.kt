package com.smartremind.agent

import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * The DeepSeek implementation of [AgentProvider], using DeepSeek's OpenAI-compatible
 * chat/completions endpoint with function (tool) calling. Built on the JDK's
 * [HttpURLConnection] — no third-party HTTP dependency, honoring SmartRemind's
 * "no new dependencies" rule. Blocking — call off the main thread.
 *
 * Structurally mirrors [GeminiProvider] (same retry/backoff, same SmartRemind logging), but the
 * wire format is OpenAI-shaped: a flat `messages` array with `system`/`user`/`assistant`/`tool`
 * roles, tools declared as `{type:"function", function:{…}}`, and tool results carried back as
 * `role:"tool"` messages keyed by `tool_call_id`.
 *
 * SmartRemind always asks for the strong tier (one wrong reminder costs more than any token
 * saving); [effort] is honored but the app only ever passes "strong". The fast `deepseek-flash`
 * model is used with thinking mode ENABLED at low effort ([THINK_EFFORT]). V4-Flash gained
 * per-request thinking levels (low/high/max) in the DeepSeek API (Aug 2026), so — contrary to the
 * earlier assumption that flash had no thinking knob — it does. Turning it on (even at "low") is what
 * makes the model reliably fire a `create_reminder` tool call for terse asks like "turn off the oven"
 * instead of just replying in chat. The trade is a little latency; bump to "high"/"max" for harder
 * reasoning. `reasoning_content` is round-tripped across tool turns (DeepSeek rejects a tool
 * round-trip that drops it — HTTP 400). Model name + effort live here and are trivial to bump.
 */
class DeepSeekProvider(private val apiKey: String) : AgentProvider {

    companion object {
        private const val ENDPOINT = "https://api.deepseek.com/chat/completions"
        // Model names per the DeepSeek docs (Sep 2026): the fast V4.1-Flash chat model. Bump here.
        private const val STRONG = "deepseek-flash"
        private const val LITE = "deepseek-flash"
        // Thinking effort sent on every request: low | high | max. "low" keeps latency close to
        // non-thinking while making the model reliably commit to tool calls. Bump for deeper reasoning.
        private const val THINK_EFFORT = "low"
        private const val TAG = "SmartRemind"
        private const val CONNECT_TIMEOUT_MS = 20_000
        private const val READ_TIMEOUT_MS = 90_000
        private val RETRYABLE = setOf(429, 500, 502, 503, 504)
        private val BACKOFF_MS = longArrayOf(0L, 1000L, 2500L, 6000L)
    }

    override fun step(system: String, messages: List<AgentMessage>, tools: List<ToolSpec>, effort: String): ProviderReply {
        if (apiKey.isBlank()) throw IOException("No AI key yet. Add your DeepSeek API key in Settings → AI assistant.")
        val model = if (effort == "strong") STRONG else LITE

        val body = JSONObject().apply {
            put("model", model)
            put("messages", buildMessages(system, messages))
            if (tools.isNotEmpty()) {
                put("tools", toolDecls(tools))
                put("tool_choice", "auto")
            }
            put("temperature", 0.2)
            // Enable thinking mode so the model reasons before answering and reliably calls the right
            // tool for terse requests. reasoning_content is resent per-turn by buildMessages().
            put("reasoning_effort", THINK_EFFORT)
            put("thinking", JSONObject().put("type", "enabled"))
        }

        val t0 = System.currentTimeMillis()
        val raw = post(model, body)
        val elapsedMs = System.currentTimeMillis() - t0
        val reply = parseReply(raw)
        Log.d(TAG, "step model=$model elapsedMs=$elapsedMs prompt=${reply.promptTokens} cached=${reply.cachedTokens} total=${reply.totalTokens}")
        return reply
    }

    // --- request building ----------------------------------------------------

    /** Flatten the provider-neutral conversation into OpenAI-shaped messages (system first). */
    private fun buildMessages(system: String, messages: List<AgentMessage>): JSONArray {
        val arr = JSONArray()
        arr.put(JSONObject().put("role", "system").put("content", system))
        for (m in messages) {
            when (m.role) {
                AgentMessage.Role.USER ->
                    arr.put(JSONObject().put("role", "user").put("content", m.text ?: ""))

                AgentMessage.Role.ASSISTANT -> {
                    val msg = JSONObject().put("role", "assistant")
                    // content may be null when the turn is purely tool calls; send "" to be safe.
                    msg.put("content", m.text ?: "")
                    // Resend the thinking trace verbatim: DeepSeek concatenates prior reasoning and
                    // rejects a tool round-trip that drops it (HTTP 400).
                    m.reasoningContent?.takeIf { it.isNotBlank() }?.let { msg.put("reasoning_content", it) }
                    if (m.toolCalls.isNotEmpty()) {
                        val calls = JSONArray()
                        for (c in m.toolCalls) {
                            calls.put(
                                JSONObject()
                                    .put("id", c.id)
                                    .put("type", "function")
                                    .put(
                                        "function",
                                        JSONObject()
                                            .put("name", c.name)
                                            .put("arguments", c.args.toString()),
                                    ),
                            )
                        }
                        msg.put("tool_calls", calls)
                    }
                    arr.put(msg)
                }

                AgentMessage.Role.TOOL ->
                    arr.put(
                        JSONObject()
                            .put("role", "tool")
                            .put("tool_call_id", m.toolCallId ?: m.toolName ?: "tool")
                            .put("content", m.text ?: "{}"),
                    )
            }
        }
        return arr
    }

    private fun toolDecls(tools: List<ToolSpec>): JSONArray {
        val arr = JSONArray()
        for (t in tools) {
            arr.put(
                JSONObject()
                    .put("type", "function")
                    .put(
                        "function",
                        JSONObject()
                            .put("name", t.name)
                            .put("description", t.description)
                            .put("parameters", t.parameters),
                    ),
            )
        }
        return arr
    }

    // --- response parsing ----------------------------------------------------

    private fun parseReply(raw: String): ProviderReply {
        val root = JSONObject(raw)
        val message = root.optJSONArray("choices")?.optJSONObject(0)?.optJSONObject("message")
        val text = message?.optString("content").orEmpty()
        val reasoning = message?.optString("reasoning_content").orEmpty()
        val calls = ArrayList<ToolCall>()
        val toolCalls = message?.optJSONArray("tool_calls")
        if (toolCalls != null) {
            for (i in 0 until toolCalls.length()) {
                val tc = toolCalls.optJSONObject(i) ?: continue
                val fn = tc.optJSONObject("function") ?: continue
                val argsRaw = fn.optString("arguments").ifBlank { "{}" }
                val args = runCatching { JSONObject(argsRaw) }.getOrElse { JSONObject() }
                calls.add(
                    ToolCall(
                        id = tc.optString("id").ifBlank { "call_${calls.size}" },
                        name = fn.optString("name"),
                        args = args,
                        thoughtSignature = null,
                    ),
                )
            }
        }
        val usage = root.optJSONObject("usage")
        return ProviderReply(
            text = text.ifBlank { null },
            toolCalls = calls,
            promptTokens = usage?.optInt("prompt_tokens", 0) ?: 0,
            totalTokens = usage?.optInt("total_tokens", 0) ?: 0,
            cachedTokens = usage?.optInt("prompt_cache_hit_tokens", 0) ?: 0,
            reasoningContent = reasoning.ifBlank { null },
        )
    }

    // --- HTTP with retry (HttpURLConnection) ---------------------------------

    private fun post(model: String, body: JSONObject): String {
        val url = URL(ENDPOINT)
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
                    setRequestProperty("Accept", "application/json")
                    setRequestProperty("Authorization", "Bearer $apiKey")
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
