package com.smitnk.easymocap.core.fitting

import com.smitnk.easymocap.core.smpl.loadSyntheticSmplModel
import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.camera.CameraUtils
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.math.Vec3
import com.smitnk.easymocap.core.smpl.SmplParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.sin
import kotlin.math.sqrt

class SmplOptimizerTest {

    private fun euclideanDistance(a: FloatArray, b: FloatArray): Float {
        var sum = 0.0
        for (i in 0 until 3) {
            val d = a[i].toDouble() - b[i].toDouble()
            sum += d * d
        }
        return sqrt(sum).toFloat()
    }

    @Test
    fun fitTo3DKeypoints_shiftedRotatedArmPose_reducesLossOver70PercentAndRecoversThWithin5cm() {
        val model = loadSyntheticSmplModel()
        val optimizer = SmplOptimizer(model = model)

        val gtPoses = FloatArray(69)
        // Left shoulder (joint 16 -> poses index 45..47) and right shoulder (joint 17 -> 48..50)
        gtPoses[45] = 0.45f
        gtPoses[47] = -0.35f
        gtPoses[48] = -0.40f
        gtPoses[50] = 0.30f
        // Left elbow (joint 18 -> 51..53)
        gtPoses[52] = -0.50f

        val gtParams = SmplParams(
            id = 0,
            rh = floatArrayOf(0.05f, 0.25f, -0.05f),
            th = floatArrayOf(0.45f, -0.25f, 1.15f),
            poses = gtPoses,
            shapes = FloatArray(10)
        )
        val targetJoints = model.forward(gtParams).joints3d

        val initParams = SmplParams()
        val initJoints = model.forward(initParams).joints3d
        val initialLoss3D = LossFactory.loss3D(initJoints, targetJoints, optimizer.weights.k3d)

        val result = optimizer.fitTo3DKeypoints(
            targetSmpl24 = targetJoints,
            initParams = initParams,
            maxIters = 40,
            lr = 0.08f
        )

        val fittedJoints = model.forward(result.params).joints3d
        val finalLoss3D = LossFactory.loss3D(fittedJoints, targetJoints, optimizer.weights.k3d)
        val reductionRatio = 1f - (finalLoss3D / initialLoss3D)

        assertTrue(
            "Expected > 70% reduction in loss3D, got ${(reductionRatio * 100f)}% " +
                "(initial=$initialLoss3D, final=$finalLoss3D)",
            reductionRatio > 0.70f
        )

        val thErrorMeters = euclideanDistance(result.params.th, gtParams.th)
        assertTrue(
            "Expected recovered Th within 0.05m (5cm), got ${thErrorMeters}m " +
                "(pred=${result.params.th.contentToString()}, gt=${gtParams.th.contentToString()})",
            thErrorMeters < 0.05f
        )
        assertTrue("Expected at least 1 optimization iteration", result.iterations > 0)
    }

    @Test
    fun smoothSequence_noisyTrajectory_reducesJitterSignificantly() {
        val optimizer = SmplOptimizer(loadSyntheticSmplModel())
        val numFrames = 21

        // Smooth linear drift + alternating high-frequency jitter on Th, Rh, and poses
        val noisyFrames = List(numFrames) { t ->
            val jitter = if (t % 2 == 0) 0.12f else -0.12f
            val poses = FloatArray(69)
            poses[45] = 0.2f * sin(t * 0.25).toFloat() + jitter * 1.5f
            poses[51] = -0.3f + jitter * 1.2f
            SmplParams(
                id = 0,
                rh = floatArrayOf(0f, 0.1f * t / numFrames + jitter * 0.8f, 0f),
                th = floatArrayOf(0.05f * t + jitter, -0.1f + jitter * 0.5f, 2.0f + jitter),
                poses = poses,
                shapes = FloatArray(10)
            )
        }

        val smoothed = optimizer.smoothSequence(noisyFrames, windowSize = 5)
        assertEquals(noisyFrames.size, smoothed.size)

        fun computeJitter(seq: List<SmplParams>): Double {
            var acc = 0.0
            for (t in 1 until seq.size - 1) {
                for (i in 0 until 3) {
                    val dTh = seq[t].th[i] - 0.5 * (seq[t - 1].th[i] + seq[t + 1].th[i])
                    val dRh = seq[t].rh[i] - 0.5 * (seq[t - 1].rh[i] + seq[t + 1].rh[i])
                    acc += dTh * dTh + dRh * dRh
                }
                for (i in seq[t].poses.indices) {
                    val dPose = seq[t].poses[i] - 0.5 * (seq[t - 1].poses[i] + seq[t + 1].poses[i])
                    acc += dPose * dPose
                }
            }
            return acc
        }

        val rawJitter = computeJitter(noisyFrames)
        val smoothJitter = computeJitter(smoothed)

        assertTrue(
            "Expected smoothed jitter ($smoothJitter) to be significantly smaller than raw jitter ($rawJitter)",
            smoothJitter < rawJitter * 0.35
        )
    }

