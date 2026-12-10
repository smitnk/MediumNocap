package com.smitnk.easymocap.core.pipeline

import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.camera.CameraUtils
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.dataset.PersonKeypoints3D
import com.smitnk.easymocap.core.dataset.SkeletonConfig
import com.smitnk.easymocap.core.fitting.SmplOptimizer
import com.smitnk.easymocap.core.matching.MultiViewMatcher
import com.smitnk.easymocap.core.math.Vec2
import com.smitnk.easymocap.core.math.Vec3
import com.smitnk.easymocap.core.smpl.SmplBodyModel
import com.smitnk.easymocap.core.smpl.SmplParams
import com.smitnk.easymocap.core.triangulation.IterativeTriangulator
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Pre-wired EasyMocap pipelines matching `config/mocap_index.yml` and `apps/demo/`
 * (`1v1p`, `mv1p`, `mvmp`, `1v1p_mirror`, and fast monocular stick-figure capture).
 */
object DemoRunners {

    /** Fits the observed 3D joints without estimating depth or filling missing detections. */
    fun createBodyFitPipeline(model: SmplBodyModel, onFrame: () -> Unit = {}): MocapPipeline =
        MocapPipeline(listOf(SmplFittingStage(SmplOptimizer(model), enableSmoothing = false, onFrame = onFrame)))

    /**
     * `mono-smpl` / `1v1p`: monocular 2D-to-3D keypoint lifting + SMPL sequence fitting
     * + optional temporal smoothing.
     */
    fun createMonoSmplPipeline(
        camera: CameraParams,
        model: SmplBodyModel,
        enableSmoothing: Boolean = true
    ): MocapPipeline {
        val stages = listOf(
            MonoLift3DStage(camera = camera),
            SmplFittingStage(
                optimizer = SmplOptimizer(model),
                maxItersPerFrame = 20,
                enableSmoothing = enableSmoothing
            )
        )
        return MocapPipeline(stages)
    }

    /**
     * `smpl-3d` / `mv1p`: multi-view single-person iterative triangulation + optional SMPL fit.
     */
    fun createMv1pPipeline(
        cameras: List<CameraParams>,
        enableSmplFit: Boolean = false,
        model: SmplBodyModel? = null
    ): MocapPipeline {
        val stages = mutableListOf<MocapStage>(
            Mv1pTriangulationStage(
                cameras = cameras,
                triangulator = IterativeTriangulator()
            )
        )
        if (enableSmplFit) {
            stages.add(
                SmplFittingStage(
                    optimizer = SmplOptimizer(requireNotNull(model) { "SMPL fitting requires a loaded model" }),
                    maxItersPerFrame = 20,
                    enableSmoothing = true
                )
            )
        }
        return MocapPipeline(stages)
    }

    /**
     * `smpl-3d-mp` / `mvmp`: multi-view multi-person epipolar matching + iterative triangulation
     * + optional per-person SMPL fit.
     */
    fun createMvmpPipeline(
        cameras: List<CameraParams>,
        enableSmplFit: Boolean = false,
        model: SmplBodyModel? = null
    ): MocapPipeline {
        val stages = mutableListOf<MocapStage>(
            MvmpMatchAndTriangulateStage(
                cameras = cameras,
                matcher = MultiViewMatcher(),
                triangulator = IterativeTriangulator()
            )
        )
        if (enableSmplFit) {
            stages.add(
                SmplFittingStage(
                    optimizer = SmplOptimizer(requireNotNull(model) { "SMPL fitting requires a loaded model" }),
                    maxItersPerFrame = 20,
                    enableSmoothing = true
                )
            )
        }
        return MocapPipeline(stages)
    }

    /**
     * `mirror-smpl` / `1v1p_mirror`: constructs a virtual mirrored camera via
     * [CameraUtils.mirrorCamera] and performs 2-view triangulation + SMPL fitting.
     */
    fun createMirrorPipeline(
        camera: CameraParams,
        mirrorNormal: Vec3,
        mirrorOffset: Float,
        model: SmplBodyModel
    ): MocapPipeline {
        val stages = listOf(
            MirrorTriangulationStage(
                camera = camera,
                mirrorNormal = mirrorNormal,
                mirrorOffset = mirrorOffset,
                triangulator = IterativeTriangulator()
            ),
            SmplFittingStage(
                optimizer = SmplOptimizer(model),
                maxItersPerFrame = 20,
                enableSmoothing = true
            )
        )
        return MocapPipeline(stages)
    }

