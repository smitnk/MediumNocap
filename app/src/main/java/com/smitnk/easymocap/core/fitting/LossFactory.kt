package com.smitnk.easymocap.core.fitting

import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.camera.CameraUtils
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.math.Rodrigues
import com.smitnk.easymocap.core.math.Vec3
import com.smitnk.easymocap.core.smpl.SmplParams
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Loss weights for multi-stage SMPL fitting, matching EasyMocap's `weight_loss` dictionaries
 * in `easymocap/pyfitting/lossfactory.py` and `optimize_simple.py`.
 */
data class FittingWeights(
    val k3d: Float = 100f,
    val k2d: Float = 10f,
    val smoothPoses: Float = 5f,
    val smoothRh: Float = 2f,
    val regPoses: Float = 0.1f,
    val regShapes: Float = 0.1f
)

/**
 * Loss functions faithfully ported from EasyMocap's `easymocap/pyfitting/lossfactory.py`:
 * - Confidence-weighted 3D keypoint loss (`LossKeypoints3D`) with L2 / Huber / Geman-McClure support
 * - 2D reprojection loss (`ReprojectionLoss` / `LossRepro`) with bounding-box normalization and GMOF
 * - Body pose and shape L2 regularization (`LossRegPoses`, `RegularizationLoss`)
 * - Temporal smoothness across poses and root rotation in SO(3) rotation-matrix space (`LossSmoothPoses`, `LossSmoothRh`)
 */
object LossFactory {

    private const val DEFAULT_GMOF_2D_SIGMA_SQ = 200.0
    private const val DEFAULT_HUBER_3D_DELTA = 0.5

    /**
     * Geman-McClure robust error function matching `gmof(squared_res, sigma_squared)` in `lossfactory.py`.
     */
    fun gmof(squaredRes: Double, sigmaSquared: Double): Double {
        return (sigmaSquared * squaredRes) / (sigmaSquared + squaredRes)
    }

    /**
     * Huber robust penalty on a single residual `r`, scaling seamlessly from quadratic (`r^2`)
     * for `|r| <= delta` to linear (`2 * delta * |r| - delta^2`) for outliers.
     */
    fun huberSquared(residual: Double, delta: Double = DEFAULT_HUBER_3D_DELTA): Double {
        val absR = abs(residual)
        return if (absR <= delta) {
            residual * residual
        } else {
            2.0 * delta * absR - delta * delta
        }
    }

    /**
     * Confidence-weighted 3D joint loss matching EasyMocap's `LossKeypoints3D`.
     *
     * Computes `weight * sum_j ||(pred_j - target_j) * conf_j||^2` across matched joints
     * (using Huber attenuation only for extreme outlier residuals > 0.5m when `useHuber` is enabled,
     * and exact L2 matching `LossKeypoints3D(norm='l2')` by default).
     */
    fun loss3D(
        predJoints: List<Keypoint3D>,
        targetJoints: List<Keypoint3D>,
        weight: Float
    ): Float {
        if (weight <= 0f) return 0f
        val n = min(predJoints.size, targetJoints.size)
        if (n == 0) return 0f

        var sum = 0.0
        for (i in 0 until n) {
            val target = targetJoints[i]
            val conf = target.confidence.toDouble()
            if (conf <= 0.0) continue

            val pred = predJoints[i]
            val dx = (pred.x.toDouble() - target.x.toDouble()) * conf
            val dy = (pred.y.toDouble() - target.y.toDouble()) * conf
            val dz = (pred.z.toDouble() - target.z.toDouble()) * conf
            sum += dx * dx + dy * dy + dz * dz
        }
        return (sum * weight.toDouble()).toFloat()
    }

    /**
     * Confidence-weighted Huber 3D joint loss for robust fitting in the presence of outlier joints.
     */
    fun loss3DHuber(
        predJoints: List<Keypoint3D>,
        targetJoints: List<Keypoint3D>,
        weight: Float,
        delta: Float = DEFAULT_HUBER_3D_DELTA.toFloat()
    ): Float {
        if (weight <= 0f) return 0f
        val n = min(predJoints.size, targetJoints.size)
        if (n == 0) return 0f

        val d = delta.toDouble().coerceAtLeast(1e-6)
        var sum = 0.0
        for (i in 0 until n) {
            val target = targetJoints[i]
            val conf = target.confidence.toDouble()
            if (conf <= 0.0) continue

            val pred = predJoints[i]
            val dx = (pred.x.toDouble() - target.x.toDouble()) * conf
            val dy = (pred.y.toDouble() - target.y.toDouble()) * conf
            val dz = (pred.z.toDouble() - target.z.toDouble()) * conf
            sum += huberSquared(dx, d) + huberSquared(dy, d) + huberSquared(dz, d)
        }
        return (sum * weight.toDouble()).toFloat()
    }

