package com.smartremind.agent.tools

import com.smartremind.data.entity.ChecklistItemEntity

/**
 * Finds the list item the user (or the model) means by a short reference — an item id, or words
 * like "milk" for "Milk 2L" or "eggs" for "Egg". Pure and unit-tested. Never guesses between two
 * different items: an ambiguous reference comes back as [Result.Many] so the tool can ask.
 */
object ItemMatcher {

    sealed interface Result {
        data class One(val item: ChecklistItemEntity) : Result
        data class Many(val candidates: List<ChecklistItemEntity>) : Result
        data object None : Result
    }

    fun normalize(s: String): String = s.lowercase().trim().replace(Regex("\\s+"), " ")

    /**
     * @param prefer tie-breaker when several items match equally, e.g. "open items" when ticking
     *   ("bought milk") or "checked items" when unticking.
     */
    fun match(ref: String, items: List<ChecklistItemEntity>, prefer: (ChecklistItemEntity) -> Boolean = { true }): Result {
        val trimmed = ref.trim()
        items.firstOrNull { it.id == trimmed }?.let { return Result.One(it) }
        val r = normalize(trimmed)
        if (r.isEmpty()) return Result.None

        // 1) Same text: duplicates are interchangeable, so take the preferred (else the first) one.
        val exact = items.filter { normalize(it.text) == r }
        if (exact.isNotEmpty()) return Result.One(exact.firstOrNull(prefer) ?: exact.first())

        // 2) Partial: "milk" -> "Milk 2L", "eggs" -> "Egg".
        if (r.length >= 2) {
            val partial = items.filter {
                val t = normalize(it.text)
                t.contains(r) || (t.length >= 3 && r.contains(t))
            }
            when {
                partial.size == 1 -> return Result.One(partial.first())
                partial.size > 1 -> {
                    val preferred = partial.filter(prefer)
                    if (preferred.size == 1) return Result.One(preferred.first())
                    if (partial.map { normalize(it.text) }.distinct().size == 1) {
                        return Result.One(preferred.firstOrNull() ?: partial.first())
                    }
                    return Result.Many(partial)
                }
            }
        }
        return Result.None
    }
}
