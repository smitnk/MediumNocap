package com.smitnk.easymocap.core.triangulation

import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.camera.CameraUtils
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.math.SvdSolver
import com.smitnk.easymocap.core.math.Vec3
import kotlin.math.abs
import kotlin.math.hypot

/**
 * Result of triangulating a single 3D point from multi-view 2D observations.
 *
 * @property point Reconstructed 3D keypoint with confidence (0f if triangulation failed).
 * @property reprojectionErrorPx Mean Euclidean reprojection error in pixels across used views.
 * @property usedViews Number of valid camera views used in the triangulation.
 */
data class TriangulationResult(
    val point: Keypoint3D,
    val reprojectionErrorPx: Float,
    val usedViews: Int
)

/**
 * Faithful Kotlin port of EasyMocap's weighted Direct Linear Transform (DLT) triangulation
 * from `easymocap/mytools/triangulator.py` (`batch_triangulate`).
 */
object Triangulator {

    private const val HOMOGENEOUS_EPS = 1e-12

    /**
     * Triangulates a single 3D point from multi-view 2D observations using confidence-weighted DLT.
     *
     * Matches `batch_triangulate` in `easymocap/mytools/triangulator.py`:
     * For each valid view `i` with projection matrix `P = [P0; P1; P2]`, 2D observation `(u, v)`,
     * and confidence weight `w >= minConf`:
     *   `Au = w * (u * P2 - P0)`
     *   `Av = w * (v * P2 - P1)`
     * Solves `A * X = 0` via SVD (`SvdSolver.solveHomogeneous`), de-homogenizes `X / X[3]`,
     * and computes mean Euclidean reprojection error in pixels across all used views.
     */
    fun triangulatePoint(
        cameras: List<CameraParams>,
        observations: List<Keypoint2D>,
        minConf: Float = 0.1f
    ): TriangulationResult {
        val count = minOf(cameras.size, observations.size)
        val validIndices = ArrayList<Int>(count)
        for (i in 0 until count) {
            val conf = observations[i].confidence
            if (conf >= minConf && conf > 0f && observations[i].x.isFinite() && observations[i].y.isFinite()) {
                validIndices.add(i)
            }
        }

        val usedViews = validIndices.size
        if (usedViews < 2) {
            return TriangulationResult(
                point = Keypoint3D(0f, 0f, 0f, 0f),
                reprojectionErrorPx = Float.POSITIVE_INFINITY,
                usedViews = usedViews
            )
        }

        // Build confidence-weighted (2 * N) x 4 DLT design matrix A
        val matrixA = Array(usedViews * 2) { DoubleArray(4) }
        var confSum = 0.0

        for (k in 0 until usedViews) {
            val idx = validIndices[k]
            val p = cameras[idx].projectionMatrix3x4()
            val obs = observations[idx]
            val u = obs.x.toDouble()
            val v = obs.y.toDouble()
            val w = obs.confidence.toDouble()
            confSum += w

            val rowU = matrixA[k * 2]
            val rowV = matrixA[k * 2 + 1]
            val p0 = p[0]
            val p1 = p[1]
            val p2 = p[2]

            for (c in 0 until 4) {
                rowU[c] = w * (u * p2[c] - p0[c])
                rowV[c] = w * (v * p2[c] - p1[c])
            }
        }

        val xHomog = SvdSolver.solveHomogeneous(matrixA)
        if (xHomog.size < 4 || abs(xHomog[3]) < HOMOGENEOUS_EPS || !xHomog[3].isFinite()) {
            return TriangulationResult(
                point = Keypoint3D(0f, 0f, 0f, 0f),
                reprojectionErrorPx = Float.POSITIVE_INFINITY,
                usedViews = usedViews
            )
        }

        val invW = 1.0 / xHomog[3]
        val wx = xHomog[0] * invW
        val wy = xHomog[1] * invW
        val wz = xHomog[2] * invW

        if (!wx.isFinite() || !wy.isFinite() || !wz.isFinite()) {
            return TriangulationResult(
                point = Keypoint3D(0f, 0f, 0f, 0f),
                reprojectionErrorPx = Float.POSITIVE_INFINITY,
                usedViews = usedViews
            )
        }

        val worldPt = Vec3(wx.toFloat(), wy.toFloat(), wz.toFloat())
        var errSum = 0.0
        for (k in 0 until usedViews) {
            val idx = validIndices[k]
            errSum += reprojectionErrorPx(cameras[idx], worldPt, observations[idx]).toDouble()
        }

        val meanErr = (errSum / usedViews).toFloat()
        val conf3d = (confSum / usedViews).toFloat()

        return TriangulationResult(
            point = Keypoint3D(worldPt.x, worldPt.y, worldPt.z, conf3d),
            reprojectionErrorPx = meanErr,
            usedViews = usedViews
        )
    }

    /**
     * Triangulates a full 3D skeleton from per-view 2D keypoint lists.
     *
     * @param cameras Calibrated camera parameters for each view (`nViews`).
     * @param perViewKeypoints Per-view 2D keypoints structured as `[viewIndex][jointIndex]`.
     * @param minConf Minimum 2D keypoint confidence threshold.
     * @return Reconstructed 3D keypoints of length `nJoints`.
     */
    fun triangulateSkeleton(
        cameras: List<CameraParams>,
        perViewKeypoints: List<List<Keypoint2D>>,
        minConf: Float = 0.1f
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
            triangulatePoint(activeCameras, jointObs, minConf).point
        }
    }

    /**
     * Computes Euclidean pixel reprojection error between a projected 3D point and its 2D observation.
     */
    internal fun reprojectionErrorPx(
        camera: CameraParams,
        worldPt: Vec3,
        observation: Keypoint2D
    ): Float {
        val projected = CameraUtils.projectPoint(camera, worldPt, false)
        val dx = projected.x.toDouble() - observation.x.toDouble()
        val dy = projected.y.toDouble() - observation.y.toDouble()
        return hypot(dx, dy).toFloat()
    }
}
