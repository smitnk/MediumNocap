package com.smitnk.easymocap.ui.screens

import androidx.camera.view.PreviewView
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FiberManualRecord
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.Videocam
import androidx.compose.material.icons.filled.VideocamOff
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.smitnk.easymocap.core.stickfigure.StickFigureRenderer2D
import com.smitnk.easymocap.core.stickfigure.StickFigureStyle
import com.smitnk.easymocap.ui.state.MocapUiState

@Composable
fun LiveCaptureScreen(
    state: MocapUiState,
    hasCameraPermission: Boolean,
    onRequestCameraPermission: () -> Unit,
    onUpdateStickStyle: ((StickFigureStyle) -> StickFigureStyle) -> Unit,
    onToggleRecording: () -> Unit,
    onTogglePureStickBg: () -> Unit,
    showCameraFeed: Boolean,
    onBindCameraAnalyzer: (PreviewView) -> Unit,
    onUnbindCameraAnalyzer: () -> Unit
) {
    var showStyleControls by remember { mutableStateOf(true) }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (showCameraFeed) "Camera + Stick Overlay" else "Pure Stick Figure Studio",
                style = MaterialTheme.typography.titleMedium
            )
            Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                IconButton(onClick = onTogglePureStickBg) {
                    Icon(
                        if (showCameraFeed) Icons.Default.Videocam else Icons.Default.VideocamOff,
                        contentDescription = "Toggle Camera Feed"
                    )
                }
                IconButton(onClick = { showStyleControls = !showStyleControls }) {
                    Icon(Icons.Default.Tune, contentDescription = "Stick Figure Style")
                }
            }
        }

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .background(Color(state.stickStyle.theme.backgroundColor))
        ) {
            if (hasCameraPermission) {
                AndroidView(
                    modifier = Modifier.fillMaxSize().alpha(if (showCameraFeed) 1f else 0f),
                    factory = { ctx ->
                        PreviewView(ctx).apply {
                            implementationMode = PreviewView.ImplementationMode.COMPATIBLE
                            scaleType = PreviewView.ScaleType.FILL_CENTER
                            onBindCameraAnalyzer(this)
                        }
                    }
                )
                DisposableEffect(Unit) {
                    onDispose { onUnbindCameraAnalyzer() }
                }
            }

            // Live 2D Stick Figure Canvas (supports both camera overlay and pure studio background)
            Canvas(modifier = Modifier.fillMaxSize()) {
                if (state.liveWidth <= 0 || state.liveHeight <= 0) return@Canvas
                val sx = size.width / state.liveWidth
                val sy = size.height / state.liveHeight
                val scale = if (showCameraFeed) maxOf(sx, sy) else minOf(sx, sy)
                val dx = (size.width - state.liveWidth * scale) / 2f
                val dy = (size.height - state.liveHeight * scale) / 2f
                fun point(x: Float, y: Float) = Offset(x * scale + dx, y * scale + dy)

                // Onion-skin ghost frames
                val historyCount = state.liveHistory2D.size
                state.liveHistory2D.forEachIndexed { idx, histPersons ->
                    val alpha = 0.15f + 0.35f * (idx + 1).toFloat() / (historyCount + 1).toFloat()
                    histPersons.forEach { p ->
                        val geom = StickFigureRenderer2D.buildGeometry(p, state.stickStyle)
                        geom.segments.forEach { seg ->
                            drawLine(
                                color = Color(seg.color).copy(alpha = alpha),
                                start = point(seg.x1, seg.y1),
                                end = point(seg.x2, seg.y2),
                                strokeWidth = state.stickStyle.strokeWidthPx * 0.8f,
                                cap = StrokeCap.Round
                            )
                        }
                    }
                }

                // Current frame stick figures
                state.livePersons2D.forEach { person ->
                    val geom = StickFigureRenderer2D.buildGeometry(person, state.stickStyle)
                    geom.segments.forEach { seg ->
                        drawLine(
                            color = Color(seg.color),
                            start = point(seg.x1, seg.y1),
                            end = point(seg.x2, seg.y2),
                            strokeWidth = state.stickStyle.strokeWidthPx,
                            cap = StrokeCap.Round
                        )
                    }
                    geom.head?.let { head ->
                        val center = point(head.cx, head.cy)
                        val radius = head.radius * scale
                        if (state.stickStyle.fillHead) {
                            drawCircle(color = Color(head.color), radius = radius, center = center)
                        } else {
                            drawCircle(
                                color = Color(head.color),
                                radius = radius,
                                center = center,
                                style = Stroke(width = state.stickStyle.strokeWidthPx)
                            )
                        }
                    }
                    if (state.stickStyle.drawJointDots) {
                        val dotRadius = state.stickStyle.strokeWidthPx * state.stickStyle.jointDotRadiusScale
                        geom.joints.forEach { (pt, colorInt) ->
                            drawCircle(
                                color = Color(colorInt),
                                radius = dotRadius,
                                center = point(pt.x, pt.y)
                            )
                        }
                    }
                }
            }

            if (!hasCameraPermission) {
                Button(
                    onClick = onRequestCameraPermission,
                    modifier = Modifier.align(Alignment.Center)
                ) {
                    Text("Grant Camera Permission for Live Pose")
                }
            }

            state.liveCameraError?.let {
                Text(it, modifier = Modifier.align(Alignment.TopCenter).background(MaterialTheme.colorScheme.surface))
            }
            Button(
                onClick = onToggleRecording,
                enabled = state.isRecordingLive || (state.liveWidth > 0 && state.isUsingRealMediaPipe && !state.isProcessing),
                colors = ButtonDefaults.buttonColors(
                    containerColor = if (state.isRecordingLive) Color(0xFFD32F2F) else MaterialTheme.colorScheme.primary
                ),
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .padding(12.dp)
            ) {
                Icon(
                    if (state.isRecordingLive) Icons.Default.Stop else Icons.Default.FiberManualRecord,
                    contentDescription = null
                )
                Text(if (state.isRecordingLive) " Stop Recording" else " Record Stick Motion")
            }
        }

        if (showStyleControls) {
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState())
            ) {
                StickFigureControlsPanel(
                    style = state.stickStyle,
                    onUpdateStyle = onUpdateStickStyle
                )
            }
        }
    }
}
