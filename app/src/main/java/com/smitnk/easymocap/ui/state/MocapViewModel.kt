package com.smitnk.easymocap.ui.state

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.Toast
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.config.ConfigLoader
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.dataset.PersonKeypoints3D
import com.smitnk.easymocap.core.estimator.MediaPipePoseWrapper
import com.smitnk.easymocap.core.estimator.SyntheticWalkPoseEstimator
import com.smitnk.easymocap.core.io.VideoFrameExtractor
import com.smitnk.easymocap.core.io.VideoStickFigureExporter
import com.smitnk.easymocap.core.math.Mat3
import com.smitnk.easymocap.core.math.Vec3
import com.smitnk.easymocap.core.pipeline.DemoRunners
import com.smitnk.easymocap.core.pipeline.MocapFrame
import com.smitnk.easymocap.core.smpl.SmplBodyModel
import com.smitnk.easymocap.core.stickfigure.StickFigure3DData
import com.smitnk.easymocap.core.stickfigure.StickFigureBuilder3D
import com.smitnk.easymocap.core.stickfigure.StickFigureStyle
import com.smitnk.easymocap.core.visualize.MeshGeometry
import com.smitnk.easymocap.core.visualize.SkelModel
import com.smitnk.easymocap.core.visualize.TriangleMesh
import com.smitnk.easymocap.render.RenderMode
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.BufferedOutputStream
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

class MocapViewModel : ViewModel() {

    private val _uiState = MutableStateFlow(MocapUiState())
    val uiState: StateFlow<MocapUiState> = _uiState.asStateFlow()

    @Volatile private var smplModel: SmplBodyModel? = null
    private val characterPreview = SmplBodyModel()
    private var fittedModel: SmplBodyModel? = null
    private val skelModels = mutableMapOf<BodyType, SkelModel>()
    @Volatile private var poseWrapper: MediaPipePoseWrapper? = null
    private val estimatorLock = Any()
    private var disposed = false
    private var initialized = false
    private val syntheticEstimator = SyntheticWalkPoseEstimator(BodyType.BODY25)
    private val recordedLiveFrames = mutableListOf<MocapFrame>()

