package com.smitnk.easymocap.core.estimator

import android.graphics.Bitmap
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.dataset.PersonKeypoints3D
import com.smitnk.easymocap.core.dataset.SkeletonConfig
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * Output of a single-frame pose estimation pass, containing both 2D image-space detections
 * and 3D world-space joint estimates along with inference timing.
 */
data class PoseDetectionResult(
    val persons2D: List<PersonKeypoints2D>,
    val persons3D: List<PersonKeypoints3D>,
    val inferenceTimeMs: Long = 0L
)

/**
 * Common interface for on-device pose estimators, mirroring EasyMocap's
 * `easymocap/estimator/wrapper_base.py` detector contract.
 */
interface PoseEstimator : AutoCloseable {
    val bodyType: BodyType

    fun estimateBitmap(bitmap: Bitmap, timestampMs: Long = 0L): PoseDetectionResult

    override fun close()
}

/**
 * Faithful Kotlin port of `bbox_from_keypoints` from EasyMocap's
 * `easymocap/estimator/wrapper_base.py` and `easymocap/estimator/mediapipe_wrapper.py`.
 *
 * Computes a rescaled bounding box `[x0, y0, x1, y1, meanConfidence]` around all keypoints
 * whose confidence exceeds [detectionThresh]. Returns `[0, 0, 100, 100, 0]` when fewer than
 * 3 valid keypoints exist or the box is smaller than [minPixel] in either dimension.
 */
fun bboxFromKeypoints(
    keypoints: List<Keypoint2D>,
    rescale: Float = 1.2f,
    detectionThresh: Float = 0.05f,
    minPixel: Float = 5f
): FloatArray {
    var validCount = 0
    var minX = Float.POSITIVE_INFINITY
    var minY = Float.POSITIVE_INFINITY
    var maxX = Float.NEGATIVE_INFINITY
    var maxY = Float.NEGATIVE_INFINITY
    var confSum = 0f

    for (kp in keypoints) {
        if (kp.confidence > detectionThresh) {
            validCount++
            minX = min(minX, kp.x)
            minY = min(minY, kp.y)
            maxX = max(maxX, kp.x)
            maxY = max(maxY, kp.y)
            confSum += kp.confidence
        }
    }

    if (validCount < 3) {
        return floatArrayOf(0f, 0f, 100f, 100f, 0f)
    }

    val width = maxX - minX
    val height = maxY - minY
    if (width < minPixel || height < minPixel) {
        return floatArrayOf(0f, 0f, 100f, 100f, 0f)
    }

    val cx = (maxX + minX) * 0.5f
    val cy = (maxY + minY) * 0.5f
    val scaledW = width * rescale
    val scaledH = height * rescale

    return floatArrayOf(
        cx - scaledW * 0.5f,
        cy - scaledH * 0.5f,
        cx + scaledW * 0.5f,
        cy + scaledH * 0.5f,
        confSum / validCount
    )
}

/**
 * Procedural pose estimator that generates a realistic animated walking + waving 2D & 3D
 * skeleton when no MediaPipe `.task` model file is present or during offline demo/testing mode.
 */
