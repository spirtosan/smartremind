package com.smartremind.ui.main

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowForward
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.smartremind.R
import com.smartremind.ui.common.currentLocale
import com.smartremind.ui.common.formatEpochMillis
import com.smartremind.ui.common.formatSnoozeDuration
import com.smartremind.ui.common.labelRes
import java.time.ZoneId

@Composable
fun TaskItemRow(
    item: TaskListItem,
    snoozePresetsMinutes: List<Long>,
    onClick: () -> Unit,
    onOpenList: () -> Unit,
    onDone: () -> Unit,
    onSkip: () -> Unit,
    onSnooze: (Long) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val locale = currentLocale()
    val zone = remember { ZoneId.systemDefault() }
    var showSnoozeMenu by remember { mutableStateOf(false) }

    Row(
        modifier = modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 8.dp)
            .alpha(if (item.isSnoozedActive) 0.5f else 1f),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(item.task.title, style = MaterialTheme.typography.bodyLarge)
            val subtitle = buildString {
                append(stringResource(item.task.type.labelRes()))
                item.task.nextFireAt?.let {
                    append(" · ")
                    append(formatEpochMillis(it, zone, locale))
                }
                if (item.isSnoozedActive) {
                    item.task.snoozedUntil?.let {
                        append(" · ")
                        append(stringResource(R.string.snoozed_until_label, formatEpochMillis(it, zone, locale)))
                    }
                }
            }
            Text(subtitle, style = MaterialTheme.typography.bodySmall)
            if (item.tags.isNotEmpty()) {
                Text(item.tags.joinToString(" ") { "#${it.name}" }, style = MaterialTheme.typography.bodySmall)
            }
            // Lists feature (doc 03): the attached list's progress; tap opens the list.
            item.listProgress?.let { p ->
                Surface(
                    onClick = onOpenList,
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    modifier = Modifier.padding(top = 4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_checklist),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.size(16.dp),
                        )
                        Text(
                            stringResource(R.string.lists_progress, p.done, p.total),
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(start = 4.dp),
                        )
                    }
                }
            }
        }
        item.score?.let { score ->
            PriorityChip(score = score)
        }
        // Labelled, colour-coded actions (2026-09-26): green Done, red Skip, neutral Snooze. The label
        // sits above each icon so the meaning is visible without a long-press; Done/Skip also get a
        // 5-second UNDO on the main screen and a Restore on the Completed screen.
        RowAction(
            label = stringResource(R.string.action_done),
            painter = rememberVectorPainter(Icons.Filled.Check),
            color = DoneColor,
            onClick = onDone,
        )
        RowAction(
            label = stringResource(R.string.action_skip),
            painter = rememberVectorPainter(Icons.AutoMirrored.Filled.ArrowForward),
            color = SkipColor,
            onClick = onSkip,
        )
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            RowAction(
                label = stringResource(R.string.action_snooze),
                painter = painterResource(R.drawable.ic_snooze),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                onClick = { showSnoozeMenu = true },
            )
            DropdownMenu(expanded = showSnoozeMenu, onDismissRequest = { showSnoozeMenu = false }) {
                snoozePresetsMinutes.forEach { minutes ->
                    DropdownMenuItem(
                        text = { Text(formatSnoozeDuration(context, minutes)) },
                        onClick = {
                            showSnoozeMenu = false
                            onSnooze(minutes)
                        }
                    )
                }
            }
        }
    }
}

/** Fixed, readable in light and dark: green = did it, red = skip it. */
private val DoneColor = Color(0xFF2E7D32)
private val SkipColor = Color(0xFFC62828)

/** One row action: a small coloured caption above a coloured icon button. */
@Composable
private fun RowAction(label: String, painter: Painter, color: Color, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        IconButton(onClick = onClick) {
            Icon(painter = painter, contentDescription = label, tint = color)
        }
    }
}