    /**
     * Fast monocular 2D + 3D stick-figure capture pipeline without heavy SMPL optimization.
     */
    fun createStickFigurePipeline(camera: CameraParams): MocapPipeline {
        val stages = listOf(
            MonoLift3DStage(camera = camera),
            TemporalKeypointSmoothStage(windowSize = 3)
        )
        return MocapPipeline(stages)
    }

    // ---- Internal reusable MocapStage implementations ----

    /**
     * Lifts monocular 2D keypoints to 3D world coordinates using pinhole camera geometry
     * and anatomical torso/bounding-box depth estimation. Preserves pre-populated `persons3D`.
     */
    internal class MonoLift3DStage(
        private val camera: CameraParams,
        private val defaultDepthMeters: Float = 2.5f
    ) : MocapStage {

        override val name: String = "mono_lift_3d"

        override fun atStep(frame: MocapFrame, stepIndex: Int): MocapFrame {
            if (frame.persons3D.isNotEmpty()) {
                return frame
            }

            val detections = frame.persons2D[camera.name]
                ?: frame.persons2D.values.firstOrNull()
                ?: return frame

            if (detections.isEmpty()) {
                return frame
            }

            val (fx, fy) = camera.focalLength()
            val principal = camera.principalPoint()
            val safeFx = if (fx > 1e-4f) fx else 1000f
            val safeFy = if (fy > 1e-4f) fy else 1000f
            val rT = camera.R.transpose()

            val lifted = detections.map { person ->
                val depth = estimatePersonDepth(person, safeFy, defaultDepthMeters)
                val kpts3d = person.keypoints.map { kp ->
                    if (kp.confidence <= 0f || !kp.x.isFinite() || !kp.y.isFinite()) {
                        Keypoint3D(0f, 0f, 0f, 0f)
                    } else {
                        val undistorted = CameraUtils.undistortPoint(camera, Vec2(kp.x, kp.y))
                        val xCam = (undistorted.x - principal.x) * depth / safeFx
                        val yCam = (undistorted.y - principal.y) * depth / safeFy
                        val camMinusT = Vec3(
                            xCam - camera.T.x,
                            yCam - camera.T.y,
                            depth - camera.T.z
                        )
                        val worldPt = rT * camMinusT
                        Keypoint3D(worldPt.x, worldPt.y, worldPt.z, kp.confidence)
                    }
                }
                PersonKeypoints3D(
                    personId = person.personId,
                    keypoints = kpts3d,
                    bodyType = person.bodyType
                )
            }

            return frame.copy(persons3D = lifted)
        }

        private fun estimatePersonDepth(
            person: PersonKeypoints2D,
            fy: Float,
            fallbackDepth: Float
        ): Float {
            // Canonical torso length (Neck -> MidHip) is ~0.483m in SkeletonConfig
            if ((person.bodyType == BodyType.BODY25 || person.bodyType == BodyType.BODY15) &&
                person.keypoints.size > 8
            ) {
                val neck = person.keypoints[1]
                val midHip = person.keypoints[8]
                if (neck.confidence > 0.1f && midHip.confidence > 0.1f) {
                    val torsoPx = hypot(
                        (neck.x - midHip.x).toDouble(),
                        (neck.y - midHip.y).toDouble()
                    ).toFloat()
                    if (torsoPx > 10f) {
                        return (fy * 0.483f / torsoPx).coerceIn(0.8f, 10.0f)
                    }
                }
            }

            if (person.bbox.size >= 4) {
                val bboxHeight = person.bbox[3] - person.bbox[1]
                if (bboxHeight > 20f) {
                    return (fy * 1.70f / bboxHeight).coerceIn(0.8f, 10.0f)
                }
            }

            return fallbackDepth
        }
    }

    /**
     * Multi-view single-person iterative triangulation stage (`apps/demo/mv1p.py`).
     */
    internal class Mv1pTriangulationStage(
        private val cameras: List<CameraParams>,
        private val triangulator: IterativeTriangulator = IterativeTriangulator()
    ) : MocapStage {

        override val name: String = "mv1p_triangulate"

        override fun atStep(frame: MocapFrame, stepIndex: Int): MocapFrame {
            if (cameras.size < 2) return frame

            val activeCameras = ArrayList<CameraParams>(cameras.size)
            val perViewKpts = ArrayList<List<Keypoint2D>>(cameras.size)
            var personId = 0
            var bodyType = BodyType.BODY25
            var capturedMeta = false

            for (cam in cameras) {
                val detection = frame.persons2D[cam.name]?.firstOrNull() ?: continue
                if (!capturedMeta) {
                    personId = detection.personId
                    bodyType = detection.bodyType
                    capturedMeta = true
                }
                activeCameras.add(cam)
                perViewKpts.add(undistortKeypoints(cam, detection.keypoints))
            }

            if (activeCameras.size < 2) {
                return frame
            }

            val kpts3d = triangulator.triangulateSkeletonRobust(activeCameras, perViewKpts)
            val person3d = PersonKeypoints3D(
                personId = personId,
                keypoints = kpts3d,
                bodyType = bodyType
            )
            return frame.copy(persons3D = listOf(person3d))
        }
    }

