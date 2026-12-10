package com.smitnk.easymocap.core.matching

import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.camera.CameraUtils
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.math.Vec2
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Multi-view geometric affinity matrix computation ported from EasyMocap's
 * `easymocap/affinity/affinity.py`, `easymocap/affinity/ray.py`, and
 * `easymocap/affinity/plucker.py`.
 */
object AffinityMatrix {

    private const val EPS = 1e-6

    /**
     * Computes the `(personsA.size x personsB.size)` pairwise affinity matrix between
     * 2D person detections in [camA] and [camB].
     *
     * For every pair of detections `(i, j)`, keypoints are undistorted into pinhole pixel
     * coordinates, symmetric point-to-epipolar-line distances are evaluated via the
     * fundamental matrix `F(camA, camB)` over all mutually visible joints
     * (`confidence >= minConf`), confidence-weighted with `sqrt(confA * confB)` (matching
     * EasyMocap's `dist_ll_pointwise_conf`), and mapped to `[0, 1]` via
     * `clamp(1 - meanDist / maxEpipolarDistPx, 0, 1)`.
     */
    fun computePairwiseAffinity(
        camA: CameraParams,
        personsA: List<PersonKeypoints2D>,
        camB: CameraParams,
        personsB: List<PersonKeypoints2D>,
        maxEpipolarDistPx: Float = 50f,
        minConf: Float = 0.2f
    ): Array<FloatArray> {
        require(maxEpipolarDistPx > 0f) { "maxEpipolarDistPx must be positive, got $maxEpipolarDistPx" }

        val nA = personsA.size
        val nB = personsB.size
        val affinity = Array(nA) { FloatArray(nB) }
        if (nA == 0 || nB == 0) {
            return affinity
        }

        val fMat = CameraUtils.fundamentalMatrix(camA, camB)
        val undistortedA = personsA.map { person ->
            Array(person.keypoints.size) { j ->
                val kp = person.keypoints[j]
                if (kp.confidence >= minConf) {
                    CameraUtils.undistortPoint(camA, Vec2(kp.x, kp.y))
                } else {
                    null
                }
            }
        }
        val undistortedB = personsB.map { person ->
            Array(person.keypoints.size) { j ->
                val kp = person.keypoints[j]
                if (kp.confidence >= minConf) {
                    CameraUtils.undistortPoint(camB, Vec2(kp.x, kp.y))
                } else {
                    null
                }
            }
        }

        val maxDist = maxEpipolarDistPx.toDouble()
        for (i in 0 until nA) {
            val kptsA = personsA[i].keypoints
            val ptsA = undistortedA[i]
            for (j in 0 until nB) {
                val kptsB = personsB[j].keypoints
                val ptsB = undistortedB[j]
                val numJoints = min(kptsA.size, kptsB.size)

                var weightedDistSum = 0.0
                var weightSum = 0.0
                for (k in 0 until numJoints) {
                    val ptA = ptsA[k] ?: continue
                    val ptB = ptsB[k] ?: continue
                    val dist = CameraUtils.epipolarDistance(fMat, ptA, ptB)
                    val weight = sqrt(kptsA[k].confidence.toDouble() * kptsB[k].confidence.toDouble())
                    if (weight > 0.0) {
                        weightedDistSum += dist * weight
                        weightSum += weight
                    }
                }

                if (weightSum > EPS) {
                    val meanDist = weightedDistSum / weightSum
                    val score = (1.0 - meanDist / maxDist).coerceIn(0.0, 1.0)
                    affinity[i][j] = score.toFloat()
                }
            }
        }

        return affinity
    }

    /**
     * Builds the full symmetric `N x N` block affinity matrix across all views along with
     * `dimGroups` (cumulative detection offsets per view), mirroring EasyMocap's
     * `getDimGroups` and `SimpleConstrain` in `easymocap/affinity/affinity.py`.
     * Intra-view off-diagonal blocks remain zero; diagonal entries are set to `1f`.
     */
    internal fun buildFullAffinityMatrix(
        cameras: List<CameraParams>,
        perViewPersons: List<List<PersonKeypoints2D>>,
        maxEpipolarDistPx: Float = 50f,
        minConf: Float = 0.2f
    ): Pair<Array<FloatArray>, IntArray> {
        val numViews = cameras.size
        val dimGroups = IntArray(numViews + 1)
        for (v in 0 until numViews) {
            dimGroups[v + 1] = dimGroups[v] + perViewPersons[v].size
        }
        val totalDetections = dimGroups[numViews]
        val fullMatrix = Array(totalDetections) { FloatArray(totalDetections) }
        for (i in 0 until totalDetections) {
            fullMatrix[i][i] = 1f
        }

        for (vA in 0 until numViews) {
            val offsetA = dimGroups[vA]
            val personsA = perViewPersons[vA]
            if (personsA.isEmpty()) continue

            for (vB in vA + 1 until numViews) {
                val offsetB = dimGroups[vB]
                val personsB = perViewPersons[vB]
                if (personsB.isEmpty()) continue

                val pairAff = computePairwiseAffinity(
                    camA = cameras[vA],
                    personsA = personsA,
                    camB = cameras[vB],
                    personsB = personsB,
                    maxEpipolarDistPx = maxEpipolarDistPx,
                    minConf = minConf
                )
                for (i in personsA.indices) {
                    for (j in personsB.indices) {
                        val score = pairAff[i][j]
                        fullMatrix[offsetA + i][offsetB + j] = score
                        fullMatrix[offsetB + j][offsetA + i] = score
                    }
                }
            }
        }

        return Pair(fullMatrix, dimGroups)
    }
}
