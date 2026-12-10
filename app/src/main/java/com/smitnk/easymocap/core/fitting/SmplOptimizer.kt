package com.smitnk.easymocap.core.fitting

import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.math.Mat3
import com.smitnk.easymocap.core.math.Rodrigues
import com.smitnk.easymocap.core.math.SvdSolver
import com.smitnk.easymocap.core.math.Vec3
import com.smitnk.easymocap.core.math.matMul
import com.smitnk.easymocap.core.smpl.LbsKinematics
import com.smitnk.easymocap.core.smpl.SmplBodyModel
import com.smitnk.easymocap.core.smpl.SmplParams
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * Output of a single-frame SMPL fitting optimization pass.
 */
data class OptimizationResult(
    val params: SmplParams,
    val finalLoss: Float,
    val iterations: Int
)

/**
 * Body-only fit using EasyMocap's shared limb-length shape stage and staged 3D joint objective.
 * Android uses finite derivatives of its 24-joint model with a bounded L-BFGS line search.
 */
class SmplOptimizer(
    val model: SmplBodyModel,
    val weights: FittingWeights = FittingWeights()
) {
    fun fitTo3DKeypoints(
        targetSmpl24: List<Keypoint3D>,
        initParams: SmplParams = SmplParams(),
        maxIters: Int = 40,
        lr: Float = 0.08f
    ): OptimizationResult {
        val params = initParams.copyParams()
        if (maxIters <= 0) return OptimizationResult(params, evaluateLoss(params, targetSmpl24, null), 0)
        val shapes = fitSharedShape(listOf(targetSmpl24), params.shapes)
        return fitFrame(params.copy(shapes = shapes), targetSmpl24, null, maxIters, lr)
    }

    /** Fits one shape per track and fits global alignment and body pose to each observed frame. */
    fun fitSequence3D(
        framesSmpl24: List<List<Keypoint3D>>,
        maxItersPerFrame: Int = 25,
        onFrame: () -> Unit = {}
    ): List<SmplParams> {
        if (framesSmpl24.isEmpty()) return emptyList()
        val shapes = fitSharedShape(framesSmpl24, FloatArray(SmplParams.NUM_SHAPES))
        val results = ArrayList<SmplParams>(framesSmpl24.size)
        for (frame in framesSmpl24) {
            onFrame()
            val previous = results.lastOrNull()
            val initial = previous?.copyParams() ?: SmplParams(shapes = shapes.copyOf())
            results.add(fitFrame(initial, frame, previous, maxItersPerFrame, 1f).params)
        }
        return results
    }

    /**
     * Applies a symmetric Gaussian-weighted moving-window temporal smoother to a sequence
     * of [SmplParams], matching `SmoothPoses` (edge-padded window) and `SmoothRealtime`
     * (rotation-matrix averaging for `Rh` with SVD projection onto SO(3)) from
     * `myeasymocap/operations/smooth.py` and `optimize_simple.py`.
     */
    fun smoothSequence(
        frames: List<SmplParams>,
        windowSize: Int = 5
    ): List<SmplParams> {
        if (frames.size <= 1 || windowSize <= 1) {
            return frames.map { it.copyParams() }
        }

        val half = max(1, windowSize / 2)
        val kernelSize = 2 * half + 1
        val sigma = max(windowSize / 3.0, 1.0)
        val kernel = DoubleArray(kernelSize)
        var kernelSum = 0.0
        for (k in -half..half) {
            val w = exp(-0.5 * (k.toDouble() / sigma).pow(2.0))
            kernel[k + half] = w
            kernelSum += w
        }
        for (i in kernel.indices) {
            kernel[i] /= kernelSum
        }

        val lastIdx = frames.lastIndex
        // Precompute 3x3 rotation matrices for all frames' root rotations (Rh)
        val rotMats = Array(frames.size) { t ->
            val rh = frames[t].rh
            Rodrigues.rodrigues(Vec3(rh[0], rh[1], rh[2]))
        }

        return List(frames.size) { t ->
            val src = frames[t]
            val smoothTh = FloatArray(src.th.size)
            val smoothPoses = FloatArray(src.poses.size)
            val smoothShapes = FloatArray(src.shapes.size)
            val accumRot = Array(3) { DoubleArray(3) }

            for (offset in -half..half) {
                val w = kernel[offset + half]
                val idx = (t + offset).coerceIn(0, lastIdx)
                val f = frames[idx]

                for (i in smoothTh.indices) {
                    smoothTh[i] += (f.th[i] * w).toFloat()
                }
                for (i in smoothPoses.indices) {
                    smoothPoses[i] += (f.poses[i] * w).toFloat()
                }
                for (i in smoothShapes.indices) {
                    smoothShapes[i] += (f.shapes[i] * w).toFloat()
                }

                val rData = rotMats[idx].data
                accumRot[0][0] += rData[0] * w
                accumRot[0][1] += rData[1] * w
                accumRot[0][2] += rData[2] * w
                accumRot[1][0] += rData[3] * w
                accumRot[1][1] += rData[4] * w
                accumRot[1][2] += rData[5] * w
                accumRot[2][0] += rData[6] * w
                accumRot[2][1] += rData[7] * w
                accumRot[2][2] += rData[8] * w
            }

            val projectedRot = closestRotationSvd(accumRot)
            val smoothRhVec = Rodrigues.rotationMatrixToVec(projectedRot)
            val smoothRh = floatArrayOf(smoothRhVec.x, smoothRhVec.y, smoothRhVec.z)

            SmplParams(
                id = src.id,
                rh = smoothRh,
                th = smoothTh,
                poses = smoothPoses,
                shapes = smoothShapes
            )
        }
    }

    private fun fitSharedShape(frames: List<List<Keypoint3D>>, initial: FloatArray): FloatArray {
        val parents = LbsKinematics.SMPL_PARENTS
        val weightByLimb = DoubleArray(parents.size)
        val lengthByLimb = DoubleArray(parents.size)
        for (frame in frames) {
            for (joint in 1 until min(frame.size, parents.size)) {
                val a = frame[parents[joint]]
                val b = frame[joint]
                val confidence = min(a.confidence, b.confidence).toDouble()
                if (confidence <= 0.05) continue
                val length = Vec3(a.x - b.x, a.y - b.y, a.z - b.z).norm()
                if (!length.isFinite()) continue
                weightByLimb[joint] += confidence
                lengthByLimb[joint] += confidence * length
            }
        }
        val observed = (1 until parents.size).filter { weightByLimb[it] > 0.0 }
        if (observed.isEmpty()) return initial.copyOf()

        val shape = DoubleArray(initial.size) { initial[it].toDouble() }
        LimitedMemoryBfgs.minimize(shape, maxIterations = 10) { candidate ->
            val values = FloatArray(candidate.size) { candidate[it].toFloat() }
            val restJoints = model.getRestJoints(values)
            var loss = LossFactory.lossRegShapes(values, weights.regShapes).toDouble()
            for (joint in observed) {
                val weight = weightByLimb[joint]
                val targetLength = lengthByLimb[joint] / weight
                val length = (restJoints[joint] - restJoints[parents[joint]]).norm()
                val error = length - targetLength
                loss += weights.k3d * (weight / frames.size) * error * error
            }
            loss
        }
        return FloatArray(shape.size) { shape[it].toFloat() }
    }

    private fun fitFrame(
        params: SmplParams,
        target: List<Keypoint3D>,
        previous: SmplParams?,
        maxIterations: Int,
        initialStep: Float
    ): OptimizationResult {
        if (maxIterations <= 0 || target.none { it.confidence > 0f }) {
            return OptimizationResult(params, evaluateLoss(params, target, previous), 0)
        }

        // As in the upstream body pipeline, solve global alignment before exposing body pose.
        val predicted = model.forwardJoints(params)
        var weight = 0f
        var correction = Vec3.ZERO
        for (joint in 0 until min(predicted.size, target.size)) {
            val observed = target[joint]
            val current = predicted[joint]
            val confidence = observed.confidence * observed.confidence
            if (confidence <= 0f) continue
            correction += Vec3(observed.x - current.x, observed.y - current.y, observed.z - current.z) * confidence
            weight += confidence
        }
        if (weight > 0f) {
            params.th[0] += correction.x / weight
            params.th[1] += correction.y / weight
            params.th[2] += correction.z / weight
        }

        val rigidIterations = max(1, maxIterations / 3)
        val rigid = optimize(params, target, previous, false, rigidIterations, initialStep.toDouble())
        val pose = optimize(
            params, target, previous, true,
            maxIterations - rigidIterations, 1.0
        )
        return OptimizationResult(params, evaluateLoss(params, target, previous), rigid + pose)
    }

    private fun optimize(
        params: SmplParams,
        target: List<Keypoint3D>,
        previous: SmplParams?,
        includePose: Boolean,
        iterations: Int,
        step: Double
    ): Int {
        if (iterations == 0) return 0
        val poses = if (includePose) observablePoseIndices(params.poses, target) else emptyList()
        val variables = params.th.map(Float::toDouble) + params.rh.map(Float::toDouble) +
            poses.map { params.poses[it].toDouble() }
        val values = variables.toDoubleArray()
        fun apply(candidate: DoubleArray) {
            for (axis in 0..2) {
                params.th[axis] = candidate[axis].toFloat()
                params.rh[axis] = candidate[axis + 3].toFloat()
            }
            poses.forEachIndexed { index, pose -> params.poses[pose] = candidate[index + 6].toFloat() }
        }
        val count = LimitedMemoryBfgs.minimize(values, iterations, step) { candidate ->
            apply(candidate)
            evaluateLoss(params, target, previous).toDouble()
        }
        apply(values)
        return count
    }

    private fun observablePoseIndices(poses: FloatArray, target: List<Keypoint3D>): List<Int> {
        val parents = LbsKinematics.SMPL_PARENTS
        val active = BooleanArray(parents.size)
        for (joint in 1 until min(parents.size, target.size)) {
            if (target[joint].confidence <= 0f) continue
            var ancestor = parents[joint]
            while (ancestor > 0 && !active[ancestor]) {
                active[ancestor] = true
                ancestor = parents[ancestor]
            }
        }
        val poseOffset = if (poses.size == SmplParams.NUM_FULL_POSES) 0 else 3
        return active.indices.filter { active[it] }.flatMap { joint ->
            List(3) { axis -> joint * 3 + axis - poseOffset }
        }
    }

    private fun evaluateLoss(
        params: SmplParams,
        target: List<Keypoint3D>,
        previous: SmplParams?
    ): Float {
        var loss = LossFactory.loss3D(model.forwardJoints(params), target, weights.k3d)
        loss += LossFactory.lossRegPoses(params.poses, weights.regPoses)
        if (previous != null) loss += LossFactory.lossSmoothTemporal(previous, params, weights)
        return loss
    }

    /**
     * Projects an arbitrary 3x3 matrix [m] to the nearest proper rotation matrix in SO(3) via SVD,
     * matching `_closest_rotation_svd` in `easymocap/pyfitting/optimize_simple.py`.
     */
    private fun closestRotationSvd(m: Array<DoubleArray>): Mat3 {
        val svd = SvdSolver.svd(m)
        val u = Array(3) { r -> svd.u[r].copyOf() }
        var r = matMul(u, svd.vt)
        val det = r[0][0] * (r[1][1] * r[2][2] - r[1][2] * r[2][1]) -
            r[0][1] * (r[1][0] * r[2][2] - r[1][2] * r[2][0]) +
            r[0][2] * (r[1][0] * r[2][1] - r[1][1] * r[2][0])
        if (det < 0.0) {
            for (row in 0 until 3) {
                u[row][2] = -u[row][2]
            }
            r = matMul(u, svd.vt)
        }
        return Mat3(
            floatArrayOf(
                r[0][0].toFloat(), r[0][1].toFloat(), r[0][2].toFloat(),
                r[1][0].toFloat(), r[1][1].toFloat(), r[1][2].toFloat(),
                r[2][0].toFloat(), r[2][1].toFloat(), r[2][2].toFloat()
            )
        )
    }
}
