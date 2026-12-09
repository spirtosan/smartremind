package com.smartremind.agent.tools

import com.smartremind.agent.ActionKind
import com.smartremind.agent.AgentAction
import com.smartremind.agent.AgentActionLog
import com.smartremind.agent.ToolSpec
import com.smartremind.data.entity.ChecklistEntity
import com.smartremind.data.entity.ChecklistItemEntity
import com.smartremind.data.repo.ChecklistRepository
import com.smartremind.data.repo.ChecklistWithItems
import com.smartremind.data.repo.TaskRepository
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID

/**
 * The Lists tools (doc 03): shopping lists, packing lists — plain checklists, optionally linked to
 * one reminder. Thin wrappers over [ChecklistRepository]; every change is recorded to the shared
 * [AgentActionLog] with an exact inverse (the old rows are written back), so "undo that" and the
 * card's Undo work exactly like they do for reminders. Items are referred to by id OR by their words
 * ("milk"); [ItemMatcher] resolves them and never guesses between two different items.
 */

/** Resolves a list by id, or by its exact (case-insensitive) title when the model passes a name. */
private fun ChecklistRepository.resolve(ref: String?): ChecklistWithItems? {
    if (ref.isNullOrBlank()) return null
    return runBlocking {
        getWithItems(ref.trim()) ?: getSummaries()
            .firstOrNull { ItemMatcher.normalize(it.list.title) == ItemMatcher.normalize(ref) }
            ?.let { getWithItems(it.list.id) }
    }
}

private fun notFound() = ToolJson.error("No list with that id. Call query_lists to see the lists and their ids.")

/** Language-neutral one-liner for the confirm card: "☑ 3/12 · milk, bread, eggs…". */
internal fun listCardSummary(items: List<ChecklistItemEntity>): String {
    val open = items.filter { !it.done }.map { it.text }
    val preview = open.take(3).joinToString(", ") + if (open.size > 3) "…" else ""
    return "☑ ${items.count { it.done }}/${items.size}" + if (preview.isNotEmpty()) " · $preview" else ""
}

private fun itemsJson(items: List<ChecklistItemEntity>): JSONArray {
    val arr = JSONArray()
    items.forEach { arr.put(JSONObject().put("item_id", it.id).put("text", it.text).put("done", it.done)) }
    return arr
}

private fun AgentActionLog.recordList(
    kind: ActionKind,
    list: ChecklistEntity,
    repo: ChecklistRepository,
    reverse: (suspend () -> Unit)?,
    summaryOverride: String? = null,
) {
    val summary = summaryOverride ?: runBlocking { repo.getWithItems(list.id) }?.let { listCardSummary(it.items) } ?: ""
    record(
        AgentAction(
            id = UUID.randomUUID().toString(),
            kind = kind,
            taskId = null,
            title = list.title,
            summary = summary,
            high = false,
            reverse = reverse,
            listId = list.id,
        ),
    )
}

/** Resolve several item references; returns (matched items, problems for the model). */
private fun matchAll(
    refs: List<String>,
    items: List<ChecklistItemEntity>,
    prefer: (ChecklistItemEntity) -> Boolean,
): Pair<List<ChecklistItemEntity>, List<String>> {
    val found = mutableListOf<ChecklistItemEntity>()
    val problems = mutableListOf<String>()
    refs.forEach { ref ->
        when (val m = ItemMatcher.match(ref, items, prefer)) {
            is ItemMatcher.Result.One -> if (found.none { it.id == m.item.id }) found += m.item
            is ItemMatcher.Result.Many -> problems += "\"$ref\" matches several items: " +
                m.candidates.joinToString(", ") { "\"${it.text}\" (${it.id})" } + " — pass the item_id."
            ItemMatcher.Result.None -> problems += "\"$ref\" is not on the list."
        }
    }
    return found to problems
}

private fun JSONObject.problemsInto(problems: List<String>): JSONObject =
    apply { if (problems.isNotEmpty()) put("not_matched", JSONArray(problems)) }

// ---------------------------------------------------------------------------------------------

