package com.smitnk.easymocap.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Code
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.VideoFile
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.smitnk.easymocap.core.config.MocapPreset
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.ui.state.MocapUiState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HomePipelineScreen(
    state: MocapUiState,
    onSelectBodyType: (BodyType) -> Unit,
    onPickVideo: () -> Unit,
    onPickBodyModel: () -> Unit,
    onFitMotion: () -> Unit,
    onRunDemoPipeline: () -> Unit,
    onOpenViewer: () -> Unit,
    onExportSession: () -> Unit
) {
    var inspectedPreset by remember { mutableStateOf<MocapPreset?>(null) }

    inspectedPreset?.let { preset ->
        ConfigInspectorDialog(preset = preset, onDismiss = { inspectedPreset = null })
    }

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
            ) {
                Column(modifier = Modifier.padding(14.dp)) {
                    Text(
                        text = "MediumNocap",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.Bold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = state.statusMessage,
                        style = MaterialTheme.typography.bodyMedium
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "MediaPipe: ${if (state.isUsingRealMediaPipe) "On-device model ready" else "Unavailable"} • Frames: ${state.frames.size} • Cameras: ${state.cameras.size}",
                        style = MaterialTheme.typography.labelMedium
                    )
                }
            }
        }

        item {
            Text("Skeleton Topology (CONFIG)", style = MaterialTheme.typography.labelLarge)
            Spacer(Modifier.height(4.dp))
            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(BodyType.BODY25, BodyType.COCO, BodyType.MEDIAPIPE33).forEach { bt ->
                    FilterChip(
                        selected = state.bodyType == bt,
                        enabled = !state.isProcessing && !state.isRecordingLive,
                        onClick = { onSelectBodyType(bt) },
                        label = { Text(bt.id.uppercase()) }
                    )
                }
            }
        }

        item {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onPickVideo,
                    enabled = !state.isProcessing && !state.isRecordingLive && state.isUsingRealMediaPipe,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.VideoFile, contentDescription = null)
                    Text(" Import MP4")
                }
                Button(
                    onClick = onRunDemoPipeline,
                    enabled = !state.isProcessing,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.PlayArrow, contentDescription = null)
                    Text(" Synthetic Demo")
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = onOpenViewer,
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Open 3D & Stick Figure")
                }
                OutlinedButton(
                    onClick = onExportSession,
                    enabled = state.frames.isNotEmpty() && !state.isProcessing && !state.isExporting,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Default.Save, contentDescription = null)
                    Text(" Export")
                }
            }
        }

        item {
            Text(state.bodyModelName?.let { "SMPL model · $it" } ?: "Import an SMPL NPZ model to fit motion.")
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onPickBodyModel,
                    enabled = !state.bodyModelRestoring && !state.isProcessing && !state.isRecordingLive
                ) { Text("Import SMPL Model") }
                Button(
                    onClick = onFitMotion,
                    enabled = state.bodyModelName != null && !state.isProcessing &&
                        !state.isRecordingLive && state.frames.any { it.persons3D.isNotEmpty() }
                ) { Text("Fit Captured Motion") }
            }
        }

        if (state.isProcessing) {
            item {
                Column(modifier = Modifier.fillMaxWidth()) {
                    val prog = state.progress
                    val frac = if (prog != null && prog.totalFrames > 0) {
                        prog.currentFrame.toFloat() / prog.totalFrames.toFloat()
                    } else 0f
                    LinearProgressIndicator(progress = { frac.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                    Text(
                        text = prog?.let { "${it.stageName}: ${it.currentFrame}/${it.totalFrames} — ${it.message}" } ?: "Processing...",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        item {
            Text(
                text = "Reference EasyMocap Configurations",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
        }

        items(state.presets, key = { it.id }) { preset ->
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { inspectedPreset = preset },
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = preset.id,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            text = preset.comment.ifBlank { preset.expConfigPath },
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    IconButton(onClick = { inspectedPreset = preset }) {
                        Icon(Icons.Default.Code, contentDescription = "Inspect YAML")
                    }
                }
            }
        }

        item {
            Text("EMC Console Output", style = MaterialTheme.typography.titleSmall)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(Color(0xFF10141A), RoundedCornerShape(8.dp))
                    .padding(10.dp)
            ) {
                state.consoleLogs.takeLast(8).forEach { line ->
                    Text(
                        text = line,
                        color = Color(0xFF8BE9FD),
                        fontFamily = FontFamily.Monospace,
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }
    }
}
