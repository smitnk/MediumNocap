package com.smitnk.easymocap.ui.screens

import android.content.Intent
import android.net.Uri
import android.opengl.GLSurfaceView
import android.view.MotionEvent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Save
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.smitnk.easymocap.core.math.Vec3
import com.smitnk.easymocap.core.stickfigure.StickFigure3DData
import com.smitnk.easymocap.core.stickfigure.StickFigureStyle
import com.smitnk.easymocap.core.stickfigure.StickFigureTheme
import com.smitnk.easymocap.core.visualize.TriangleMesh
import com.smitnk.easymocap.render.GlViewportRenderer
import com.smitnk.easymocap.render.RenderMode
import com.smitnk.easymocap.ui.state.MocapUiState

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun Viewer3DScreen(
    state: MocapUiState,
    renderData: Triple<StickFigure3DData?, TriangleMesh?, TriangleMesh?>,
    onSelectRenderMode: (RenderMode) -> Unit,
    onUpdateStickStyle: ((StickFigureStyle) -> StickFigureStyle) -> Unit,
    onSeekFrame: (Int) -> Unit,
    onTogglePlay: () -> Unit,
    onExportSession: () -> Unit,
    onPickCharacterObj: () -> Unit = {},
    onFitMotion: () -> Unit
) {
    val context = LocalContext.current
    val renderer = remember { GlViewportRenderer() }
    var glSurfaceView by remember { mutableStateOf<GLSurfaceView?>(null) }
    val (stick3D, skelMesh, smplMesh) = renderData

    LaunchedEffect(state.sessionSource) {
        val demo = state.sessionSource == "Synthetic demo"
        renderer.orbitCamera.centerOn(if (demo) Vec3(0f, 0.9f, 0f) else Vec3.ZERO)
        renderer.showFloorGrid = demo
        renderer.showCameraFrustums = false
        glSurfaceView?.requestRender()
    }

    SideEffect {
        renderer.renderMode = state.renderMode
        renderer.stickFigure3D = stick3D
        renderer.skelMesh = skelMesh
        renderer.smplMesh = smplMesh
        glSurfaceView?.requestRender()
    }

    Column(modifier = Modifier.fillMaxSize()) {
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            listOf(
                RenderMode.STICK_FIGURE_3D to "Stick 3D",
                RenderMode.SKEL_MODEL_3D to "SkelModel",
                RenderMode.SMPL_MESH to "SMPL Mesh",
                RenderMode.COMBINED to "Combined",
                RenderMode.CHARACTER_PREVIEW to "Character Preview"
            ).forEach { (mode, label) ->
                FilterChip(
                    selected = state.renderMode == mode,
                    onClick = { onSelectRenderMode(mode) },
                    enabled = when (mode) {
                        RenderMode.SMPL_MESH, RenderMode.COMBINED -> state.frames.any { it.smplParams.isNotEmpty() }
                        RenderMode.CHARACTER_PREVIEW -> state.customMeshName != null &&
                            state.frames.any { it.smplParams.isNotEmpty() }
                        else -> true
                    },
                    label = { Text(label) }
                )
            }
            OutlinedButton(
                onClick = onPickCharacterObj,
                enabled = !state.isProcessing && state.frames.any { it.smplParams.isNotEmpty() }
            ) {
                Text(state.customMeshName?.let { "Mesh: ${it.take(11)}" } ?: "Load .GLB/.OBJ")
            }
        }

        if (state.bodyModelName != null && state.frames.any { it.persons3D.isNotEmpty() }) {
            OutlinedButton(
                onClick = onFitMotion,
                enabled = !state.isProcessing && !state.isRecordingLive,
                modifier = Modifier.padding(horizontal = 10.dp)
            ) { Text("Fit SMPL") }
        }
        state.sessionSource?.let { Text(it, modifier = Modifier.padding(horizontal = 10.dp)) }
        if (state.isProcessing) Text(state.statusMessage, modifier = Modifier.padding(horizontal = 10.dp))

        Box(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize(),
                factory = { ctx ->
                    var prevX = 0f
                    var prevY = 0f
                    GLSurfaceView(ctx).apply {
                        setEGLContextClientVersion(3)
                        setRenderer(renderer)
                        renderMode = GLSurfaceView.RENDERMODE_CONTINUOUSLY
                        setOnTouchListener { _, event ->
                            when (event.actionMasked) {
                                MotionEvent.ACTION_DOWN -> {
                                    prevX = event.x
                                    prevY = event.y
                                }
                                MotionEvent.ACTION_MOVE -> {
                                    val dx = event.x - prevX
                                    val dy = event.y - prevY
                                    renderer.orbitCamera.orbit(dx * 0.4f, dy * 0.4f)
                                    prevX = event.x
                                    prevY = event.y
                                }
                            }
                            true
                        }
                        glSurfaceView = this
                    }
                }
            )

            Row(
                modifier = Modifier
                    .align(Alignment.TopEnd)
                    .padding(8.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                OutlinedButton(onClick = { renderer.orbitCamera.resetFront() }) { Text("Front") }
                OutlinedButton(onClick = { renderer.orbitCamera.resetSide() }) { Text("Side") }
                OutlinedButton(onClick = { renderer.orbitCamera.resetTop() }) { Text("Top") }
            }
        }

        Card(
            modifier = Modifier
                .fillMaxWidth()
                .padding(8.dp)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                val maxIdx = (state.frames.size - 1).coerceAtLeast(0)
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onTogglePlay) {
                        Icon(
                            if (state.isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = "Play/Pause"
                        )
                    }
                    Slider(
                        value = state.currentFrameIndex.toFloat().coerceIn(0f, maxIdx.toFloat().coerceAtLeast(1f)),
                        onValueChange = { onSeekFrame(it.toInt()) },
                        valueRange = 0f..maxIdx.toFloat().coerceAtLeast(1f),
                        modifier = Modifier.weight(1f)
                    )
                    Text(
                        text = "${state.currentFrameIndex + 1}/${state.frames.size.coerceAtLeast(1)}",
                        style = MaterialTheme.typography.labelMedium
                    )
                    IconButton(
                        onClick = onExportSession,
                        enabled = !state.isExporting && !state.isProcessing && state.frames.isNotEmpty()
                    ) {
                        if (state.isExporting) {
                            CircularProgressIndicator(
                                modifier = Modifier.size(20.dp),
                                strokeWidth = 2.dp
                            )
                        } else {
                            Icon(Icons.Default.Save, contentDescription = "Export motion")
                        }
                    }
                    state.lastExportMp4Uri?.takeIf { Uri.parse(it).scheme == "content" }?.let { uriStr ->
                        IconButton(
                            onClick = {
                                val shareIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "video/mp4"
                                    putExtra(Intent.EXTRA_STREAM, Uri.parse(uriStr))
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(shareIntent, "Share Stick Figure Video"))
                            }
                        ) {
                            Icon(Icons.Default.Share, contentDescription = "Share Exported MP4")
                        }
                    }
                }

                if (state.statusMessage.isNotBlank()) {
                    Text(
                        text = state.statusMessage,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(bottom = 4.dp)
                    )
                }

                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    StickFigureTheme.values().forEach { theme ->
                        FilterChip(
                            selected = state.stickStyle.theme == theme,
                            onClick = { onUpdateStickStyle { it.copy(theme = theme) } },
                            label = { Text(theme.displayName) }
                        )
                    }
                }
            }
        }
    }
}
