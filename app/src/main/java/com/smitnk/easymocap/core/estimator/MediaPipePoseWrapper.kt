package com.smitnk.easymocap.core.estimator

import android.content.Context
import android.graphics.Bitmap
import com.google.mediapipe.framework.image.BitmapImageBuilder
import com.google.mediapipe.tasks.core.BaseOptions
import com.google.mediapipe.tasks.vision.core.RunningMode
import com.google.mediapipe.tasks.vision.poselandmarker.PoseLandmarker
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.dataset.PersonKeypoints3D
import com.smitnk.easymocap.core.dataset.SkeletonConfig
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * Android MediaPipe Tasks Vision pose estimator porting EasyMocap's
 * `easymocap/estimator/mediapipe_wrapper.py`.
 *
 * Safely initializes [PoseLandmarker] when [modelAssetPath] is available in app files,
 * filesystem path, or Android assets. If the `.task` model file has not been downloaded yet
 * or initialization fails, capture is unavailable with [initializationError].
 * Real capture never substitutes synthetic detections.
 */
class MediaPipePoseWrapper(
    private val context: Context,
    val modelAssetPath: String = "pose_landmarker_lite.task",
    override val bodyType: BodyType = BodyType.BODY25,
    private val numPoses: Int = 1,
    private val minPoseDetectionConfidence: Float = 0.35f,
    private val minPosePresenceConfidence: Float = 0.35f,
    private val minTrackingConfidence: Float = 0.35f
) : PoseEstimator {

    @Volatile private var poseLandmarker: PoseLandmarker? = null
    var initializationError: String? = null
        private set

    /** True when the real MediaPipe [PoseLandmarker] model loaded and is active. */
    val isUsingRealModel: Boolean
        get() = poseLandmarker != null

    init {
        poseLandmarker = tryInitializeLandmarker()
    }

    private fun tryInitializeLandmarker(): PoseLandmarker? {
        return try {
            val baseOptions = resolveBaseOptions() ?: error("Pose model missing: $modelAssetPath")
            val options = PoseLandmarker.PoseLandmarkerOptions.builder()
                .setBaseOptions(baseOptions)
                .setRunningMode(RunningMode.IMAGE)
                .setNumPoses(numPoses)
                .setMinPoseDetectionConfidence(minPoseDetectionConfidence)
                .setMinPosePresenceConfidence(minPosePresenceConfidence)
                .setMinTrackingConfidence(minTrackingConfidence)
                .build()
            PoseLandmarker.createFromOptions(context, options)
        } catch (error: Exception) {
            initializationError = error.message ?: error.javaClass.simpleName
            null
        } catch (error: LinkageError) {
            initializationError = error.message ?: "MediaPipe native library could not load"
            null
        }
    }

    private fun resolveBaseOptions(): BaseOptions? {
        val directFile = File(modelAssetPath).takeIf { it.isFile && it.canRead() }
            ?: File(context.filesDir, modelAssetPath).takeIf { it.isFile && it.canRead() }

        if (directFile != null) {
            val bytes = directFile.readBytes()
            val buffer = ByteBuffer.allocateDirect(bytes.size)
                .order(ByteOrder.nativeOrder())
            buffer.put(bytes)
            buffer.rewind()
            return BaseOptions.builder()
                .setModelAssetBuffer(buffer)
                .build()
        }

        val assetExists = try {
            context.assets.open(modelAssetPath).use { true }
        } catch (_: Throwable) {
            false
        }

        if (assetExists) {
            return BaseOptions.builder()
                .setModelAssetPath(modelAssetPath)
                .build()
        }

        return null
    }

    @Synchronized
    override fun estimateBitmap(bitmap: Bitmap, timestampMs: Long): PoseDetectionResult =
        estimateBitmap(bitmap, bodyType)

    @Synchronized
    fun estimateBitmap(bitmap: Bitmap, outputBodyType: BodyType): PoseDetectionResult {
        val landmarker = poseLandmarker
            ?: error(initializationError ?: "Pose estimator is closed or unavailable")

        val startNs = System.nanoTime()
        val mpImage = BitmapImageBuilder(bitmap).build()
        val mpResult = try { landmarker.detect(mpImage) } finally { mpImage.close() }
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        val allNormalized = mpResult.landmarks()
        val allWorld = mpResult.worldLandmarks()
        if (allNormalized.isEmpty()) {
            return PoseDetectionResult(
                persons2D = emptyList(),
                persons3D = emptyList(),
                inferenceTimeMs = elapsedMs
            )
        }

        val persons2D = ArrayList<PersonKeypoints2D>(allNormalized.size)
        val persons3D = ArrayList<PersonKeypoints3D>(allNormalized.size)

        for (personIdx in allNormalized.indices) {
            val normLandmarks = allNormalized[personIdx]
            if (normLandmarks.size < NUM_MEDIAPIPE_LANDMARKS) continue

            val worldLandmarks = allWorld.getOrNull(personIdx)
            val normXyz = normLandmarks.map { lm -> floatArrayOf(lm.x(), lm.y(), lm.z()) }
            val worldXyz = if (worldLandmarks != null && worldLandmarks.size >= NUM_MEDIAPIPE_LANDMARKS) {
                worldLandmarks.map { lm -> floatArrayOf(lm.x(), lm.y(), lm.z()) }
            } else {
                emptyList()
            }
            val visibility = FloatArray(normLandmarks.size) { i ->
                normLandmarks[i].visibility().orElse(1.0f)
            }

            val converted = Companion.convertRawLandmarks(
                normalizedXyz = normXyz,
                worldXyz = worldXyz,
                visibility = visibility,
                imgWidth = bitmap.width,
                imgHeight = bitmap.height,
                bodyType = outputBodyType,
                personId = personIdx
            )
            persons2D.addAll(converted.persons2D)
            persons3D.addAll(converted.persons3D)
        }

        return PoseDetectionResult(
            persons2D = persons2D,
            persons3D = persons3D,
            inferenceTimeMs = elapsedMs
        )
    }

    /**
     * Converts raw MediaPipe 33-landmark arrays into [PoseDetectionResult] using this wrapper's
     * configured [bodyType]. Delegates to [Companion.convertRawLandmarks] for pure-JVM testability.
     */
    fun convertRawLandmarks(
        normalizedXyz: List<FloatArray>,
        worldXyz: List<FloatArray>,
        visibility: FloatArray,
        imgWidth: Int,
        imgHeight: Int
    ): PoseDetectionResult = Companion.convertRawLandmarks(
        normalizedXyz = normalizedXyz,
        worldXyz = worldXyz,
        visibility = visibility,
        imgWidth = imgWidth,
        imgHeight = imgHeight,
        bodyType = bodyType
    )

    @Synchronized
    override fun close() {
        try {
            poseLandmarker?.close()
        } catch (_: Throwable) {
            // Ignore close errors during teardown
        } finally {
            poseLandmarker = null

        }
    }

    companion object {
        const val NUM_MEDIAPIPE_LANDMARKS = 33

        private fun confidence(visibility: FloatArray, index: Int): Float =
            visibility.getOrNull(index)?.let { if (it.isFinite()) it.coerceIn(0f, 1f) else 0f } ?: 1f

        /** Converts image pixels and hip-relative metric world landmarks to Y-up coordinates.
         * Does not invent camera translation, ground height, or metric depth from image pixels.
         */
        fun convertRawLandmarks(
            normalizedXyz: List<FloatArray>,
            worldXyz: List<FloatArray>,
            visibility: FloatArray,
            imgWidth: Int,
            imgHeight: Int,
            bodyType: BodyType = BodyType.BODY25,
            personId: Int = 0
        ): PoseDetectionResult {
            if (normalizedXyz.size < NUM_MEDIAPIPE_LANDMARKS ||
                normalizedXyz.take(NUM_MEDIAPIPE_LANDMARKS).any { it.size < 3 || it.any { v -> !v.isFinite() } }) {
                return PoseDetectionResult(emptyList(), emptyList(), 0L)
            }

            val mp2D = List(NUM_MEDIAPIPE_LANDMARKS) { i ->
                val lm = normalizedXyz[i]
                val conf = confidence(visibility, i)
                Keypoint2D(
                    x = lm[0] * imgWidth,
                    y = lm[1] * imgHeight,
                    confidence = conf
                )
            }

            val hasWorld = worldXyz.size >= NUM_MEDIAPIPE_LANDMARKS &&
                worldXyz.take(NUM_MEDIAPIPE_LANDMARKS).all { it.size >= 3 && it.all { v -> v.isFinite() } }
            val mp3D = if (hasWorld) List(NUM_MEDIAPIPE_LANDMARKS) { i ->
                val lm = worldXyz[i]
                val conf = confidence(visibility, i)
                Keypoint3D(lm[0], -lm[1], -lm[2], conf)
            } else emptyList()

            val target2D: List<Keypoint2D> = when (bodyType) {
                BodyType.MEDIAPIPE33 -> mp2D
                BodyType.BODY15 -> SkeletonConfig.mediaPipe33ToBody25(mp2D).subList(0, 15)
                BodyType.COCO -> SkeletonConfig.body25ToCoco17(SkeletonConfig.mediaPipe33ToBody25(mp2D))
                else -> SkeletonConfig.mediaPipe33ToBody25(mp2D)
            }

            val target3D: List<Keypoint3D> = if (!hasWorld) emptyList() else when (bodyType) {
                BodyType.MEDIAPIPE33 -> mp3D
                BodyType.BODY15 -> SkeletonConfig.mediaPipe33ToBody25_3D(mp3D).subList(0, 15)
                BodyType.COCO -> SkeletonConfig.body25ToCoco17(SkeletonConfig.mediaPipe33ToBody25_3D(mp3D))
                BodyType.SMPL -> SkeletonConfig.body25ToSmpl24(
                    SkeletonConfig.mediaPipe33ToBody25_3D(mp3D)
                )
                else -> SkeletonConfig.mediaPipe33ToBody25_3D(mp3D)
            }

            val bbox = bboxFromKeypoints(target2D)
            val effectiveBodyType2D = if (bodyType == BodyType.SMPL) BodyType.BODY25 else bodyType

            return PoseDetectionResult(
                persons2D = listOf(
                    PersonKeypoints2D(
                        personId = personId,
                        bbox = bbox,
                        keypoints = target2D,
                        bodyType = effectiveBodyType2D
                    )
                ),
                persons3D = if (!hasWorld) emptyList() else listOf(
                    PersonKeypoints3D(
                        personId = personId,
                        keypoints = target3D,
                        bodyType = bodyType
                    )
                ),
                inferenceTimeMs = 0L
            )
        }
    }
}
