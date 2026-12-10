package com.smitnk.easymocap.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.smitnk.easymocap.core.stickfigure.StickFigureStyle
import com.smitnk.easymocap.core.stickfigure.StickFigureTheme

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun StickFigureControlsPanel(
    style: StickFigureStyle,
    onUpdateStyle: ((StickFigureStyle) -> StickFigureStyle) -> Unit,
    modifier: Modifier = Modifier
) {
    Column(
        modifier = modifier
            .fillMaxWidth()
            .padding(10.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Text("Stick Figure Theme", style = MaterialTheme.typography.labelLarge)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            StickFigureTheme.values().forEach { theme ->
                FilterChip(
                    selected = style.theme == theme,
                    onClick = { onUpdateStyle { it.copy(theme = theme) } },
                    label = { Text(theme.displayName) }
                )
            }
        }

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Stroke: ${style.strokeWidthPx.toInt()}px", modifier = Modifier.weight(0.35f), style = MaterialTheme.typography.bodySmall)
            Slider(
                value = style.strokeWidthPx,
                onValueChange = { v -> onUpdateStyle { it.copy(strokeWidthPx = v) } },
                valueRange = 3f..24f,
                modifier = Modifier.weight(0.65f)
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Head Size: ${"%.1f".format(style.headRadiusScale)}x", modifier = Modifier.weight(0.35f), style = MaterialTheme.typography.bodySmall)
            Slider(
                value = style.headRadiusScale,
                onValueChange = { v -> onUpdateStyle { it.copy(headRadiusScale = v) } },
                valueRange = 0.5f..1.8f,
                modifier = Modifier.weight(0.65f)
            )
        }

        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Onion Skin: ${style.onionSkinFrames}", modifier = Modifier.weight(0.35f), style = MaterialTheme.typography.bodySmall)
            Slider(
                value = style.onionSkinFrames.toFloat(),
                onValueChange = { v -> onUpdateStyle { it.copy(onionSkinFrames = v.toInt()) } },
                valueRange = 0f..5f,
                steps = 4,
                modifier = Modifier.weight(0.65f)
            )
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Head", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = style.drawHeadCircle,
                    onCheckedChange = { c -> onUpdateStyle { it.copy(drawHeadCircle = c) } }
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Joints", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = style.drawJointDots,
                    onCheckedChange = { c -> onUpdateStyle { it.copy(drawJointDots = c) } }
                )
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("L/R Color", style = MaterialTheme.typography.bodySmall)
                Switch(
                    checked = style.useLeftRightColors,
                    onCheckedChange = { c -> onUpdateStyle { it.copy(useLeftRightColors = c) } }
                )
            }
        }
        Spacer(Modifier.height(2.dp))
    }
}
