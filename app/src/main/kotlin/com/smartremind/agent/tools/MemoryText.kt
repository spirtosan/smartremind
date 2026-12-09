package com.smartremind.agent.tools

/**
 * Pure text transforms for the correction→rule flywheel (doc 02 §2 C). Kept Android- and
 * org.json-free so the merge logic is fully unit-tested; the tools ([UpsertRuleTool] etc.) just read
 * the file, call these, and write it back.
 *
 * Learned rules live in `rules.jsonl` (one JSON object per line, append-only with provenance); the
 * standing preferences the user teaches live under a section in `profile.md`.
 */

/** rules.jsonl: `{"id":"…","rule":"…","added":"YYYY-MM-DD"}` per line, upserted by id. */
object RulesJsonl {

    private val ID_FIELD = Regex(""""id"\s*:\s*"((?:\\.|[^"\\])*)"""")

    /** Replace the line whose id matches, or append a new one. Returns the whole file's new text. */
    fun upsert(existing: String, id: String, rule: String, date: String): String {
        val line = encode(id, rule, date)
        val kept = lines(existing).filterNot { idOf(it) == id }
        return (kept + line).joinToString("\n") + "\n"
    }

    /** Drop the line whose id matches. No-op if absent. */
    fun remove(existing: String, id: String): String {
        val kept = lines(existing).filterNot { idOf(it) == id }
        return if (kept.isEmpty()) "" else kept.joinToString("\n") + "\n"
    }

    fun idOf(line: String): String? = ID_FIELD.find(line)?.groupValues?.get(1)

    private fun lines(existing: String): List<String> =
        existing.split("\n").map { it.trim() }.filter { it.isNotEmpty() }

    private fun encode(id: String, rule: String, date: String): String =
        """{"id":"${esc(id)}","rule":"${esc(rule)}","added":"${esc(date)}"}"""

    private fun esc(s: String): String = buildString {
        for (c in s) when (c) {
            '\\' -> append("\\\\")
            '"' -> append("\\\"")
            '\n' -> append("\\n")
            '\r' -> append("\\r")
            '\t' -> append("\\t")
            else -> append(c)
        }
    }
}

/** profile.md: appends standing preferences under a dedicated, clearly-labelled section. */
object ProfileMd {

    const val SECTION = "## Preferences (learned)"

    /**
     * Add a preference bullet under [SECTION] (creating the section if absent). Exact duplicates are
     * ignored so the same correction taught twice doesn't pile up. Returns the whole file's new text.
     */
    fun addPreference(existing: String, text: String, date: String): String {
        val bullet = "- ${text.trim()} _(added $date)_"
        val body = existing.trimEnd('\n')
        if (body.lineSequence().any { it.trim() == bullet.trim() || it.trim() == "- ${text.trim()}" }) {
            return existing // already there (with or without the date note)
        }
        return if (body.contains(SECTION)) {
            insertUnderSection(body, bullet) + "\n"
        } else {
            val prefix = if (body.isBlank()) "" else body + "\n\n"
            "$prefix$SECTION\n\n$bullet\n"
        }
    }

    /** Insert [bullet] right after the section header (and any existing bullets that follow it). */
    private fun insertUnderSection(body: String, bullet: String): String {
        val lines = body.split("\n").toMutableList()
        val header = lines.indexOfFirst { it.trim() == SECTION }
        var insertAt = header + 1
        // Skip a blank line then keep going past contiguous list items.
        while (insertAt < lines.size && lines[insertAt].isBlank()) insertAt++
        while (insertAt < lines.size && lines[insertAt].trimStart().startsWith("- ")) insertAt++
        lines.add(insertAt, bullet)
        // Ensure a blank line between the header and the first bullet for clean Markdown.
        if (lines.getOrNull(header + 1)?.isBlank() == false) lines.add(header + 1, "")
        return lines.joinToString("\n")
    }
}