    fun initWithAssets(context: Context) {
        if (initialized) return
        initialized = true
        viewModelScope.launch {
            val presets = withContext(Dispatchers.IO) {
                runCatching { ConfigLoader.loadPresetsFromAssets(context.assets) }.getOrDefault(emptyList())
            }
            skelModels[BodyType.BODY25] = withContext(Dispatchers.IO) {
                runCatching { SkelModel.fromAssets(context.assets, BodyType.BODY25) }
                    .getOrElse { SkelModel(BodyType.BODY25) }
            }
            val wrapper = withContext(Dispatchers.Default) {
                MediaPipePoseWrapper(context.applicationContext).also { candidate ->
                    synchronized(estimatorLock) {
                        if (disposed) candidate.close() else poseWrapper = candidate
                    }
                }
            }

            _uiState.update {
                it.copy(
                    presets = presets,
                    isUsingRealMediaPipe = wrapper.isUsingRealModel,
                    statusMessage = if (wrapper.isUsingRealModel) "Ready for offline capture"
                        else "Pose estimator unavailable: ${wrapper.initializationError}"
                )
            }
            val stored = File(context.filesDir, BODY_MODEL_FILE)
            try {
                if (stored.isFile) {
                    smplModel = withContext(Dispatchers.IO) { readBodyModel(stored) }
                    _uiState.update { it.copy(bodyModelName = "Saved SMPL model") }
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                reportFailure("Saved SMPL model could not be read", error)
            } finally {
                _uiState.update { it.copy(bodyModelRestoring = false) }
            }
        }
    }

    fun importBodyModel(context: Context, uri: Uri) {
        if (_uiState.value.bodyModelRestoring || _uiState.value.isProcessing || _uiState.value.isRecordingLive) return
        _uiState.update { it.copy(isProcessing = true, statusMessage = "Validating SMPL model…") }
        viewModelScope.launch {
            try {
                val (model, name) = withContext(Dispatchers.IO) {
                    val name = resolveDisplayName(context, uri) ?: "Imported SMPL model"
                    val target = File(context.filesDir, BODY_MODEL_FILE)
                    val pending = File.createTempFile("smpl-import-", ".npz", context.filesDir)
                    try {
                        val input = context.contentResolver.openInputStream(uri)
                            ?: error("Unable to read selected file")
                        input.use { source ->
                            pending.outputStream().use { destination ->
                                val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
                                var total = 0L
                                while (true) {
                                    ensureActive()
                                    val count = source.read(buffer)
                                    if (count < 0) break
                                    total += count
                                    require(total <= 128L * 1024 * 1024) { "SMPL archive exceeds 128 MiB" }
                                    destination.write(buffer, 0, count)
                                }
                            }
                        }
                        val validated = readBodyModel(pending)
                        ensureActive()
                        android.system.Os.rename(pending.absolutePath, target.absolutePath)
                        validated to name
                    } finally {
                        pending.delete()
                    }
                }
                smplModel = model
                _uiState.update { it.copy(bodyModelName = name, statusMessage = "Loaded $name") }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                reportFailure("SMPL model import failed", error)
            } finally {
                _uiState.update { it.copy(isProcessing = false) }
            }
        }
    }

    private fun readBodyModel(file: File): SmplBodyModel = SmplBodyModel().apply {
        loadModel(file.inputStream())
    }

    private fun reportFailure(action: String, error: Exception) {
        val message = "$action: ${error.message ?: error.javaClass.simpleName}"
        _uiState.update { it.copy(statusMessage = message, consoleLogs = (it.consoleLogs + message).takeLast(80)) }
    }

    fun getPoseWrapper(): MediaPipePoseWrapper? = poseWrapper

    fun selectTab(tab: AppTab) {
        if (tab != AppTab.CAPTURE && _uiState.value.isRecordingLive) toggleLiveRecording()
        _uiState.update { it.copy(selectedTab = tab) }
    }

    fun selectBodyType(bodyType: BodyType) {
        if (_uiState.value.isRecordingLive || _uiState.value.isProcessing) return
        clearLivePose()
        _uiState.update {
            it.copy(
                bodyType = bodyType,
                consoleLogs = (it.consoleLogs + "[Dataset] BodyType -> ${bodyType.id}").takeLast(80)
            )
        }
    }

    fun selectRenderMode(mode: RenderMode) {
        _uiState.update { it.copy(renderMode = mode) }
    }

    fun updateStickStyle(transform: (StickFigureStyle) -> StickFigureStyle) {
        _uiState.update { it.copy(stickStyle = transform(it.stickStyle)) }
    }

    fun toggleShowCameraFeed() {
        _uiState.update { it.copy(showCameraFeed = !it.showCameraFeed) }
    }

    fun setCurrentFrame(index: Int) {
        val total = _uiState.value.frames.size
        if (total == 0) return
        val clamped = index.coerceIn(0, total - 1)
        _uiState.update { it.copy(currentFrameIndex = clamped) }
    }

    fun stepFrame() {
        val state = _uiState.value
        if (state.frames.isEmpty()) return
        val next = (state.currentFrameIndex + 1) % state.frames.size
        _uiState.update { it.copy(currentFrameIndex = next) }
    }

    fun togglePlayback() {
        _uiState.update { it.copy(isPlaying = !it.isPlaying) }
    }

    fun runSelectedPipelineOnDemo(numFrames: Int = 24) {
        if (_uiState.value.isProcessing || _uiState.value.isRecordingLive) return
        _uiState.update { it.copy(isProcessing = true, statusMessage = "Generating synthetic demo…") }
        viewModelScope.launch {
            try {
                val frames = withContext(Dispatchers.Default) { generateDemo(numFrames) }
                publishFrames(frames, 1080, 1920, "Synthetic demo", null)
            } finally {
                _uiState.update { it.copy(isProcessing = false) }
            }
        }
    }

    private fun generateDemo(numFrames: Int): List<MocapFrame> =
        List(numFrames) { index ->
            val result = syntheticEstimator.estimateFrame(index, 1080, 1920)
            MocapFrame(index, index * 67L, mapOf("cam0" to result.persons2D), result.persons3D)
        }

    fun runPipelineOnVideo(context: Context, uri: Uri) {
        val state = _uiState.value
        if (state.isProcessing || state.isRecordingLive) return
        val estimator = poseWrapper?.takeIf { it.isUsingRealModel } ?: return
        _uiState.update {
            it.copy(isProcessing = true, isPlaying = false, statusMessage = "Detecting video frames offline…")
        }
        viewModelScope.launch {
            try {
                val (frames, metadata) = withContext(Dispatchers.Default) {
                    val frames = mutableListOf<MocapFrame>()
                    val metadata = VideoFrameExtractor(context).extractFrames(uri) { index, timestamp, bitmap ->
                        ensureActive()
                        val detection = estimator.estimateBitmap(bitmap, state.bodyType)
                        frames.add(MocapFrame(index, timestamp, mapOf("cam0" to detection.persons2D), detection.persons3D))
                    }
                    check(frames.isNotEmpty()) { "The video yielded no readable frames" }
                    frames to metadata
                }
                publishFrames(frames, metadata.width, metadata.height, "Imported video", null, metadata.durationMs)
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                reportFailure("Video import failed", error)
            } finally {
                _uiState.update { it.copy(isProcessing = false) }
            }
        }
    }

    fun fitCapturedMotion() {
        val state = _uiState.value
        if (state.isProcessing || state.isRecordingLive || state.frames.none { it.persons3D.isNotEmpty() }) return
        val model = smplModel ?: return
        _uiState.update {
            it.copy(isProcessing = true, isPlaying = false, statusMessage = "Fitting SMPL on device…")
        }
        viewModelScope.launch {
            try {
                val fitted = withContext(Dispatchers.Default) {
                    DemoRunners.createBodyFitPipeline(model, onFrame = { ensureActive() }).run(state.frames) { progress ->
                        ensureActive()
                        _uiState.update { it.copy(progress = progress) }
                    }
                }
                fittedModel = model
                _uiState.update {
                    it.copy(
                        frames = fitted,
                        selectedTab = AppTab.VIEWER,
                        renderMode = RenderMode.SMPL_MESH,
                        statusMessage = "Fitted ${fitted.count { frame -> frame.smplParams.isNotEmpty() }} frames"
                    )
                }
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                reportFailure("SMPL fitting failed", error)
            } finally {
                _uiState.update { it.copy(isProcessing = false, progress = null) }
            }
        }
    }

    private fun publishFrames(
        frames: List<MocapFrame>,
        width: Int,
        height: Int,
        source: String,
        model: SmplBodyModel?,
        durationMs: Long? = null
    ) {
        fittedModel = model
        _uiState.update {
            it.copy(
                frames = frames,
                currentFrameIndex = 0,
                isPlaying = frames.any { frame -> frame.persons3D.isNotEmpty() },
                sourceWidth = width,
                sourceHeight = height,
                sourceDurationMs = durationMs,
                sessionSource = source,
                renderMode = RenderMode.STICK_FIGURE_3D,
                selectedTab = AppTab.VIEWER,
                statusMessage = "$source · ${frames.count { frame -> frame.persons3D.isNotEmpty() }}/${frames.size} frames with a pose"
            )
        }
    }

    /**
     * Loads an external binary `.glb` (glTF 2.0) or Wavefront `.obj` character mesh into
     * [SmplBodyModel.forwardPreview] with automatic skinning weights.
     */
    fun loadExternalCharacter(context: Context, uri: Uri) {
        if (_uiState.value.isProcessing || _uiState.value.isRecordingLive) return
        _uiState.update { it.copy(isProcessing = true) }
        viewModelScope.launch(Dispatchers.IO) {
            val fileName = resolveDisplayName(context, uri) ?: "custom_character"
            _uiState.update { it.copy(isProcessing = true, statusMessage = "Loading $fileName...") }
            runCatching {
                val rawStream = context.contentResolver.openInputStream(uri)
                    ?: error("Unable to read selected file")
                java.io.BufferedInputStream(rawStream, 65536).use { bis ->
                    bis.mark(8)
                    val magic = ByteArray(4)
                    val n = bis.read(magic)
                    bis.reset()
                    val isGlb = n == 4 &&
                        magic[0] == 'g'.code.toByte() &&
                        magic[1] == 'l'.code.toByte() &&
                        magic[2] == 'T'.code.toByte() &&
                        magic[3] == 'F'.code.toByte()
                    if (isGlb || fileName.lowercase().endsWith(".glb")) {
                        characterPreview.loadExternalGlbStream(bis)
                    } else {
                        characterPreview.loadExternalObjMesh(bis.bufferedReader().readText())
                    }
                }
            }.onSuccess { (verts, tris) ->
                val msg = "Loaded $fileName ($verts verts, $tris tris) for character preview"
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        customMeshName = fileName,
                        customMeshRevision = it.customMeshRevision + 1,
                        renderMode = RenderMode.CHARACTER_PREVIEW,
                        statusMessage = msg,
                        consoleLogs = (it.consoleLogs + "[SMPL] $msg").takeLast(80)
                    )
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }.onFailure { err ->
                val msg = "Character load failed: ${err.message}"
                _uiState.update {
                    it.copy(
                        isProcessing = false,
                        statusMessage = msg,
                        consoleLogs = (it.consoleLogs + "[SMPL Error] ${err.message}").takeLast(80)
                    )
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, msg, Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { cursor ->
                if (cursor.moveToFirst()) cursor.getString(0) else null
            }
        }.getOrNull() ?: uri.lastPathSegment
    }

    /** Camera samples and recording commands are delivered on the main thread. */
    fun onLivePoseDetected(
        persons2D: List<PersonKeypoints2D>,
        persons3D: List<PersonKeypoints3D>,
        width: Int,
        height: Int,
        timestampMs: Long
    ) {
        val state = _uiState.value
        val sameSize = state.liveWidth == width && state.liveHeight == height
        val history = if (sameSize && persons2D.isNotEmpty() && state.livePersons2D.isNotEmpty()) {
            (state.liveHistory2D + listOf(state.livePersons2D))
                .takeLast(state.stickStyle.onionSkinFrames.coerceIn(0, 8))
        } else emptyList()
        if (state.isRecordingLive) {
            if (recordedLiveFrames.isEmpty()) {
                recordWidth = width
                recordHeight = height
            }
            val scaled = scaleDetections(persons2D, width, height, recordWidth, recordHeight)
            if (recordedLiveFrames.lastOrNull()?.timestampMs?.let { timestampMs > it } != false) {
                recordedLiveFrames.add(
                    MocapFrame(recordedLiveFrames.size, timestampMs, mapOf("cam0" to scaled), persons3D)
                )
            }
        }
        _uiState.update {
            it.copy(
                livePersons2D = persons2D,
                livePersons3D = persons3D,
                liveHistory2D = history,
                liveWidth = width,
                liveHeight = height,
                liveCameraError = null
            )
        }
    }

    fun clearLivePose(error: String? = null) {
        _uiState.update {
            it.copy(
                livePersons2D = emptyList(),
                livePersons3D = emptyList(),
                liveHistory2D = emptyList(),
                liveWidth = 0,
                liveHeight = 0,
                liveCameraError = error
            )
        }
    }

    private var recordWidth = 0
    private var recordHeight = 0

    fun toggleLiveRecording() {
        val state = _uiState.value
        if (state.isRecordingLive) {
            val captured = recordedLiveFrames.toList()
            recordedLiveFrames.clear()
            _uiState.update { it.copy(isRecordingLive = false) }
            if (captured.isNotEmpty()) publishFrames(captured, recordWidth, recordHeight, "Live camera", null)
            else _uiState.update { it.copy(statusMessage = "The camera yielded no frames") }
        } else if (!state.isProcessing && state.liveWidth > 0 && state.isUsingRealMediaPipe) {
            recordedLiveFrames.clear()
            _uiState.update { it.copy(isRecordingLive = true, statusMessage = "Recording live motion…") }
        }
    }

    private fun scaleDetections(
        persons: List<PersonKeypoints2D>,
        sourceWidth: Int,
        sourceHeight: Int,
        targetWidth: Int,
        targetHeight: Int
    ): List<PersonKeypoints2D> {
        if (sourceWidth == targetWidth && sourceHeight == targetHeight) return persons
        val scale = minOf(targetWidth.toFloat() / sourceWidth, targetHeight.toFloat() / sourceHeight)
        val dx = (targetWidth - sourceWidth * scale) / 2f
        val dy = (targetHeight - sourceHeight * scale) / 2f
        return persons.map { person ->
            val box = person.bbox.copyOf()
            if (box.size >= 4) {
                box[0] = box[0] * scale + dx
                box[1] = box[1] * scale + dy
                box[2] = box[2] * scale + dx
                box[3] = box[3] * scale + dy
            }
            person.copy(bbox = box, keypoints = person.keypoints.map { point ->
                point.copy(x = point.x * scale + dx, y = point.y * scale + dy)
            })
        }
    }

    fun addCameraRigPreset(count: Int) {
        val rig = buildRigCameras(count)
        _uiState.update {
            it.copy(
                cameras = rig,
                statusMessage = "Configured $count-camera EasyMocap rig",
                consoleLogs = (it.consoleLogs + "[Calib] Active rig: ${rig.size} camera(s)").takeLast(80)
            )
        }
    }

    fun exportCurrentSession(context: Context) {
        val state = _uiState.value
        if (state.isExporting || state.isProcessing || state.isRecordingLive || state.frames.isEmpty()) return
        val model = fittedModel
        _uiState.update { it.copy(isExporting = true, statusMessage = "Exporting motion…") }
        viewModelScope.launch {
            try {
                val result = withContext(Dispatchers.IO) { exportFiles(context, state, model) }
                val message = "Saved motion ZIP to ${result.zip}" +
                    (result.video?.let { " and MP4 to $it" } ?: ". MP4 failed: ${result.videoError}")
                _uiState.update {
                    it.copy(lastExportPath = result.zip, lastExportMp4Uri = result.video, statusMessage = message)
                }
                Toast.makeText(context, message, Toast.LENGTH_LONG).show()
            } catch (error: Exception) {
                if (error is CancellationException) throw error
                reportFailure("Export failed", error)
                Toast.makeText(context, _uiState.value.statusMessage, Toast.LENGTH_LONG).show()
            } finally {
                _uiState.update { it.copy(isExporting = false) }
            }
        }
    }

    private data class ExportResult(val zip: String, val video: String?, val videoError: String?)

    private fun exportFiles(
        context: Context,
        state: MocapUiState,
        model: SmplBodyModel?
    ): ExportResult {
        val stamp = System.currentTimeMillis()
        val workDir = File(context.cacheDir, "easymocap_export_$stamp").apply { mkdirs() }
        val localZip = File(context.cacheDir, "EasyMocap_Motion_$stamp.zip")
        val localMp4 = File(context.cacheDir, "EasyMocap_StickFigure_$stamp.mp4")
        val scale = minOf(1.0, 1280.0 / maxOf(state.sourceWidth, state.sourceHeight))
        val width = ((state.sourceWidth * scale).roundToInt().coerceAtLeast(2) + 1) and 1.inv()
        val height = ((state.sourceHeight * scale).roundToInt().coerceAtLeast(2) + 1) and 1.inv()
        val exporter = VideoStickFigureExporter()
        try {
            val frames2D = state.frames.map { frame ->
                scaleDetections(
                    frame.persons2D.values.firstOrNull().orEmpty(),
                    state.sourceWidth, state.sourceHeight, width, height
                )
            }
            exporter.exportSessionBundle(
                workDir, state.frames, state.sourceWidth, state.sourceHeight,
                model = model,
                source = state.sessionSource ?: "Captured motion",
                durationMs = state.sourceDurationMs
            )
            exporter.exportPngSequence(File(workDir, "stick_figure_png"), frames2D, width, height, state.stickStyle)
            zipDirectory(workDir, localZip)
            val zip = publishExport(context, localZip, "application/zip", isVideo = false)
            val video = runCatching {
                exporter.exportMp4Video(
                    localMp4, frames2D, width, height, state.stickStyle,
                    timestampsMs = state.frames.map { it.timestampMs },
                    durationMs = state.sourceDurationMs
                )
                check(localMp4.length() > 0L) { "Encoder returned an empty file" }
                publishExport(context, localMp4, "video/mp4", isVideo = true)
            }
            return ExportResult(zip, video.getOrNull(), video.exceptionOrNull()?.message)
        } finally {
            workDir.deleteRecursively()
            localZip.delete()
            localMp4.delete()
        }
    }

    private fun publishExport(context: Context, source: File, mimeType: String, isVideo: Boolean): String {
        val uri = publishToMediaStore(context, source, source.name, mimeType, isVideo)
        if (uri != null) return uri.toString()
        val kind = if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_DOWNLOADS
        val root = context.getExternalFilesDir(kind) ?: context.filesDir
        val fallback = File(File(root, "EasyMocap"), source.name)
        source.copyTo(fallback, overwrite = false)
        return fallback.absolutePath
    }

    private fun publishToMediaStore(
        context: Context,
        sourceFile: File,
        displayName: String,
        mimeType: String,
        isVideo: Boolean
    ): Uri? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return null
        val resolver = context.contentResolver
        val collection = if (isVideo) {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        } else {
            MediaStore.Downloads.EXTERNAL_CONTENT_URI
        }
        val relPath = if (isVideo) {
            "${Environment.DIRECTORY_MOVIES}/EasyMocap"
        } else {
            "${Environment.DIRECTORY_DOWNLOADS}/EasyMocap"
        }
        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, displayName)
            put(MediaStore.MediaColumns.MIME_TYPE, mimeType)
            put(MediaStore.MediaColumns.RELATIVE_PATH, relPath)
            put(MediaStore.MediaColumns.IS_PENDING, 1)
        }
        val uri = resolver.insert(collection, values) ?: return null
        return try {
            checkNotNull(resolver.openOutputStream(uri)) { "Destination could not be opened" }.use { out ->
                FileInputStream(sourceFile).use { input -> input.copyTo(out) }
            }
            val done = ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }
            resolver.update(uri, done, null, null)
            uri
        } catch (_: Throwable) {
            runCatching { resolver.delete(uri, null, null) }
            null
        }
    }

    private fun zipDirectory(sourceDir: File, zipFile: File) {
        ZipOutputStream(BufferedOutputStream(FileOutputStream(zipFile))).use { zos ->
            val basePath = sourceDir.toPath()
            sourceDir.walkTopDown().filter { it.isFile }.forEach { file ->
                val rel = basePath.relativize(file.toPath()).toString().replace('\\', '/')
                zos.putNextEntry(ZipEntry(rel))
                FileInputStream(file).use { it.copyTo(zos) }
                zos.closeEntry()
            }
        }
    }

    /**
     * Computes ONLY the geometry needed for [renderMode] so `STICK_FIGURE_3D` playback
     * runs smoothly on the UI thread without paying SMPL LBS + vertex-normal overhead every tick.
     */
    fun buildCurrentFrameRenderData(
        renderMode: RenderMode = _uiState.value.renderMode
    ): Triple<StickFigure3DData?, TriangleMesh?, TriangleMesh?> {
        val state = _uiState.value
        val frame = state.frames.getOrNull(state.currentFrameIndex) ?: return Triple(null, null, null)
        val person3D = frame.persons3D.firstOrNull()

        val stickData = if (renderMode == RenderMode.STICK_FIGURE_3D || renderMode == RenderMode.COMBINED) {
            person3D?.let { StickFigureBuilder3D.build3D(it, state.stickStyle) }
        } else {
            null
        }

        val skelMesh = if (renderMode == RenderMode.SKEL_MODEL_3D) {
            person3D?.let { person ->
                skelModels.getOrPut(person.bodyType) { SkelModel(person.bodyType) }.buildMesh(person.keypoints)
            }
        } else {
            null
        }

        val params = frame.smplParams.firstOrNull()
        val output = when (renderMode) {
            RenderMode.SMPL_MESH, RenderMode.COMBINED -> params?.let { fittedModel?.forward(it) }
            RenderMode.CHARACTER_PREVIEW -> if (state.customMeshName != null && params != null) {
                characterPreview.forwardPreview(params)
            } else null
            else -> null
        }
        val smplMesh = output?.let {
            TriangleMesh(it.vertices, MeshGeometry.computeVertexNormals(it.vertices, it.faces), it.faces)
        }

        return Triple(stickData, skelMesh, smplMesh)
    }

    private fun buildRigCameras(count: Int): List<CameraParams> {
        if (count <= 1) return listOf(CameraParams.defaultMonocular())
        val radius = 3.5f
        val target = Vec3(0f, 0.95f, 0f)
        return (0 until count).map { i ->
            val rad = Math.toRadians(i * (360.0 / count) + 15.0)
            val cx = (radius * sin(rad)).toFloat()
            val cz = (radius * cos(rad)).toFloat()
            val center = Vec3(cx, 1.3f, cz)
            val zAxis = (target - center).normalized()
            val xAxis = zAxis.cross(Vec3(0f, 1f, 0f)).normalized()
            val yAxis = zAxis.cross(xAxis).normalized()
            val r = Mat3(
                floatArrayOf(
                    xAxis.x, xAxis.y, xAxis.z,
                    yAxis.x, yAxis.y, yAxis.z,
                    zAxis.x, zAxis.y, zAxis.z
                )
            )
            val t = Vec3(-(xAxis.dot(center)), -(yAxis.dot(center)), -(zAxis.dot(center)))
            val k = Mat3(floatArrayOf(1000f, 0f, 540f, 0f, 1000f, 960f, 0f, 0f, 1f))
            CameraParams("cam$i", k, FloatArray(5), r, t, 1080, 1920)
        }
    }

    private companion object {
        const val BODY_MODEL_FILE = "active-smpl.npz"
    }

    override fun onCleared() {
        super.onCleared()
        val wrapper = synchronized(estimatorLock) {
            disposed = true
            poseWrapper.also { poseWrapper = null }
        }
        wrapper?.close()
    }
}
