package com.smartremind.ui.lists

import android.content.Intent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.smartremind.R
import com.smartremind.data.entity.ChecklistItemEntity
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * One list (doc 03). By hand: tick, tap text to edit, × to remove (Undo), add at the bottom, menu for
 * Uncheck all / Clear checked / Rename / Delete, Share as ✓/○ text. By voice or text: the assistant
 * bar at the bottom always acts on THIS list, remembers the conversation, and every change it makes
 * shows up in the list immediately (and has an Undo).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ListDetailScreen(
    listId: String,
    viewModel: ListDetailViewModel,
    onBack: () -> Unit,
    onOpenTask: (String) -> Unit,
) {
    LaunchedEffect(listId) { viewModel.open(listId) }
    val state by viewModel.uiState.collectAsState()
    val chat by viewModel.chat.state.collectAsState()
    val pendingUndo by viewModel.pendingUndo.collectAsState()
    val context = LocalContext.current
    val snackbarHostState = remember { SnackbarHostState() }

    var menuOpen by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showDeleteConfirm by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<ChecklistItemEntity?>(null) }

    // Deleted (here or by the assistant) → leave the screen.
    LaunchedEffect(state.listId, state.gone) {
        if (state.listId == listId && state.gone) onBack()
    }

    LaunchedEffect(pendingUndo) {
        val undo = pendingUndo ?: return@LaunchedEffect
        snackbarHostState.currentSnackbarData?.dismiss()
        val timeout = launch {
            delay(UNDO_WINDOW_MILLIS)
            snackbarHostState.currentSnackbarData?.dismiss()
        }
        val message = context.getString(
            when (undo.kind) {
                ListUndo.Kind.ITEM_DELETED -> R.string.lists_undo_item_deleted
                ListUndo.Kind.ALL_UNCHECKED -> R.string.lists_undo_unchecked
                ListUndo.Kind.DONE_CLEARED -> R.string.lists_undo_cleared
            },
            undo.label,
        )
        val result = snackbarHostState.showSnackbar(
            message = message,
            actionLabel = context.getString(R.string.undo_action),
            duration = SnackbarDuration.Indefinite,
        )
        timeout.cancel()
        if (result == SnackbarResult.ActionPerformed) viewModel.undo(undo) else viewModel.clearUndo(undo)
    }

    val ready = state.listId == listId && state.loaded && !state.gone

    Scaffold(
        snackbarHost = { SnackbarHost(snackbarHostState) },
        topBar = {
            TopAppBar(
                title = {
                    Text(
                        if (ready) state.title else "",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.clickable(enabled = ready) { showRename = true },
                    )
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.nav_back))
                    }
                },
                actions = {
                    IconButton(enabled = ready, onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_TEXT, viewModel.shareText())
                        }
                        runCatching { context.startActivity(Intent.createChooser(send, null)) }
                    }) {
                        Icon(Icons.Filled.Share, contentDescription = stringResource(R.string.lists_share))
                    }
                    IconButton(onClick = { menuOpen = true }, enabled = ready) {
                        Icon(Icons.Filled.MoreVert, contentDescription = stringResource(R.string.lists_more))
                    }
                    DropdownMenu(expanded = menuOpen, onDismissRequest = { menuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.lists_uncheck_all)) },
                            enabled = state.done > 0,
                            onClick = { menuOpen = false; viewModel.uncheckAll() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.lists_clear_done)) },
                            enabled = state.done > 0,
                            onClick = { menuOpen = false; viewModel.clearDone() },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.lists_rename)) },
                            onClick = { menuOpen = false; showRename = true },
                        )
                        DropdownMenuItem(
                            text = { Text(stringResource(R.string.lists_delete)) },
                            onClick = { menuOpen = false; showDeleteConfirm = true },
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(modifier = Modifier.fillMaxSize().padding(innerPadding).imePadding()) {
            if (ready) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        stringResource(R.string.lists_progress, state.done, state.total),
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    val taskId = state.taskId
                    val taskTitle = state.taskTitle
                    if (taskId != null && taskTitle != null) {
                        TextButton(onClick = { onOpenTask(taskId) }) {
                            Text(
                                stringResource(R.string.lists_linked_to, taskTitle),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }
                LazyColumn(modifier = Modifier.fillMaxWidth().weight(1f)) {
                    items(state.items, key = { it.id }) { item ->
                        ItemRow(
                            item = item,
                            onToggle = { viewModel.toggle(item) },
                            onEdit = { editing = item },
                            onDelete = { viewModel.deleteItem(item) },
                        )
                    }
                    item(key = "add") { AddItemRow(onAdd = viewModel::addItems) }
                }
            } else {
                Column(modifier = Modifier.weight(1f)) {}
            }
            ListChatPanel(
                state = chat,
                placeholder = stringResource(R.string.lists_ai_hint_one),
                onSend = viewModel.chat::send,
                onUndo = viewModel.chat::undo,
                onClear = viewModel.chat::clear,
            )
        }
    }

    if (showRename) {
        TextInputDialog(
            title = stringResource(R.string.lists_rename),
            label = stringResource(R.string.lists_name_label),
            initial = state.title,
            onDismiss = { showRename = false },
            onConfirm = { showRename = false; viewModel.rename(it) },
        )
    }
    editing?.let { item ->
        TextInputDialog(
            title = stringResource(R.string.lists_edit_item),
            label = stringResource(R.string.lists_item_label),
            initial = item.text,
            onDismiss = { editing = null },
            onConfirm = { editing = null; viewModel.editItem(item, it) },
        )
    }
    if (showDeleteConfirm) {
        AlertDialog(
            onDismissRequest = { showDeleteConfirm = false },
            title = { Text(stringResource(R.string.lists_delete_confirm_title)) },
            text = { Text(stringResource(R.string.lists_delete_confirm_message, state.title)) },
            confirmButton = {
                TextButton(onClick = { showDeleteConfirm = false; viewModel.deleteList() }) {
                    Text(stringResource(R.string.lists_delete))
                }
            },
            dismissButton = {
                TextButton(onClick = { showDeleteConfirm = false }) { Text(stringResource(R.string.lists_cancel)) }
            },
        )
    }
}

@Composable
private fun ItemRow(
    item: ChecklistItemEntity,
    onToggle: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(checked = item.done, onCheckedChange = { onToggle() })
        Text(
            text = item.text,
            style = MaterialTheme.typography.bodyLarge,
            textDecoration = if (item.done) TextDecoration.LineThrough else null,
            color = if (item.done) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
            modifier = Modifier.weight(1f).clickable(onClick = onEdit).padding(vertical = 10.dp),
        )
        IconButton(onClick = onDelete) {
            Icon(
                Icons.Filled.Close,
                contentDescription = stringResource(R.string.lists_remove_item),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

/** Inline "add item" at the end of the list: Enter adds and keeps the keyboard up for the next one. */
@Composable
private fun AddItemRow(onAdd: (String) -> Unit) {
    var text by rememberSaveable { mutableStateOf("") }
    val focus = remember { FocusRequester() }
    fun submit() {
        if (text.isNotBlank()) {
            onAdd(text)
            text = ""
            runCatching { focus.requestFocus() }
        }
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            placeholder = { Text(stringResource(R.string.lists_add_item_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.weight(1f).focusRequester(focus),
        )
        IconButton(onClick = { submit() }, enabled = text.isNotBlank()) {
            Icon(Icons.Filled.Add, contentDescription = stringResource(R.string.lists_add_item))
        }
    }
}

private const val UNDO_WINDOW_MILLIS = 5_000L