class QueryListsTool(
    private val repo: ChecklistRepository,
    private val taskRepo: TaskRepository,
) : Tool {
    override val spec = ToolSpec(
        name = "query_lists",
        description = "All the user's lists (shopping, packing, …) with their ids, progress and any linked reminder. " +
            "Use it to find a list before changing it.",
        // (Gemini rejects an OBJECT schema with no properties, so the filter is also a guard.)
        parameters = Schema.obj(mapOf("title_contains" to Schema.str("Optional: only lists whose title contains this."))),
    )

    override fun call(args: JSONObject): ToolOutcome = runCatching {
        val filter = args.strOrNull("title_contains")?.let(ItemMatcher::normalize)
        val summaries = runBlocking { repo.getSummaries() }
            .filter { filter == null || ItemMatcher.normalize(it.list.title).contains(filter) }
        val arr = JSONArray()
        summaries.forEach { s ->
            val o = JSONObject()
                .put("list_id", s.list.id)
                .put("title", s.list.title)
                .put("done", s.done)
                .put("total", s.total)
                .put("open_preview", JSONArray(s.preview))
            s.list.taskId?.let { tid ->
                val task = runBlocking { taskRepo.getById(tid) }
                if (task != null && task.deletedAt == null) o.put("task_id", tid).put("task_title", task.title)
            }
            arr.put(o)
        }
        ToolJson.data(JSONObject().put("ok", true).put("count", summaries.size).put("lists", arr))
    }.getOrElse { ToolJson.error(it.message ?: "Could not read the lists.") }
}

class GetListTool(private val repo: ChecklistRepository) : Tool {
    override val spec = ToolSpec(
        name = "get_list",
        description = "One list with all its items (item_id, text, done), open items first.",
        parameters = Schema.obj(mapOf("list_id" to Schema.str("The list's id.")), required = listOf("list_id")),
    )

    override fun call(args: JSONObject): ToolOutcome = runCatching {
        val l = repo.resolve(args.strOrNull("list_id")) ?: return notFound()
        ToolJson.data(
            JSONObject().put("ok", true).put("list_id", l.list.id).put("title", l.list.title)
                .put("task_id", l.list.taskId ?: JSONObject.NULL)
                .put("done", l.done).put("total", l.total).put("items", itemsJson(l.items)),
        )
    }.getOrElse { ToolJson.error(it.message ?: "Could not read the list.") }
}