class SyntheticWalkPoseEstimator(
    override val bodyType: BodyType = BodyType.BODY25
) : PoseEstimator {

    private var frameCounter: Long = 0L

    override fun estimateBitmap(bitmap: Bitmap, timestampMs: Long): PoseDetectionResult {
        val width = bitmap.width.takeIf { it > 0 } ?: DEFAULT_WIDTH
        val height = bitmap.height.takeIf { it > 0 } ?: DEFAULT_HEIGHT
        return estimateFrame(width, height, timestampMs)
    }

    /**
     * Pure-JVM entry point that synthesizes a single frame for the given image dimensions
     * and timestamp without requiring an Android [Bitmap].
     */
    fun estimateFrame(
        imgWidth: Int = DEFAULT_WIDTH,
        imgHeight: Int = DEFAULT_HEIGHT,
        timestampMs: Long = 0L
    ): PoseDetectionResult {
        val startNs = System.nanoTime()
        val effectiveTimeMs = if (timestampMs > 0L) {
            timestampMs
        } else {
            val t = frameCounter * 33L
            frameCounter++
            t
        }

        val timeSec = effectiveTimeMs / 1000.0
        val body25World = generateAnimatedBody25(timeSec)

        val joints3D: List<Keypoint3D> = when (bodyType) {
            BodyType.BODY25 -> body25World
            BodyType.BODY15 -> body25World.subList(0, 15)
            BodyType.SMPL -> SkeletonConfig.body25ToSmpl24(body25World)
            BodyType.MEDIAPIPE33 -> body25ToMediaPipe33(body25World)
            else -> SkeletonConfig.generateNeutralTPose3D(bodyType)
        }

        val joints2D = project3DTo2D(joints3D, imgWidth, imgHeight)
        val bbox = bboxFromKeypoints(joints2D)

        val person2D = PersonKeypoints2D(
            personId = 0,
            bbox = bbox,
            keypoints = joints2D,
            bodyType = bodyType
        )
        val person3D = PersonKeypoints3D(
            personId = 0,
            keypoints = joints3D,
            bodyType = bodyType
        )
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        return PoseDetectionResult(
            persons2D = listOf(person2D),
            persons3D = listOf(person3D),
            inferenceTimeMs = elapsedMs
        )
    }

    override fun close() {
        frameCounter = 0L
    }

    private fun generateAnimatedBody25(timeSec: Double): List<Keypoint3D> {
        val base = SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25)
        val walkPhase = (2.0 * PI * 1.15 * timeSec).toFloat()
        val wavePhase = (2.0 * PI * 2.10 * timeSec).toFloat()

        // Vertical gait bounce and gentle lateral pelvis sway
        val bobY = 0.028f * abs(sin(walkPhase))
        val swayX = 0.032f * sin(walkPhase)
        val torsoTwistZ = 0.025f * sin(walkPhase)

        val midHip = Keypoint3D(
            x = base[8].x + swayX,
            y = base[8].y + bobY,
            z = base[8].z,
            confidence = 0.98f
        )
        val neck = Keypoint3D(
            x = base[1].x + swayX * 0.6f,
            y = base[1].y + bobY,
            z = base[1].z + 0.02f,
            confidence = 0.98f
        )

        // Head follows neck with a slight lively nod
        val headBob = 0.01f * sin(walkPhase * 2f)
        fun shiftHead(idx: Int): Keypoint3D {
            val dx = base[idx].x - base[1].x
            val dy = base[idx].y - base[1].y
            val dz = base[idx].z - base[1].z
            return Keypoint3D(
                x = neck.x + dx,
                y = neck.y + dy + headBob,
                z = neck.z + dz,
                confidence = 0.95f
            )
        }

        val nose = shiftHead(0)
        val rEye = shiftHead(15)
        val lEye = shiftHead(16)
        val rEar = shiftHead(17)
        val lEar = shiftHead(18)

        // Shoulders with counter-rotation
        val rShoulder = Keypoint3D(
            x = neck.x - 0.145f,
            y = neck.y,
            z = neck.z - torsoTwistZ,
            confidence = 0.97f
        )
        val lShoulder = Keypoint3D(
            x = neck.x + 0.145f,
            y = neck.y,
            z = neck.z + torsoTwistZ,
            confidence = 0.97f
        )

        // Hips
        val rHip = Keypoint3D(
            x = midHip.x - 0.106f,
            y = midHip.y,
            z = midHip.z + torsoTwistZ * 0.5f,
            confidence = 0.97f
        )
        val lHip = Keypoint3D(
            x = midHip.x + 0.106f,
            y = midHip.y,
            z = midHip.z - torsoTwistZ * 0.5f,
            confidence = 0.97f
        )

        // 2-link sagittal-plane walking legs
        val thighLen = 0.438f
        val shinLen = 0.406f

        fun computeLeg(hip: Keypoint3D, phase: Float): LegJoints {
            val hipAngle = 0.42f * sin(phase) // positive = thigh swings forward (+Z)
            val kneeBend = 0.15f + 0.48f * max(0f, -cos(phase)) // bends during swing phase
            val shinAngle = hipAngle - kneeBend

            val knee = Keypoint3D(
                x = hip.x,
                y = hip.y - thighLen * cos(hipAngle),
                z = hip.z + thighLen * sin(hipAngle),
                confidence = 0.96f
            )
            val ankle = Keypoint3D(
                x = knee.x,
                y = max(0.06f, knee.y - shinLen * cos(shinAngle)),
                z = knee.z + shinLen * sin(shinAngle),
                confidence = 0.94f
            )
            val footY = max(0f, ankle.y - 0.065f)
            val bigToe = Keypoint3D(ankle.x, footY, ankle.z + 0.165f, 0.90f)
            val smallToe = Keypoint3D(
                ankle.x + if (hip.x >= midHip.x) 0.036f else -0.036f,
                footY,
                ankle.z + 0.150f,
                0.88f
            )
            val heel = Keypoint3D(ankle.x, footY, ankle.z - 0.044f, 0.90f)
            return LegJoints(knee, ankle, bigToe, smallToe, heel)
        }

        val rLeg = computeLeg(rHip, walkPhase)
        val lLeg = computeLeg(lHip, walkPhase + PI.toFloat())

        // Left arm: natural walking counter-swing hanging downward
        val upperArmLen = 0.282f
        val forearmLen = 0.258f
        val lArmSwing = 0.38f * sin(walkPhase) // swings forward when right leg is forward
        val lElbowBend = 0.28f + 0.15f * max(0f, lArmSwing)
        val lForearmAngle = lArmSwing + lElbowBend
        val lElbow = Keypoint3D(
            x = lShoulder.x + 0.04f,
            y = lShoulder.y - upperArmLen * cos(lArmSwing),
            z = lShoulder.z + upperArmLen * sin(lArmSwing),
            confidence = 0.95f
        )
        val lWrist = Keypoint3D(
            x = lElbow.x + 0.02f,
            y = lElbow.y - forearmLen * cos(lForearmAngle),
            z = lElbow.z + forearmLen * sin(lForearmAngle),
            confidence = 0.93f
        )

        // Right arm: raised friendly wave
        val rUpperElev = 0.35f // angled slightly above horizontal to the right (-X)
        val rElbow = Keypoint3D(
            x = rShoulder.x - upperArmLen * cos(rUpperElev),
            y = rShoulder.y + upperArmLen * sin(rUpperElev),
            z = rShoulder.z + 0.06f,
            confidence = 0.96f
        )
        val waveTilt = 0.42f * sin(wavePhase)
        val rWrist = Keypoint3D(
            x = rElbow.x - forearmLen * sin(waveTilt),
            y = rElbow.y + forearmLen * cos(waveTilt),
            z = rElbow.z + 0.08f,
            confidence = 0.94f
        )

        return listOf(
            nose,           // 0: Nose
            neck,           // 1: Neck
            rShoulder,      // 2: RShoulder
            rElbow,         // 3: RElbow
            rWrist,         // 4: RWrist
            lShoulder,      // 5: LShoulder
            lElbow,         // 6: LElbow
            lWrist,         // 7: LWrist
            midHip,         // 8: MidHip
            rHip,           // 9: RHip
            rLeg.knee,      // 10: RKnee
            rLeg.ankle,     // 11: RAnkle
            lHip,           // 12: LHip
            lLeg.knee,      // 13: LKnee
            lLeg.ankle,     // 14: LAnkle
            rEye,           // 15: REye
            lEye,           // 16: LEye
            rEar,           // 17: REar
            lEar,           // 18: LEar
            lLeg.bigToe,    // 19: LBigToe
            lLeg.smallToe,  // 20: LSmallToe
            lLeg.heel,      // 21: LHeel
            rLeg.bigToe,    // 22: RBigToe
            rLeg.smallToe,  // 23: RSmallToe
            rLeg.heel       // 24: RHeel
        )
    }

    private fun body25ToMediaPipe33(body25: List<Keypoint3D>): List<Keypoint3D> {
        val nose = body25[0]
        val lEye = body25[16]
        val rEye = body25[15]
        val lWrist = body25[7]
        val rWrist = body25[4]
        return listOf(
            nose,                                                               // 0: Nose
            Keypoint3D(lEye.x - 0.012f, lEye.y, lEye.z + 0.003f, 0.93f),        // 1: LEyeInner
            lEye,                                                               // 2: LEye
            Keypoint3D(lEye.x + 0.013f, lEye.y, lEye.z - 0.005f, 0.93f),        // 3: LEyeOuter
            Keypoint3D(rEye.x + 0.012f, rEye.y, rEye.z + 0.003f, 0.93f),        // 4: REyeInner
            rEye,                                                               // 5: REye
            Keypoint3D(rEye.x - 0.013f, rEye.y, rEye.z - 0.005f, 0.93f),        // 6: REyeOuter
            body25[18],                                                         // 7: LEar
            body25[17],                                                         // 8: REar
            Keypoint3D(nose.x + 0.022f, nose.y - 0.04f, nose.z - 0.008f, 0.92f),// 9: MouthLeft
            Keypoint3D(nose.x - 0.022f, nose.y - 0.04f, nose.z - 0.008f, 0.92f),// 10: MouthRight
            body25[5],                                                          // 11: LShoulder
            body25[2],                                                          // 12: RShoulder
            body25[6],                                                          // 13: LElbow
            body25[3],                                                          // 14: RElbow
            lWrist,                                                             // 15: LWrist
            rWrist,                                                             // 16: RWrist
            Keypoint3D(lWrist.x + 0.04f, lWrist.y - 0.05f, lWrist.z - 0.02f, 0.88f), // 17: LPinky
            Keypoint3D(rWrist.x - 0.04f, rWrist.y + 0.05f, rWrist.z - 0.02f, 0.88f), // 18: RPinky
            Keypoint3D(lWrist.x + 0.05f, lWrist.y - 0.06f, lWrist.z + 0.02f, 0.88f), // 19: LIndex
            Keypoint3D(rWrist.x - 0.05f, rWrist.y + 0.06f, rWrist.z + 0.02f, 0.88f), // 20: RIndex
            Keypoint3D(lWrist.x + 0.02f, lWrist.y - 0.03f, lWrist.z + 0.04f, 0.88f), // 21: LThumb
            Keypoint3D(rWrist.x - 0.02f, rWrist.y + 0.03f, rWrist.z + 0.04f, 0.88f), // 22: RThumb
            body25[12],                                                         // 23: LHip
            body25[9],                                                          // 24: RHip
            body25[13],                                                         // 25: LKnee
            body25[10],                                                         // 26: RKnee
            body25[14],                                                         // 27: LAnkle
            body25[11],                                                         // 28: RAnkle
            body25[21],                                                         // 29: LHeel
            body25[24],                                                         // 30: RHeel
            body25[19],                                                         // 31: LFootIndex
            body25[22]                                                          // 32: RFootIndex
        )
    }

    private fun project3DTo2D(
        joints3D: List<Keypoint3D>,
        imgWidth: Int,
        imgHeight: Int
    ): List<Keypoint2D> {
        val focal = min(imgWidth, imgHeight) * 1.15f
        val cx = imgWidth * 0.5f
        val cy = imgHeight * 0.52f
        val cameraDistance = 2.75f
        val bodyCenterY = 0.88f

        return joints3D.map { kp ->
            val depth = max(0.5f, cameraDistance - kp.z)
            val u = (cx + focal * (kp.x / depth)).coerceIn(0f, imgWidth.toFloat())
            val v = (cy - focal * ((kp.y - bodyCenterY) / depth)).coerceIn(0f, imgHeight.toFloat())
            Keypoint2D(x = u, y = v, confidence = kp.confidence)
        }
    }

    private data class LegJoints(
        val knee: Keypoint3D,
        val ankle: Keypoint3D,
        val bigToe: Keypoint3D,
        val smallToe: Keypoint3D,
        val heel: Keypoint3D
    )

    companion object {
        private const val DEFAULT_WIDTH = 640
        private const val DEFAULT_HEIGHT = 480
    }
}
