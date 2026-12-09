package com.smartremind.ui.completed

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.smartremind.R
import com.smartremind.ui.common.currentLocale
import com.smartremind.ui.common.formatEpochMillis
import com.smartremind.ui.common.labelRes
import java.time.ZoneId

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CompletedScreen(
    viewModel: CompletedViewModel,
    onBack: () -> Unit,
    onOpenTask: (String) -> Unit
) {
    val uiState by viewModel.uiState.collectAsState()
    val context = LocalContext.current
    var showClearAllDialog by remember { mutableStateOf(false) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.completed_title)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(
                            Icons.AutoMirrored.Filled.ArrowBack,
                            contentDescription = stringResource(R.string.nav_back)
                        )
                    }
                },
                actions = {
                    if (uiState.items.isNotEmpty()) {
                        TextButton(onClick = { showClearAllDialog = true }) {
                            Text(stringResource(R.string.completed_clear_all))
                        }
                    }
                }
            )
        }
    ) { innerPadding ->
        if (uiState.items.isEmpty()) {
            Box(
                modifier = Modifier.fillMaxSize().padding(innerPadding),
                contentAlignment = Alignment.Center
            ) {
                Text(stringResource(R.string.completed_empty))
            }
        } else {
            LazyColumn(modifier = Modifier.fillMaxSize().padding(innerPadding)) {
                items(uiState.items, key = { it.task.id }) { item ->
                    CompletedTaskRow(
                        item = item,
                        onOpen = { onOpenTask(item.task.id) },
                        onDelete = { viewModel.delete(item.task) },
                        onRestore = {
                            viewModel.restore(item.task)
                            android.widget.Toast.makeText(
                                context,
                                context.getString(R.string.completed_restored, item.task.title),
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    )
                }
            }
        }
    }

    if (showClearAllDialog) {
        AlertDialog(
            onDismissRequest = { showClearAllDialog = false },
            title = { Text(stringResource(R.string.completed_clear_all_confirm_title)) },
            text = { Text(stringResource(R.string.completed_clear_all_confirm_message)) },
            confirmButton = {
                TextButton(onClick = {
                    showClearAllDialog = false
                    viewModel.clearAll()
                }) {
                    Text(stringResource(R.string.completed_clear_all))
                }
            },
            dismissButton = {
                TextButton(onClick = { showClearAllDialog = false }) {
                    Text(stringResource(R.string.completed_clear_all_confirm_cancel))
                }
            }
        )
    }
}

@Composable
private fun CompletedTaskRow(
    item: CompletedTaskItem,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    onRestore: () -> Unit
) {
    val locale = currentLocale()
    val zone = remember { ZoneId.systemDefault() }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpen)
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(item.task.title, style = MaterialTheme.typography.bodyLarge)
            val subtitle = buildString {
                append(stringResource(item.task.type.labelRes()))
                append(" · ")
                append(stringResource(R.string.completed_at_label, formatEpochMillis(item.task.updatedAt, zone, locale)))
            }
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
            if (item.tags.isNotEmpty()) {
                Text(item.tags.joinToString(" ") { "#${it.name}" }, style = MaterialTheme.typography.bodySmall)
            }
        }
        TextButton(onClick = onRestore) {
            Text(stringResource(R.string.completed_restore))
        }
        IconButton(onClick = onDelete) {
            Icon(Icons.Filled.Delete, contentDescription = stringResource(R.string.action_delete))
        }
    }
}
