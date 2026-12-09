package com.smartremind.ui.main

import android.widget.Toast
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.smartremind.R

/**
 * First-run onboarding dialog: shown once when no Gemini API key is stored yet (driven by
 * [MainViewModel.showApiKeyPrompt]). The user can paste a key and save it, or choose "Later" — in
 * which case a toast reminds them the key lives in Settings. Either choice marks the prompt handled.
 */
@Composable
fun ApiKeyPromptDialog(
    onSave: (String) -> Unit,
    onLater: () -> Unit
) {
    val context = LocalContext.current
    var key by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onLater,
        title = { Text(stringResource(R.string.apikey_prompt_title)) },
        text = {
            Column {
                Text(stringResource(R.string.apikey_prompt_message))
                OutlinedTextField(
                    value = key,
                    onValueChange = { key = it },
                    label = { Text(stringResource(R.string.settings_ai_key_label)) },
                    singleLine = true,
                    modifier = Modifier.padding(top = 12.dp)
                )
                Text(
                    stringResource(R.string.apikey_prompt_settings_hint),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(top = 12.dp)
                )
            }
        },
        confirmButton = {
            TextButton(
                enabled = key.isNotBlank(),
                onClick = { onSave(key) }
            ) {
                Text(stringResource(R.string.apikey_prompt_save))
            }
        },
        dismissButton = {
            TextButton(onClick = {
                Toast.makeText(context, R.string.apikey_prompt_later_reminder, Toast.LENGTH_LONG).show()
                onLater()
            }) {
                Text(stringResource(R.string.apikey_prompt_later))
            }
        }
    )
}