    /**
     * Multi-view multi-person epipolar matching and iterative triangulation stage
     * (`apps/demo/mvmp.py`).
     */
    internal class MvmpMatchAndTriangulateStage(
        private val cameras: List<CameraParams>,
        private val matcher: MultiViewMatcher = MultiViewMatcher(),
        private val triangulator: IterativeTriangulator = IterativeTriangulator()
    ) : MocapStage {

        override val name: String = "mvmp_match_triangulate"

        override fun atStep(frame: MocapFrame, stepIndex: Int): MocapFrame {
            if (cameras.size < 2) return frame

            val perViewPersons = cameras.map { cam ->
                frame.persons2D[cam.name].orEmpty()
            }
            val matchedPersons = matcher.matchAcrossViews(cameras, perViewPersons)
            if (matchedPersons.isEmpty()) {
                return frame.copy(persons3D = emptyList())
            }

            val persons3D = ArrayList<PersonKeypoints3D>(matchedPersons.size)
            for (matched in matchedPersons) {
                val activeCameras = ArrayList<CameraParams>(matched.viewToPersonIndex.size)
                val perViewKpts = ArrayList<List<Keypoint2D>>(matched.viewToPersonIndex.size)
                var bodyType = BodyType.BODY25
                var metaSet = false

                for ((viewIdx, localPersonIdx) in matched.viewToPersonIndex) {
                    val cam = cameras.getOrNull(viewIdx) ?: continue
                    val detection = perViewPersons.getOrNull(viewIdx)?.getOrNull(localPersonIdx) ?: continue
                    if (!metaSet) {
                        bodyType = detection.bodyType
                        metaSet = true
                    }
                    activeCameras.add(cam)
                    perViewKpts.add(undistortKeypoints(cam, detection.keypoints))
                }

                if (activeCameras.size >= 2) {
                    val kpts3d = triangulator.triangulateSkeletonRobust(activeCameras, perViewKpts)
                    persons3D.add(
                        PersonKeypoints3D(
                            personId = matched.personId,
                            keypoints = kpts3d,
                            bodyType = bodyType
                        )
                    )
                }
            }

            return frame.copy(persons3D = persons3D)
        }
    }

    /**
     * Single-camera mirror triangulation stage (`apps/demo/1v1p_mirror.py`).
     * Constructs the virtual mirrored camera and triangulates the real and reflected
     * 2D skeletons as a 2-view stereo pair.
     */
    internal class MirrorTriangulationStage(
        private val camera: CameraParams,
        mirrorNormal: Vec3,
        mirrorOffset: Float,
        private val triangulator: IterativeTriangulator = IterativeTriangulator()
    ) : MocapStage {

        override val name: String = "mirror_triangulate"

        private val virtualCamera: CameraParams = CameraUtils.mirrorCamera(
            cam = camera,
            mirrorNormal = mirrorNormal,
            mirrorOffset = mirrorOffset
        )

        override fun atStep(frame: MocapFrame, stepIndex: Int): MocapFrame {
            val realViewList = frame.persons2D[camera.name].orEmpty()
            val mirrorViewList = frame.persons2D[virtualCamera.name].orEmpty()

            val (realPerson, mirrorPerson) = when {
                realViewList.isNotEmpty() && mirrorViewList.isNotEmpty() -> {
                    Pair(realViewList[0], mirrorViewList[0])
                }
                realViewList.size >= 2 -> {
                    Pair(realViewList[0], realViewList[1])
                }
                else -> return frame
            }

            val stereoCams = listOf(camera, virtualCamera)
            val stereoKpts = listOf(
                undistortKeypoints(camera, realPerson.keypoints),
                undistortKeypoints(virtualCamera, mirrorPerson.keypoints)
            )
            val kpts3d = triangulator.triangulateSkeletonRobust(stereoCams, stereoKpts)
            val person3d = PersonKeypoints3D(
                personId = realPerson.personId,
                keypoints = kpts3d,
                bodyType = realPerson.bodyType
            )
            return frame.copy(persons3D = listOf(person3d))
        }
    }

