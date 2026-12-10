package com.smitnk.easymocap.core.triangulation

import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.math.Vec3

/**
 * Robust multi-view triangulator with iterative outlier view rejection, faithfully ported from
 * EasyMocap's `myeasymocap/operations/iterative_triangulate.py` and `easymocap/mytools/triangulator.py`.
 *
 * @property maxReprojErrorPx Maximum allowed per-view reprojection error in pixels.
 * @property minViews Minimum number of valid views required for triangulation (must be >= 2).
 * @property minConf Minimum 2D keypoint confidence threshold.
 */
class IterativeTriangulator(
    val maxReprojErrorPx: Float = 25f,
    val minViews: Int = 2,
    val minConf: Float = 0.1f
) {

    /**
     * Triangulates a single 3D point robustly by iteratively dropping the view with the worst
     * reprojection error whenever any active view exceeds [maxReprojErrorPx], while keeping
     * at least [minViews] views.
     *
     * If greedy worst-view pruning still leaves an error above [maxReprojErrorPx] (e.g., when
     * a heavily weighted outlier distorts the initial DLT estimate), falls back to EasyMocap's
     * combinatorial consensus search (`remove_outjoint` in `iterative_triangulate.py`) over
     * subsets of size [minViews] and expands the best inlier set.
     */
    fun triangulateRobust(
        cameras: List<CameraParams>,
        observations: List<Keypoint2D>
    ): TriangulationResult {
        val effectiveMinViews = maxOf(2, minViews)
        val count = minOf(cameras.size, observations.size)
        val initialValid = ArrayList<Int>(count)
        for (i in 0 until count) {
            val obs = observations[i]
            if (obs.confidence >= minConf && obs.confidence > 0f && obs.x.isFinite() && obs.y.isFinite()) {
                initialValid.add(i)
            }
        }

        if (initialValid.size < effectiveMinViews) {
            return TriangulationResult(
                point = Keypoint3D(0f, 0f, 0f, 0f),
                reprojectionErrorPx = Float.POSITIVE_INFINITY,
                usedViews = initialValid.size
            )
        }

        val activeIndices = initialValid.toMutableList()
        var lastResult: TriangulationResult

        while (true) {
            val activeCameras = activeIndices.map { cameras[it] }
            val activeObs = activeIndices.map { observations[it] }
            lastResult = Triangulator.triangulatePoint(activeCameras, activeObs, minConf)

            if (lastResult.point.confidence <= 0f || !lastResult.reprojectionErrorPx.isFinite()) {
                break
            }

            val worldPt = Vec3(lastResult.point.x, lastResult.point.y, lastResult.point.z)
            var worstLocalIdx = -1
            var worstErr = -1f

            for (k in activeIndices.indices) {
                val idx = activeIndices[k]
                val err = Triangulator.reprojectionErrorPx(cameras[idx], worldPt, observations[idx])
                if (err > worstErr) {
                    worstErr = err
                    worstLocalIdx = k
                }
            }

            if (worstErr <= maxReprojErrorPx) {
                return lastResult
            }

            if (activeIndices.size <= effectiveMinViews) {
                break
            }

            activeIndices.removeAt(worstLocalIdx)
        }

        // Fallback: combinatorial consensus search matching EasyMocap's remove_outjoint
        if (initialValid.size > effectiveMinViews && initialValid.size <= MAX_COMBINATORIAL_VIEWS) {
            val consensus = findConsensusSubset(cameras, observations, initialValid, effectiveMinViews)
            if (consensus != null) {
                return consensus
            }
        }

        return lastResult.copy(
            point = Keypoint3D(
                lastResult.point.x,
                lastResult.point.y,
                lastResult.point.z,
                0f
            )
        )
    }

    /**
     * Robustly triangulates a full 3D skeleton across multi-view 2D keypoint detections.
     *
     * @param cameras Calibrated camera parameters for each view (`nViews`).
     * @param perViewKeypoints Per-view 2D keypoints structured as `[viewIndex][jointIndex]`.
     * @return Reconstructed 3D keypoints of length `nJoints`.
     */
    fun triangulateSkeletonRobust(
        cameras: List<CameraParams>,
        perViewKeypoints: List<List<Keypoint2D>>
    ): List<Keypoint3D> {
        val nViews = minOf(cameras.size, perViewKeypoints.size)
        if (nViews == 0) return emptyList()

        val nJoints = perViewKeypoints.take(nViews).maxOfOrNull { it.size } ?: 0
        if (nJoints == 0) return emptyList()

        val activeCameras = cameras.take(nViews)
        return List(nJoints) { jointIdx ->
            val jointObs = List(nViews) { viewIdx ->
                perViewKeypoints[viewIdx].getOrNull(jointIdx) ?: Keypoint2D(0f, 0f, 0f)
            }
            triangulateRobust(activeCameras, jointObs).point
        }
    }

    private fun findConsensusSubset(
        cameras: List<CameraParams>,
        observations: List<Keypoint2D>,
        validIndices: List<Int>,
        subsetSize: Int
    ): TriangulationResult? {
        val combinations = generateCombinations(validIndices, subsetSize)
        var bestSeedIndices: List<Int>? = null
        var bestSeedResult: TriangulationResult? = null
        var bestConfSum = -1.0

        for (combo in combinations) {
            val comboCams = combo.map { cameras[it] }
            val comboObs = combo.map { observations[it] }
            val candidate = Triangulator.triangulatePoint(comboCams, comboObs, minConf)
            if (candidate.point.confidence <= 0f || !candidate.reprojectionErrorPx.isFinite()) continue

            val worldPt = Vec3(candidate.point.x, candidate.point.y, candidate.point.z)
            val allInliers = combo.all { idx ->
                Triangulator.reprojectionErrorPx(cameras[idx], worldPt, observations[idx]) <= maxReprojErrorPx
            }
            if (!allInliers) continue

            val confSum = combo.sumOf { observations[it].confidence.toDouble() }
            if (confSum > bestConfSum || (confSum == bestConfSum && bestSeedResult != null &&
                    candidate.reprojectionErrorPx < bestSeedResult.reprojectionErrorPx)
            ) {
                bestConfSum = confSum
                bestSeedIndices = combo
                bestSeedResult = candidate
            }
        }

        if (bestSeedIndices == null || bestSeedResult == null) return null

        // Expand seed with any remaining valid views that agree with the 3D estimate
        val seedPt = Vec3(bestSeedResult.point.x, bestSeedResult.point.y, bestSeedResult.point.z)
        val inlierSet = bestSeedIndices.toMutableList()
        val extras = validIndices
            .filter { it !in inlierSet }
            .filter { idx ->
                Triangulator.reprojectionErrorPx(cameras[idx], seedPt, observations[idx]) <= maxReprojErrorPx
            }
            .sortedByDescending { observations[it].confidence }

        var currentResult = bestSeedResult
        for (extraIdx in extras) {
            inlierSet.add(extraIdx)
            val expanded = Triangulator.triangulatePoint(
                inlierSet.map { cameras[it] },
                inlierSet.map { observations[it] },
                minConf
            )
            val expandedPt = Vec3(expanded.point.x, expanded.point.y, expanded.point.z)
            val stillValid = expanded.point.confidence > 0f && inlierSet.all { idx ->
                Triangulator.reprojectionErrorPx(cameras[idx], expandedPt, observations[idx]) <= maxReprojErrorPx
            }
            if (stillValid) {
                currentResult = expanded
            } else {
                inlierSet.removeAt(inlierSet.lastIndex)
            }
        }

        return currentResult
    }

    private fun generateCombinations(items: List<Int>, k: Int): List<List<Int>> {
        val result = ArrayList<List<Int>>()
        val current = IntArray(k)
        fun backtrack(start: Int, depth: Int) {
            if (depth == k) {
                result.add(current.toList())
                return
            }
            val limit = items.size - (k - depth)
            for (i in start..limit) {
                current[depth] = items[i]
                backtrack(i + 1, depth + 1)
            }
        }
        backtrack(0, 0)
        return result
    }

    companion object {
        private const val MAX_COMBINATORIAL_VIEWS = 16
    }
}
