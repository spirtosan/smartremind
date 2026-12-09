package com.smartremind.agent.tools

import org.json.JSONArray
import org.json.JSONObject

/** Tiny builders for the OpenAPI-style JSON schema Gemini function declarations expect (ported from SmartBudget). */
object Schema {
    fun obj(properties: Map<String, JSONObject>, required: List<String> = emptyList()): JSONObject {
        val props = JSONObject()
        properties.forEach { (k, v) -> props.put(k, v) }
        return JSONObject()
            .put("type", "object")
            .put("properties", props)
            .apply { if (required.isNotEmpty()) put("required", JSONArray(required)) }
    }

    fun str(desc: String) = JSONObject().put("type", "string").put("description", desc)
    fun int(desc: String) = JSONObject().put("type", "integer").put("description", desc)
    fun num(desc: String) = JSONObject().put("type", "number").put("description", desc)
    fun bool(desc: String) = JSONObject().put("type", "boolean").put("description", desc)
    fun enumStr(desc: String, values: List<String>) =
        JSONObject().put("type", "string").put("description", desc).put("enum", JSONArray(values))
    fun arr(desc: String, items: JSONObject) =
        JSONObject().put("type", "array").put("description", desc).put("items", items)
}