    /**
     * Sequence-level SMPL fitting and temporal smoothing stage matching EasyMocap's
     * `at_final` fitting pass (`StageForFittingEach` in `basestage.py`).
     */
    internal class SmplFittingStage(
        private val optimizer: SmplOptimizer,
        private val maxItersPerFrame: Int = 20,
        private val enableSmoothing: Boolean = true,
        private val smoothWindowSize: Int = 5,
        private val onFrame: () -> Unit = {}
    ) : MocapStage {

        override val name: String = "smpl_fit"

        override fun atStep(frame: MocapFrame, stepIndex: Int): MocapFrame = frame

        override fun atFinal(frames: List<MocapFrame>): List<MocapFrame> {
            if (frames.isEmpty()) return frames

            // Group per-frame 3D tracks by personId while recording frame indices
            val tracks = LinkedHashMap<Int, MutableList<Pair<Int, List<Keypoint3D>>>>()
            for (frameIdx in frames.indices) {
                for (person in frames[frameIdx].persons3D) {
                    val smpl24 = toSmpl24Keypoints(person).map {
                        if (it.x.isFinite() && it.y.isFinite() && it.z.isFinite() && it.confidence.isFinite()) it
                        else Keypoint3D(0f, 0f, 0f, 0f)
                    }
                    if (smpl24.count { it.confidence > 0.1f && it.x.isFinite() && it.y.isFinite() && it.z.isFinite() } < 4) continue
                    tracks.getOrPut(person.personId) { ArrayList() }.add(frameIdx to smpl24)
                }
            }

            if (tracks.isEmpty()) return frames.map { it.copy(smplParams = emptyList()) }

            val perFrameSmpl = Array(frames.size) { ArrayList<SmplParams>() }
            for ((personId, trackEntries) in tracks) {
                val sequenceSmpl24 = trackEntries.map { it.second }
                val fitted = optimizer.fitSequence3D(
                    framesSmpl24 = sequenceSmpl24,
                    maxItersPerFrame = maxItersPerFrame,
                    onFrame = onFrame
                ).map { it.copy(id = personId) }

                val finalParams = if (enableSmoothing && fitted.size > 1) {
                    optimizer.smoothSequence(fitted, windowSize = smoothWindowSize)
                } else {
                    fitted
                }

                for (k in trackEntries.indices) {
                    val frameIdx = trackEntries[k].first
                    perFrameSmpl[frameIdx].add(finalParams[k])
                }
            }

            return frames.mapIndexed { idx, frame ->
                frame.copy(smplParams = perFrameSmpl[idx])
            }
        }
    }

    /**
     * Lightweight temporal smoothing stage for 3D stick-figure keypoints.
     */
    internal class TemporalKeypointSmoothStage(
        private val windowSize: Int = 3
    ) : MocapStage {

        override val name: String = "temporal_smooth_3d"

        override fun atStep(frame: MocapFrame, stepIndex: Int): MocapFrame = frame

        override fun atFinal(frames: List<MocapFrame>): List<MocapFrame> {
            if (frames.size <= 1 || windowSize <= 1) return frames

            val half = max(1, windowSize / 2)
            val sigma = max(windowSize / 3.0, 1.0)
            val kernel = DoubleArray(2 * half + 1)
            for (k in -half..half) {
                kernel[k + half] = exp(-0.5 * (k.toDouble() / sigma).pow(2.0))
            }

            // Build per-person tracks across frames
            val tracks = LinkedHashMap<Int, MutableList<Pair<Int, PersonKeypoints3D>>>()
            for (frameIdx in frames.indices) {
                for (person in frames[frameIdx].persons3D) {
                    tracks.getOrPut(person.personId) { ArrayList() }.add(frameIdx to person)
                }
            }
            if (tracks.isEmpty()) return frames

            val smoothedPerFrame = Array(frames.size) { ArrayList<PersonKeypoints3D>() }
            for ((_, track) in tracks) {
                val lastIdx = track.lastIndex
                for (t in track.indices) {
                    val (frameIdx, current) = track[t]
                    val nJoints = current.keypoints.size
                    val smoothedKpts = List(nJoints) { j ->
                        val curKp = current.keypoints[j]
                        if (curKp.confidence <= 0f) {
                            curKp
                        } else {
                            var sx = 0.0
                            var sy = 0.0
                            var sz = 0.0
                            var sw = 0.0
                            for (offset in -half..half) {
                                val neighbor = track[(t + offset).coerceIn(0, lastIdx)].second
                                val nKp = neighbor.keypoints.getOrNull(j) ?: continue
                                if (nKp.confidence > 0f) {
                                    val w = kernel[offset + half] * nKp.confidence.toDouble()
                                    sx += nKp.x * w
                                    sy += nKp.y * w
                                    sz += nKp.z * w
                                    sw += w
                                }
                            }
                            if (sw > 1e-8) {
                                Keypoint3D(
                                    x = (sx / sw).toFloat(),
                                    y = (sy / sw).toFloat(),
                                    z = (sz / sw).toFloat(),
                                    confidence = curKp.confidence
                                )
                            } else {
                                curKp
                            }
                        }
                    }
                    smoothedPerFrame[frameIdx].add(current.copy(keypoints = smoothedKpts))
                }
            }

            return frames.mapIndexed { idx, frame ->
                frame.copy(persons3D = smoothedPerFrame[idx])
            }
        }
    }

