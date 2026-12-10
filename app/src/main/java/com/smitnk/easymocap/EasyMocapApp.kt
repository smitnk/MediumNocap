package com.smitnk.easymocap

import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountTree
import androidx.compose.material.icons.filled.CameraAlt
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.ViewInAr
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import com.smitnk.easymocap.ui.screens.CalibrationScreen
import com.smitnk.easymocap.ui.screens.HomePipelineScreen
import com.smitnk.easymocap.ui.screens.LiveCaptureScreen
import com.smitnk.easymocap.ui.screens.Viewer3DScreen
import com.smitnk.easymocap.ui.state.AppTab
import com.smitnk.easymocap.ui.state.MocapViewModel
import kotlinx.coroutines.delay

@Composable
fun EasyMocapApp(
    viewModel: MocapViewModel,
    hasCameraPermission: Boolean,
    onRequestCameraPermission: () -> Unit,
    onPickVideo: () -> Unit,
    onPickCharacterObj: () -> Unit,
    onPickBodyModel: () -> Unit,
    onBindCameraAnalyzer: (PreviewView) -> Unit,
    onUnbindCameraAnalyzer: () -> Unit
) {
    val state by viewModel.uiState.collectAsState()
    val context = LocalContext.current

    LaunchedEffect(state.isPlaying, state.frames, state.currentFrameIndex) {
        if (state.isPlaying && state.frames.size > 1) {
            val current = state.frames[state.currentFrameIndex]
            val next = state.frames.getOrNull(state.currentFrameIndex + 1)
            val interval = next?.let { it.timestampMs - current.timestampMs }
                ?: state.sourceDurationMs?.let { it - current.timestampMs }
                ?: (current.timestampMs - state.frames[state.currentFrameIndex - 1].timestampMs)
            delay(interval.coerceAtLeast(1L))
            viewModel.stepFrame()
        }
    }

    val renderData = remember(
        state.frames,
        state.currentFrameIndex,
        state.stickStyle,
        state.bodyType,
        state.renderMode,
        state.customMeshRevision
    ) {
        viewModel.buildCurrentFrameRenderData(state.renderMode)
    }

    Scaffold(
        bottomBar = {
            NavigationBar {
                AppTab.values().forEach { tab ->
                    val icon = when (tab) {
                        AppTab.PIPELINES -> Icons.Default.AccountTree
                        AppTab.CAPTURE -> Icons.Default.CameraAlt
                        AppTab.VIEWER -> Icons.Default.ViewInAr
                        AppTab.CALIBRATION -> Icons.Default.Tune
                    }
                    NavigationBarItem(
                        selected = state.selectedTab == tab,
                        onClick = { viewModel.selectTab(tab) },
                        icon = { Icon(icon, contentDescription = tab.label) },
                        label = { Text(tab.label) }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            when (state.selectedTab) {
                AppTab.PIPELINES -> HomePipelineScreen(
                    state = state,
                    onSelectBodyType = viewModel::selectBodyType,
                    onPickVideo = onPickVideo,
                    onPickBodyModel = onPickBodyModel,
                    onFitMotion = viewModel::fitCapturedMotion,
                    onRunDemoPipeline = { viewModel.runSelectedPipelineOnDemo() },
                    onOpenViewer = { viewModel.selectTab(AppTab.VIEWER) },
                    onExportSession = { viewModel.exportCurrentSession(context) }
                )
                AppTab.CAPTURE -> LiveCaptureScreen(
                    state = state,
                    hasCameraPermission = hasCameraPermission,
                    onRequestCameraPermission = onRequestCameraPermission,
                    onUpdateStickStyle = viewModel::updateStickStyle,
                    onToggleRecording = viewModel::toggleLiveRecording,
                    onTogglePureStickBg = viewModel::toggleShowCameraFeed,
                    showCameraFeed = state.showCameraFeed,
                    onBindCameraAnalyzer = onBindCameraAnalyzer,
                    onUnbindCameraAnalyzer = onUnbindCameraAnalyzer
                )
                AppTab.VIEWER -> Viewer3DScreen(
                    state = state,
                    renderData = renderData,
                    onSelectRenderMode = viewModel::selectRenderMode,
                    onUpdateStickStyle = viewModel::updateStickStyle,
                    onSeekFrame = viewModel::setCurrentFrame,
                    onTogglePlay = viewModel::togglePlayback,
                    onExportSession = { viewModel.exportCurrentSession(context) },
                    onPickCharacterObj = onPickCharacterObj,
                    onFitMotion = viewModel::fitCapturedMotion
                )
                AppTab.CALIBRATION -> CalibrationScreen(
                    state = state,
                    onSelectRigCount = viewModel::addCameraRigPreset
                )
            }
        }
    }
}
