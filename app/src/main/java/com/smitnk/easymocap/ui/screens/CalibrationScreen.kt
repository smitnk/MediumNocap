package com.smitnk.easymocap.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.smitnk.easymocap.core.camera.CameraUtils
import com.smitnk.easymocap.ui.state.MocapUiState

@Composable
fun CalibrationScreen(
    state: MocapUiState,
    onSelectRigCount: (Int) -> Unit
) {
    val (intriYaml, extriYaml) = remember(state.cameras) {
        CameraUtils.serializeToEasyMocapYaml(state.cameras)
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "Example Camera Rigs (intri.yml / extri.yml)",
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(1 to "1 Camera", 2 to "2 Cameras", 4 to "4 Cameras").forEach { (cnt, label) ->
                val active = state.cameras.size == cnt
                if (active) {
                    Button(onClick = { onSelectRigCount(cnt) }, modifier = Modifier.weight(1f)) {
                        Text(label)
                    }
                } else {
                    OutlinedButton(onClick = { onSelectRigCount(cnt) }, modifier = Modifier.weight(1f)) {
                        Text(label)
                    }
                }
            }
        }

        state.cameras.forEach { cam ->
            val (fx, fy) = cam.focalLength()
            val pp = cam.principalPoint()
            val c = cam.cameraCenter()
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(10.dp)) {
                    Text(cam.name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold)
                    Text(
                        text = "f=(${"%.1f".format(fx)}, ${"%.1f".format(fy)})  pp=(${"%.1f".format(pp.x)}, ${"%.1f".format(pp.y)})  res=${cam.width}x${cam.height}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Text(
                        text = "Center=(${"%.2f".format(c.x)}, ${"%.2f".format(c.y)}, ${"%.2f".format(c.z)})m",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
        }

        Text("Generated intri.yml", style = MaterialTheme.typography.labelLarge)
        Text(
            text = intriYaml.take(900),
            fontFamily = FontFamily.Monospace,
            color = Color(0xFF8BE9FD),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF10141A), RoundedCornerShape(8.dp))
                .padding(10.dp)
        )

        Text("Generated extri.yml", style = MaterialTheme.typography.labelLarge)
        Text(
            text = extriYaml.take(900),
            fontFamily = FontFamily.Monospace,
            color = Color(0xFF50FA7B),
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier
                .fillMaxWidth()
                .background(Color(0xFF10141A), RoundedCornerShape(8.dp))
                .padding(10.dp)
        )
        Spacer(Modifier.height(16.dp))
    }
}
