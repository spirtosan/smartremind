package com.smartremind.ui.theme

import androidx.appcompat.app.AppCompatDelegate
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp

/**
 * Settings row: choose System / Light / Dark. Picking one persists it and applies it immediately
 * via [AppCompatDelegate.setDefaultNightMode], which recreates the activity so the whole UI
 * re-renders in the new theme. Self-contained (reads its own [ThemeModeStore]), so it needs no
 * change to SettingsViewModel.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThemeModeRow() {
    val context = LocalContext.current
    val store = remember { ThemeModeStore(context) }
    var mode by remember { mutableStateOf(store.mode) }

    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        ThemeMode.entries.forEach { option ->
            FilterChip(
                selected = mode == option,
                onClick = {
                    mode = option
                    store.mode = option
                    AppCompatDelegate.setDefaultNightMode(option.nightMode)
                },
                label = { Text(stringResource(option.labelRes)) },
            )
        }
    }
}
