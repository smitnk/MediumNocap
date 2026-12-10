package com.smitnk.easymocap.ui.screens

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.smitnk.easymocap.core.config.MocapPreset

@Composable
fun ConfigInspectorDialog(
    preset: MocapPreset,
    onDismiss: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("EMC Config: ${preset.id}") },
        text = {
            Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                Text(
                    text = preset.comment.ifBlank { "EasyMocap YAML workflow preset" },
                    style = MaterialTheme.typography.bodyMedium
                )
                Spacer(Modifier.height(10.dp))
                val yamlPreview = buildString {
                    appendLine("id: ${preset.id}")
                    appendLine("data: ${preset.dataConfigPath}")
                    appendLine("model: ${preset.modelConfigPath}")
                    appendLine("exp: ${preset.expConfigPath}")
                    if (preset.optExp.isNotEmpty()) {
                        appendLine("opt_exp:")
                        preset.optExp.forEach { (k, v) ->
                            appendLine("  $k: $v")
                        }
                    }
                }
                Text(
                    text = yamlPreview,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.bodySmall
                )
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text("Close")
            }
        }
    )
}