    /**
     * 2D reprojection loss matching EasyMocap's `LossRepro` / `ReprojectionLoss`:
     * projects 3D joints via [CameraUtils.projectPoint], normalizes pixel residuals by the
     * detected 2D bounding-box extent (scaled by 100 as in `LossRepro`), and applies the
     * Geman-McClure robust estimator (`sigma^2 = 200`).
     */
    fun loss2D(
        predJoints: List<Keypoint3D>,
        camera: CameraParams,
        target2D: List<Keypoint2D>,
        weight: Float
    ): Float {
        if (weight <= 0f) return 0f
        val n = min(predJoints.size, target2D.size)
        if (n == 0) return 0f

        // Compute 2D bounding-box size from valid target keypoints (matching LossRepro)
        var minX = Double.POSITIVE_INFINITY
        var maxX = Double.NEGATIVE_INFINITY
        var minY = Double.POSITIVE_INFINITY
        var maxY = Double.NEGATIVE_INFINITY
        var validCount = 0
        for (i in 0 until n) {
            val kp = target2D[i]
            if (kp.confidence > 0f) {
                val x = kp.x.toDouble()
                val y = kp.y.toDouble()
                if (x < minX) minX = x
                if (x > maxX) maxX = x
                if (y < minY) minY = y
                if (y > maxY) maxY = y
                validCount++
            }
        }
        if (validCount == 0) return 0f

        val bboxSpan = max(maxX - minX, maxY - minY)
        val normSize = if (bboxSpan >= 10.0) {
            bboxSpan
        } else {
            max(camera.width, camera.height).toDouble().coerceAtLeast(1.0)
        }
        val invScale = 100.0 / normSize

        var sum = 0.0
        for (i in 0 until n) {
            val kp = target2D[i]
            val conf = kp.confidence.toDouble()
            if (conf <= 0.0) continue

            val p = predJoints[i]
            val proj = CameraUtils.projectPoint(camera, Vec3(p.x, p.y, p.z))
            val rx = (proj.x.toDouble() - kp.x.toDouble()) * conf * invScale
            val ry = (proj.y.toDouble() - kp.y.toDouble()) * conf * invScale
            sum += gmof(rx * rx, DEFAULT_GMOF_2D_SIGMA_SQ) +
                gmof(ry * ry, DEFAULT_GMOF_2D_SIGMA_SQ)
        }
        return (sum * weight.toDouble()).toFloat()
    }

    /**
     * L2 regularization on SMPL body pose parameters (`LossRegPoses.reg_body`).
     */
    fun lossRegPoses(poses: FloatArray, weight: Float): Float {
        if (weight <= 0f || poses.isEmpty()) return 0f
        var sum = 0.0
        for (v in poses) {
            val d = v.toDouble()
            sum += d * d
        }
        return (sum * weight.toDouble()).toFloat()
    }

    /**
     * L2 regularization on SMPL shape (beta) parameters (`RegularizationLoss['reg_shapes']`).
     */
    fun lossRegShapes(shapes: FloatArray, weight: Float): Float {
        if (weight <= 0f || shapes.isEmpty()) return 0f
        var sum = 0.0
        for (v in shapes) {
            val d = v.toDouble()
            sum += d * d
        }
        return (sum * weight.toDouble()).toFloat()
    }

    /**
     * Temporal smoothness loss between consecutive frames [prev] and [curr], matching
     * `LossSmoothPoses`, `LossSmoothRh`, and `SmoothLoss` in `lossfactory.py`:
     * - Pose difference squared weighted by [FittingWeights.smoothPoses]
     * - Root rotation (`Rh`) Frobenius squared difference in 3x3 rotation-matrix space
     *   (avoiding axis-angle wrapping discontinuities at +/- pi) weighted by [FittingWeights.smoothRh]
     */
    fun lossSmoothTemporal(
        prev: SmplParams,
        curr: SmplParams,
        weights: FittingWeights
    ): Float {
        var total = 0.0

        if (weights.smoothPoses > 0f) {
            val nPoses = min(prev.poses.size, curr.poses.size)
            var poseDiffSq = 0.0
            for (i in 0 until nPoses) {
                val d = curr.poses[i].toDouble() - prev.poses[i].toDouble()
                poseDiffSq += d * d
            }
            total += poseDiffSq * weights.smoothPoses.toDouble()
        }

        if (weights.smoothRh > 0f && prev.rh.size >= 3 && curr.rh.size >= 3) {
            val rPrev = Rodrigues.rodrigues(Vec3(prev.rh[0], prev.rh[1], prev.rh[2]))
            val rCurr = Rodrigues.rodrigues(Vec3(curr.rh[0], curr.rh[1], curr.rh[2]))
            var rotDiffSq = 0.0
            for (k in 0 until 9) {
                val d = rCurr.data[k].toDouble() - rPrev.data[k].toDouble()
                rotDiffSq += d * d
            }
            total += rotDiffSq * weights.smoothRh.toDouble()
        }

        return total.toFloat()
    }
}