    @Test
    fun lossFactory_metrics_behaveConsistently() {
        val model = loadSyntheticSmplModel()
        val cam = CameraParams.defaultMonocular(width = 1280, height = 720, fovDeg = 60f)

        val paramsA = SmplParams(
            rh = floatArrayOf(0f, 0.1f, 0f),
            th = floatArrayOf(0f, 0f, 2.5f),
            poses = FloatArray(69).also { it[45] = 0.3f },
            shapes = FloatArray(10).also { it[0] = 0.5f }
        )
        val jointsA = model.forward(paramsA).joints3d

        // Exact match produces zero 3D and 2D loss
        assertEquals(0f, LossFactory.loss3D(jointsA, jointsA, 100f), 1e-6f)

        val projected2D = jointsA.map { j ->
            val uv = CameraUtils.projectPoint(cam, Vec3(j.x, j.y, j.z))
            Keypoint2D(uv.x, uv.y, confidence = 1f)
        }
        assertEquals(0f, LossFactory.loss2D(jointsA, cam, projected2D, 10f), 1e-4f)

        // Perturbed 2D target produces positive reprojection loss
        val shifted2D = projected2D.map { Keypoint2D(it.x + 15f, it.y - 10f, it.confidence) }
        assertTrue(LossFactory.loss2D(jointsA, cam, shifted2D, 10f) > 0f)

        // Pose and shape regularization
        assertEquals(0.09f * 0.1f, LossFactory.lossRegPoses(paramsA.poses, 0.1f), 1e-5f)
        assertEquals(0.25f * 0.1f, LossFactory.lossRegShapes(paramsA.shapes, 0.1f), 1e-5f)

        // Temporal smoothness: identical frames => 0; pi vs -pi root rotation => near 0 (SO(3) invariance)
        val weights = FittingWeights()
        assertEquals(0f, LossFactory.lossSmoothTemporal(paramsA, paramsA, weights), 1e-6f)

        val piPos = SmplParams(rh = floatArrayOf(0f, PI.toFloat(), 0f))
        val piNeg = SmplParams(rh = floatArrayOf(0f, -PI.toFloat(), 0f))
        assertTrue(
            "Rotation-matrix smoothness should be invariant to +/-pi axis-angle wrap",
            LossFactory.lossSmoothTemporal(piPos, piNeg, weights) < 1e-4f
        )
    }

    @Test
    fun fitSequence3D_warmStartsAcrossFrames() {
        val model = loadSyntheticSmplModel()
        val optimizer = SmplOptimizer(model = model)

        val gtFrames = List(3) { t ->
            SmplParams(
                rh = floatArrayOf(0f, 0.1f * t, 0f),
                th = floatArrayOf(0.2f + 0.1f * t, 0f, 1.5f),
                poses = FloatArray(69),
                shapes = FloatArray(10)
            )
        }
        val targets = gtFrames.map { model.forward(it).joints3d }

        val fitted = optimizer.fitSequence3D(targets, maxItersPerFrame = 20)
        assertEquals(gtFrames.size, fitted.size)

        for (t in gtFrames.indices) {
            val thErr = euclideanDistance(fitted[t].th, gtFrames[t].th)
            assertTrue("Frame $t Th error too large: ${thErr}m", thErr < 0.08f)
        }
    }
}
