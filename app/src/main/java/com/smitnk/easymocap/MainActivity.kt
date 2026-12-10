package com.smitnk.easymocap

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.UseCaseGroup
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import com.smitnk.easymocap.ui.state.AppTab
import com.smitnk.easymocap.ui.state.MocapViewModel
import com.smitnk.easymocap.ui.theme.EasyMocapTheme
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors

class MainActivity : ComponentActivity() {

    private val viewModel: MocapViewModel by viewModels()
    private var hasCameraPermission by mutableStateOf(false)
    private lateinit var cameraExecutor: ExecutorService
    private var cameraProvider: ProcessCameraProvider? = null
    private var cameraPreviewView: PreviewView? = null
    private var cameraLayoutListener: android.view.View.OnLayoutChangeListener? = null
    private var bindingGeneration = 0

    private val cameraPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            hasCameraPermission = granted
        }

    private val videoPickerLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (uri != null) {
                viewModel.runPipelineOnVideo(applicationContext, uri)
            }
        }

    private val bodyModelPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            uri?.let { viewModel.importBodyModel(applicationContext, it) }
        }

    private val characterObjPickerLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                viewModel.loadExternalCharacter(applicationContext, uri)
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        cameraExecutor = Executors.newSingleThreadExecutor()
        hasCameraPermission = ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.CAMERA
        ) == PackageManager.PERMISSION_GRANTED

        viewModel.initWithAssets(applicationContext)

        setContent {
            EasyMocapTheme {
                EasyMocapApp(
                    viewModel = viewModel,
                    hasCameraPermission = hasCameraPermission,
                    onRequestCameraPermission = {
                        cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
                    },
                    onPickVideo = {
                        videoPickerLauncher.launch("video/*")
                    },
                    onPickCharacterObj = {
                        characterObjPickerLauncher.launch(arrayOf("*/*"))
                    },
                    onPickBodyModel = {
                        bodyModelPickerLauncher.launch(arrayOf("*/*"))
                    },
                    onBindCameraAnalyzer = ::attachCameraPreview,
                    onUnbindCameraAnalyzer = ::unbindCameraUseCases
                )
            }
        }
    }

    private fun attachCameraPreview(previewView: PreviewView) {
        unbindCameraUseCases()
        cameraPreviewView = previewView
        val listener = android.view.View.OnLayoutChangeListener { _, l, t, r, b, oldL, oldT, oldR, oldB ->
            if (r - l != oldR - oldL || b - t != oldB - oldT) {
                bindCameraUseCases(previewView)
            }
        }
        cameraLayoutListener = listener
        previewView.addOnLayoutChangeListener(listener)
        if (previewView.isLaidOut) bindCameraUseCases(previewView)
    }

    private fun bindCameraUseCases(previewView: PreviewView) {
        if (cameraPreviewView !== previewView) return
        val viewPort = previewView.viewPort ?: return
        val rotation = previewView.display?.rotation ?: return
        val generation = ++bindingGeneration
        val mainExecutor = ContextCompat.getMainExecutor(this)
        val providerFuture = ProcessCameraProvider.getInstance(this)
        providerFuture.addListener({
            if (generation != bindingGeneration || isDestroyed) return@addListener
            try {
                val provider = providerFuture.get()
                cameraProvider = provider
                val preview = Preview.Builder().setTargetRotation(rotation).build()
                preview.setSurfaceProvider(previewView.surfaceProvider)
                val analyzer = ImageAnalysis.Builder()
                    .setTargetRotation(rotation)
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .setOutputImageFormat(ImageAnalysis.OUTPUT_IMAGE_FORMAT_RGBA_8888)
                    .build()
                analyzer.setAnalyzer(cameraExecutor) { image ->
                    val bodyType = viewModel.uiState.value.bodyType
                    try {
                        val estimator = viewModel.getPoseWrapper()
                        if (estimator?.isUsingRealModel == true) {
                            val raw = image.toBitmap()
                            try {
                                val crop = image.cropRect
                                val matrix = Matrix().apply {
                                    postRotate(image.imageInfo.rotationDegrees.toFloat())
                                }
                                val bitmap = Bitmap.createBitmap(
                                    raw, crop.left, crop.top, crop.width(), crop.height(), matrix, true
                                )
                                try {
                                    val ts = image.imageInfo.timestamp / 1_000_000L
                                    val width = bitmap.width
                                    val height = bitmap.height
                                    val detection = estimator.estimateBitmap(bitmap, bodyType)
                                    mainExecutor.execute {
                                        if (generation == bindingGeneration &&
                                            lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED) &&
                                            viewModel.uiState.value.selectedTab == AppTab.CAPTURE &&
                                            viewModel.uiState.value.bodyType == bodyType
                                        ) {
                                            viewModel.onLivePoseDetected(
                                                detection.persons2D, detection.persons3D, width, height, ts
                                            )
                                        }
                                    }
                                } finally {
                                    if (bitmap !== raw) bitmap.recycle()
                                }
                            } finally {
                                raw.recycle()
                            }
                        }
                    } catch (error: Exception) {
                        mainExecutor.execute {
                            if (generation == bindingGeneration) {
                                viewModel.clearLivePose("Camera frame unavailable: ${error.message}")
                            }
                        }
                    } finally {
                        image.close()
                    }
                }
                provider.unbindAll()
                provider.bindToLifecycle(
                    this,
                    CameraSelector.DEFAULT_BACK_CAMERA,
                    UseCaseGroup.Builder().setViewPort(viewPort).addUseCase(preview).addUseCase(analyzer).build()
                )
            } catch (error: Exception) {
                viewModel.clearLivePose("Camera could not start: ${error.message}")
            }
        }, mainExecutor)
    }

    private fun unbindCameraUseCases() {
        bindingGeneration++
        cameraLayoutListener?.let { cameraPreviewView?.removeOnLayoutChangeListener(it) }
        cameraLayoutListener = null
        cameraPreviewView = null
        cameraProvider?.unbindAll()
        viewModel.clearLivePose()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        cameraPreviewView?.post { cameraPreviewView?.let(::bindCameraUseCases) }
    }

    override fun onStop() {
        viewModel.clearLivePose()
        super.onStop()
    }

    override fun onDestroy() {
        unbindCameraUseCases()
        if (::cameraExecutor.isInitialized) cameraExecutor.shutdown()
        super.onDestroy()
    }
}
