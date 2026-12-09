package com.smartremind.ui.lists

import com.smartremind.data.repo.ChecklistSummary
import com.smartremind.data.repo.ChecklistWithItems

/**
 * The volatile system notes the Lists screens hand the assistant each turn (pure, unit-tested).
 * The open list's current items travel with every message, so the model can act at once — no
 * query_lists/get_list round trip (latency matters on the free tiers).
 */
object ListContext {

    private const val MAX_ITEMS = 200

    fun forList(list: ChecklistWithItems, taskTitle: String?): String = buildString {
        append("LIST FOCUS: the user has the list \"").append(list.list.title)
            .append("\" (list_id=").append(list.list.id).append(") open on screen")
        if (list.list.taskId != null && taskTitle != null) {
            append(", attached to the reminder \"").append(taskTitle).append("\" (task_id=").append(list.list.taskId).append(")")
        }
        append(". Unless the user clearly means something else, every request is about THIS list — ")
        append("use list_id=").append(list.list.id).append(" directly, no need to call query_lists or get_list. ")
        append("A reminder or alarm asked for here (\"remind me at 18:00 to pack\", \"set an alarm for the trip\") ")
        append("is for THIS list: create it with create_reminder and list_id=").append(list.list.id)
        append(" so the list is attached to it and its notification opens the list")
        if (list.list.taskId != null && taskTitle != null) {
            append(" (that moves the list off \"").append(taskTitle).append("\"; to change that existing reminder's time use edit_reminder task_id=")
                .append(list.list.taskId).append(" instead)")
        }
        append(". Reply in one short sentence.\n")
        append("Current items (").append(list.done).append("/").append(list.total).append(" done; item_id | state | text):")
        if (list.items.isEmpty()) append("\n(the list is empty)")
        list.items.take(MAX_ITEMS).forEach { item ->
            append("\n- ").append(item.id).append(" | ").append(if (item.done) "[x]" else "[ ]").append(" | ").append(item.text)
        }
        if (list.items.size > MAX_ITEMS) append("\n(… ").append(list.items.size - MAX_ITEMS).append(" more — call get_list)")
    }

    fun forListsScreen(summaries: List<ChecklistSummary>): String = buildString {
        append("LISTS SCREEN: the user is on the Lists screen, so requests are most likely about lists ")
        append("(create one, or change one of these). Reply in one short sentence.\n")
        if (summaries.isEmpty()) {
            append("They have no lists yet.")
        } else {
            append("Their lists:")
            summaries.forEach { s ->
                append("\n- \"").append(s.list.title).append("\" (list_id=").append(s.list.id).append(") ")
                    .append(s.done).append("/").append(s.total).append(" done")
            }
        }
    }
}