class CreateListTool(
    private val repo: ChecklistRepository,
    private val taskRepo: TaskRepository,
    private val log: AgentActionLog,
) : Tool {
    override val spec = ToolSpec(
        name = "create_list",
        description = "Create a new checklist (shopping list, packing list, to-pack, to-buy…) with its items. " +
            "One short thing per item, in the user's language; put a quantity in the text ('Socks x5'). " +
            "Pass task_id to attach it to a reminder (e.g. the trip or the 'go shopping' reminder).",
        parameters = Schema.obj(
            mapOf(
                "title" to Schema.str("Short title, e.g. 'Shopping' or 'Rome trip packing'."),
                "items" to Schema.arr("The items, in order.", Schema.str("item")),
                "task_id" to Schema.str("Optional: the reminder to attach this list to."),
            ),
            required = listOf("title"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome = runCatching {
        val title = args.strOrNull("title") ?: return ToolJson.error("'title' is required.")
        val items = args.stringListOrNull("items").orEmpty()
        val taskId = args.strOrNull("task_id")?.let { id ->
            val t = runBlocking { taskRepo.getById(id) }
            if (t == null || t.deletedAt != null) return ToolJson.error("No reminder with that task_id; nothing was created.")
            id
        }
        val list = runBlocking { repo.createList(title, taskId, items) }
        log.recordList(ActionKind.LIST_CREATE, list, repo, reverse = { repo.deleteList(list.id) })
        val created = runBlocking { repo.getWithItems(list.id) }
        ToolJson.data(
            JSONObject().put("ok", true).put("list_id", list.id).put("title", list.title)
                .put("task_id", taskId ?: JSONObject.NULL).put("items", itemsJson(created?.items.orEmpty())),
        )
    }.getOrElse { ToolJson.error(it.message ?: "Could not create the list.") }
}

class AddListItemsTool(
    private val repo: ChecklistRepository,
    private val log: AgentActionLog,
) : Tool {
    override val spec = ToolSpec(
        name = "add_list_items",
        description = "Add items to a list. An item that is already on the list but checked is un-checked " +
            "instead of duplicated (buying milk again); one that is already open is skipped.",
        parameters = Schema.obj(
            mapOf(
                "list_id" to Schema.str("The list's id."),
                "items" to Schema.arr("Items to add.", Schema.str("item")),
            ),
            required = listOf("list_id", "items"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome = runCatching {
        val l = repo.resolve(args.strOrNull("list_id")) ?: return notFound()
        val texts = args.stringListOrNull("items").orEmpty().map { it.trim() }.filter { it.isNotEmpty() }
        if (texts.isEmpty()) return ToolJson.error("'items' is empty.")
        val toAdd = mutableListOf<String>()
        val toReopen = mutableListOf<ChecklistItemEntity>()
        val skipped = mutableListOf<String>()
        texts.forEach { text ->
            val same = l.items.filter { ItemMatcher.normalize(it.text) == ItemMatcher.normalize(text) }
            when {
                same.any { !it.done } -> skipped += text
                same.isNotEmpty() -> toReopen += same.first()
                toAdd.none { ItemMatcher.normalize(it) == ItemMatcher.normalize(text) } -> toAdd += text
            }
        }
        val (added, reopenedBefore) = runBlocking {
            repo.addItems(l.list.id, toAdd) to repo.setItemsDone(toReopen.map { it.id }, done = false)
        }
        if (added.isNotEmpty() || reopenedBefore.isNotEmpty()) {
            log.recordList(ActionKind.LIST_EDIT, l.list, repo, reverse = {
                repo.deleteItems(added.map { it.id })
                repo.restore(items = reopenedBefore)
            })
        }
        ToolJson.data(
            JSONObject().put("ok", true).put("list_id", l.list.id)
                .put("added", JSONArray(added.map { it.text }))
                .put("unchecked_again", JSONArray(reopenedBefore.map { it.text }))
                .put("already_on_list", JSONArray(skipped)),
        )
    }.getOrElse { ToolJson.error(it.message ?: "Could not add the items.") }
}

class CheckListItemsTool(
    private val repo: ChecklistRepository,
    private val log: AgentActionLog,
) : Tool {
    override val spec = ToolSpec(
        name = "check_list_items",
        description = "Tick items as done ('bought the milk', 'packed the charger') or untick them (done=false). " +
            "Refer to items by item_id or by their words. all=true ticks/unticks the whole list " +
            "('uncheck everything' to reuse a packing list).",
        parameters = Schema.obj(
            mapOf(
                "list_id" to Schema.str("The list's id."),
                "items" to Schema.arr("Items by item_id or words.", Schema.str("item")),
                "done" to Schema.bool("true = tick (default), false = untick."),
                "all" to Schema.bool("Apply to every item on the list."),
            ),
            required = listOf("list_id"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome = runCatching {
        val l = repo.resolve(args.strOrNull("list_id")) ?: return notFound()
        val done = if (args.has("done") && !args.isNull("done")) args.optBoolean("done", true) else true
        val (targets, problems) = if (args.optBoolean("all", false)) {
            l.items to emptyList<String>()
        } else {
            val refs = args.stringListOrNull("items").orEmpty()
            if (refs.isEmpty()) return ToolJson.error("Pass 'items' or all=true.")
            matchAll(refs, l.items, prefer = { it.done != done })
        }
        val before = runBlocking { repo.setItemsDone(targets.map { it.id }, done) }
        if (before.isNotEmpty()) {
            log.recordList(ActionKind.LIST_EDIT, l.list, repo, reverse = { repo.restore(items = before) })
        }
        val after = runBlocking { repo.getWithItems(l.list.id) }
        ToolJson.data(
            JSONObject().put("ok", problems.isEmpty() || before.isNotEmpty()).put("list_id", l.list.id)
                .put(if (done) "checked" else "unchecked", JSONArray(targets.map { it.text }))
                .put("done", after?.done ?: 0).put("total", after?.total ?: 0)
                .problemsInto(problems),
        )
    }.getOrElse { ToolJson.error(it.message ?: "Could not update the items.") }
}

class EditListItemTool(
    private val repo: ChecklistRepository,
    private val log: AgentActionLog,
) : Tool {
    override val spec = ToolSpec(
        name = "edit_list_item",
        description = "Change the text of one item ('make it 2 bottles of milk').",
        parameters = Schema.obj(
            mapOf(
                "list_id" to Schema.str("The list's id."),
                "item" to Schema.str("The item, by item_id or words."),
                "new_text" to Schema.str("The new text."),
            ),
            required = listOf("list_id", "item", "new_text"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome = runCatching {
        val l = repo.resolve(args.strOrNull("list_id")) ?: return notFound()
        val ref = args.strOrNull("item") ?: return ToolJson.error("'item' is required.")
        val newText = args.strOrNull("new_text") ?: return ToolJson.error("'new_text' is required.")
        val (found, problems) = matchAll(listOf(ref), l.items, prefer = { !it.done })
        val item = found.firstOrNull() ?: return ToolJson.data(JSONObject().put("ok", false).problemsInto(problems))
        val before = runBlocking { repo.editItemText(item.id, newText) }
        if (before.isNotEmpty()) log.recordList(ActionKind.LIST_EDIT, l.list, repo, reverse = { repo.restore(items = before) })
        ToolJson.ok("list_id" to l.list.id, "item_id" to item.id, "old_text" to item.text, "new_text" to newText.trim())
    }.getOrElse { ToolJson.error(it.message ?: "Could not edit the item.") }
}

class RemoveListItemsTool(
    private val repo: ChecklistRepository,
    private val log: AgentActionLog,
) : Tool {
    override val spec = ToolSpec(
        name = "remove_list_items",
        description = "Remove items from a list (not the same as ticking them). done_only=true removes every " +
            "ticked item ('clear what I bought').",
        parameters = Schema.obj(
            mapOf(
                "list_id" to Schema.str("The list's id."),
                "items" to Schema.arr("Items by item_id or words.", Schema.str("item")),
                "done_only" to Schema.bool("Remove all ticked items."),
            ),
            required = listOf("list_id"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome = runCatching {
        val l = repo.resolve(args.strOrNull("list_id")) ?: return notFound()
        val (targets, problems) = if (args.optBoolean("done_only", false)) {
            l.items.filter { it.done } to emptyList<String>()
        } else {
            val refs = args.stringListOrNull("items").orEmpty()
            if (refs.isEmpty()) return ToolJson.error("Pass 'items' or done_only=true.")
            matchAll(refs, l.items, prefer = { true })
        }
        val before = runBlocking { repo.deleteItems(targets.map { it.id }) }
        if (before.isNotEmpty()) log.recordList(ActionKind.LIST_EDIT, l.list, repo, reverse = { repo.restore(items = before) })
        ToolJson.data(
            JSONObject().put("ok", problems.isEmpty() || before.isNotEmpty()).put("list_id", l.list.id)
                .put("removed", JSONArray(before.map { it.text }))
                .problemsInto(problems),
        )
    }.getOrElse { ToolJson.error(it.message ?: "Could not remove the items.") }
}

class EditListTool(
    private val repo: ChecklistRepository,
    private val taskRepo: TaskRepository,
    private val log: AgentActionLog,
) : Tool {
    override val spec = ToolSpec(
        name = "edit_list",
        description = "Rename a list, attach it to a reminder (task_id), or detach it (unlink=true).",
        parameters = Schema.obj(
            mapOf(
                "list_id" to Schema.str("The list's id."),
                "title" to Schema.str("New title."),
                "task_id" to Schema.str("Attach to this reminder."),
                "unlink" to Schema.bool("Detach from its reminder."),
            ),
            required = listOf("list_id"),
        ),
    )

    override fun call(args: JSONObject): ToolOutcome = runCatching {
        val l = repo.resolve(args.strOrNull("list_id")) ?: return notFound()
        val newTitle = args.strOrNull("title")
        val taskId = args.strOrNull("task_id")
        if (taskId != null) {
            val t = runBlocking { taskRepo.getById(taskId) }
            if (t == null || t.deletedAt != null) return ToolJson.error("No reminder with that task_id; nothing was changed.")
        }
        val unlink = args.optBoolean("unlink", false)
        val beforeRows = mutableListOf<ChecklistEntity>()
        runBlocking {
            val original = repo.getList(l.list.id)
            if (newTitle != null && original != null && repo.renameList(l.list.id, newTitle) != null) {
                beforeRows.add(original)
            }
            if (taskId != null) {
                beforeRows.addAll(repo.linkTask(l.list.id, taskId))
            } else if (unlink) {
                beforeRows.addAll(repo.linkTask(l.list.id, null))
            }
            Unit
        }
        // Undo: the first snapshot of each list row is its true original state.
        val originals = beforeRows.distinctBy { it.id }
        val updated = runBlocking { repo.getList(l.list.id) } ?: l.list
        if (originals.isNotEmpty()) log.recordList(ActionKind.LIST_EDIT, updated, repo, reverse = { repo.restore(lists = originals) })
        ToolJson.ok("list_id" to updated.id, "title" to updated.title, "task_id" to updated.taskId)
    }.getOrElse { ToolJson.error(it.message ?: "Could not change the list.") }
}

class DeleteListTool(
    private val repo: ChecklistRepository,
    private val log: AgentActionLog,
) : Tool {
    override val spec = ToolSpec(
        name = "delete_list",
        description = "Delete a whole list (recoverable with undo). Only when the user asks to delete/remove the list itself.",
        parameters = Schema.obj(mapOf("list_id" to Schema.str("The list's id.")), required = listOf("list_id")),
    )

    override fun call(args: JSONObject): ToolOutcome = runCatching {
        val l = repo.resolve(args.strOrNull("list_id")) ?: return notFound()
        val before = runBlocking { repo.deleteList(l.list.id) } ?: return notFound()
        log.recordList(
            ActionKind.LIST_DELETE, before, repo,
            reverse = { repo.restore(lists = listOf(before)) },
            summaryOverride = "Deleted \"${before.title}\"",
        )
        ToolJson.ok("list_id" to before.id, "deleted" to true)
    }.getOrElse { ToolJson.error(it.message ?: "Could not delete the list.") }
}
