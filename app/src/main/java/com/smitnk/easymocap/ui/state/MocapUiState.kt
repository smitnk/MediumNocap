package com.smitnk.easymocap.ui.state

import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.config.MocapPreset
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.dataset.PersonKeypoints3D
import com.smitnk.easymocap.core.pipeline.MocapFrame
import com.smitnk.easymocap.core.pipeline.PipelineProgress
import com.smitnk.easymocap.core.stickfigure.StickFigureStyle
import com.smitnk.easymocap.render.RenderMode

enum class AppTab(val label: String) {
    PIPELINES("Home"),
    CAPTURE("Live Capture"),
    VIEWER("3D & Stick"),
    CALIBRATION("Rig Examples")
}

data class MocapUiState(
    val selectedTab: AppTab = AppTab.PIPELINES,
    val presets: List<MocapPreset> = emptyList(),
    val bodyType: BodyType = BodyType.BODY25,
    val renderMode: RenderMode = RenderMode.STICK_FIGURE_3D,
    val stickStyle: StickFigureStyle = StickFigureStyle(),
    val frames: List<MocapFrame> = emptyList(),
    val currentFrameIndex: Int = 0,
    val isPlaying: Boolean = false,
    val sessionSource: String? = null,
    val sourceDurationMs: Long? = null,
    val sourceWidth: Int = 720,
    val sourceHeight: Int = 1280,
    val isProcessing: Boolean = false,
    val isExporting: Boolean = false,
    val progress: PipelineProgress? = null,
    val consoleLogs: List<String> = emptyList(),
    val cameras: List<CameraParams> = listOf(CameraParams.defaultMonocular()),
    val livePersons2D: List<PersonKeypoints2D> = emptyList(),
    val livePersons3D: List<PersonKeypoints3D> = emptyList(),
    val liveHistory2D: List<List<PersonKeypoints2D>> = emptyList(),
    val liveWidth: Int = 0,
    val liveHeight: Int = 0,
    val liveCameraError: String? = null,
    val isRecordingLive: Boolean = false,
    val showCameraFeed: Boolean = true,
    val isUsingRealMediaPipe: Boolean = false,
    val bodyModelName: String? = null,
    val bodyModelRestoring: Boolean = true,
    val customMeshName: String? = null,
    val customMeshRevision: Int = 0,
    val socketHost: String = "192.168.1.100",
    val socketPort: Int = 9999,
    val isStreamingSocket: Boolean = false,
    val lastExportPath: String? = null,
    val lastExportMp4Uri: String? = null,
    val statusMessage: String = "Loading offline pose model…"
)