    // ---- Shared conversion & undistortion helpers ----

    private fun undistortKeypoints(
        camera: CameraParams,
        keypoints: List<Keypoint2D>
    ): List<Keypoint2D> {
        if (camera.dist.isEmpty() || camera.dist.all { it == 0f }) {
            return keypoints
        }
        return keypoints.map { kp ->
            if (kp.confidence <= 0f || !kp.x.isFinite() || !kp.y.isFinite()) {
                kp
            } else {
                val u = CameraUtils.undistortPoint(camera, Vec2(kp.x, kp.y))
                Keypoint2D(u.x, u.y, kp.confidence)
            }
        }
    }

    private fun toSmpl24Keypoints(person: PersonKeypoints3D): List<Keypoint3D> {
        val kpts = person.keypoints
        return when (person.bodyType) {
            BodyType.SMPL, BodyType.SMPLH -> padOrTrim(kpts, 24)
            BodyType.BODY25 -> body25FitTargets(padOrTrim(kpts, 25))
            BodyType.BODY15 -> body25FitTargets(padOrTrim(kpts, 25))
            BodyType.MEDIAPIPE33 -> {
                val mp33 = padOrTrim(kpts, 33)
                body25FitTargets(SkeletonConfig.mediaPipe33ToBody25_3D(mp33))
            }
            BodyType.COCO -> {
                val body25 = coco17ToBody25_3D(kpts)
                body25FitTargets(body25)
            }
            BodyType.MPII -> padOrTrim(kpts, 24)
        }
    }

    private fun body25FitTargets(points: List<Keypoint3D>): List<Keypoint3D> {
        // The detector does not observe the SMPL spine, collar, head pivot or hand end joints.
        val unobserved = setOf(3, 6, 9, 13, 14, 15, 22, 23)
        return SkeletonConfig.body25ToSmpl24(points).mapIndexed { index, joint ->
            if (index in unobserved) joint.copy(confidence = 0f) else joint
        }
    }

    private fun padOrTrim(kpts: List<Keypoint3D>, targetSize: Int): List<Keypoint3D> {
        if (kpts.size == targetSize) return kpts
        if (kpts.size > targetSize) return kpts.subList(0, targetSize)
        return kpts + List(targetSize - kpts.size) { Keypoint3D(0f, 0f, 0f, 0f) }
    }

    private fun coco17ToBody25_3D(coco: List<Keypoint3D>): List<Keypoint3D> {
        val out = MutableList(25) { Keypoint3D(0f, 0f, 0f, 0f) }
        val cocoToBody25 = intArrayOf(
            0, 16, 15, 18, 17, 5, 2, 6, 3, 7, 4, 12, 9, 13, 10, 14, 11
        )
        for (i in cocoToBody25.indices) {
            if (i < coco.size) {
                out[cocoToBody25[i]] = coco[i]
            }
        }
        val rShoulder = out[2]
        val lShoulder = out[5]
        out[1] = Keypoint3D(
            x = (rShoulder.x + lShoulder.x) * 0.5f,
            y = (rShoulder.y + lShoulder.y) * 0.5f,
            z = (rShoulder.z + lShoulder.z) * 0.5f,
            confidence = min(rShoulder.confidence, lShoulder.confidence)
        )
        val rHip = out[9]
        val lHip = out[12]
        out[8] = Keypoint3D(
            x = (rHip.x + lHip.x) * 0.5f,
            y = (rHip.y + lHip.y) * 0.5f,
            z = (rHip.z + lHip.z) * 0.5f,
            confidence = min(rHip.confidence, lHip.confidence)
        )
        return out
    }
}
