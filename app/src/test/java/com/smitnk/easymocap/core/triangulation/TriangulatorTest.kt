package com.smitnk.easymocap.core.triangulation

import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.camera.CameraUtils
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.math.Mat3
import com.smitnk.easymocap.core.math.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class TriangulatorTest {

    private fun buildLookAtCamera(
        name: String,
        cameraCenter: Vec3,
        lookAt: Vec3,
        focalPx: Float = 1000f,
        width: Int = 1920,
        height: Int = 1080
    ): CameraParams {
        val zAxis = (lookAt - cameraCenter).normalized()
        val worldUp = Vec3(0f, 1f, 0f)
        val xAxis = zAxis.cross(worldUp).normalized()
        val yAxis = zAxis.cross(xAxis).normalized()

        val r = Mat3(
            floatArrayOf(
                xAxis.x, xAxis.y, xAxis.z,
                yAxis.x, yAxis.y, yAxis.z,
                zAxis.x, zAxis.y, zAxis.z
            )
        )
        // T = -R * C
        val t = Vec3(
            -(xAxis.dot(cameraCenter)),
            -(yAxis.dot(cameraCenter)),
            -(zAxis.dot(cameraCenter))
        )
        val k = Mat3(
            floatArrayOf(
                focalPx, 0f, width * 0.5f,
                0f, focalPx, height * 0.5f,
                0f, 0f, 1f
            )
        )
        return CameraParams(
            name = name,
            K = k,
            dist = FloatArray(5),
            R = r,
            T = t,
            width = width,
            height = height
        )
    }

    private fun createFourCameraRig(): List<CameraParams> {
        val target = Vec3(0f, 1.0f, 0f)
        val radius = 3.5f
        val anglesDeg = listOf(0.0, 90.0, 180.0, 270.0)
        return anglesDeg.mapIndexed { idx, deg ->
            val rad = Math.toRadians(deg)
            val cx = (radius * sin(rad)).toFloat()
            val cz = (radius * cos(rad)).toFloat()
            val cy = 1.25f + 0.1f * (idx % 2)
            buildLookAtCamera("cam$idx", Vec3(cx, cy, cz), target)
        }
    }

    private fun distance3D(a: Vec3, x: Float, y: Float, z: Float): Float {
        val dx = (a.x - x).toDouble()
        val dy = (a.y - y).toDouble()
        val dz = (a.z - z).toDouble()
        return sqrt(dx * dx + dy * dy + dz * dz).toFloat()
    }

    @Test
    fun triangulatePoint_cleanFourViews_recoversExact3DWithin1mm() {
        val cameras = createFourCameraRig()
        val groundTruth = Vec3(0.35f, 1.15f, -0.25f)

        val observations = cameras.map { cam ->
            val proj = CameraUtils.projectPoint(cam, groundTruth, applyDistortion = false)
            Keypoint2D(proj.x, proj.y, confidence = 0.95f)
        }

        val result = Triangulator.triangulatePoint(cameras, observations)

        assertEquals(4, result.usedViews)
        assertEquals(0.95f, result.point.confidence, 1e-4f)
        assertTrue(
            "Expected mean reprojection error < 0.05px, got ${result.reprojectionErrorPx}",
            result.reprojectionErrorPx < 0.05f
        )

        val errMeters = distance3D(groundTruth, result.point.x, result.point.y, result.point.z)
        assertTrue(
            "Expected 3D recovery error < 1mm (0.001m), got ${errMeters}m",
            errMeters < 0.001f
        )
    }

    @Test
    fun triangulateSkeleton_cleanFourViews_recoversAllJointsWithin1mm() {
        val cameras = createFourCameraRig()
        val skeletonGt = listOf(
            Vec3(0.0f, 0.95f, 0.0f),     // pelvis
            Vec3(0.02f, 1.40f, 0.05f),   // chest
            Vec3(0.01f, 1.72f, 0.03f),   // head
            Vec3(-0.42f, 1.18f, 0.22f),  // left wrist
            Vec3(0.48f, 1.25f, -0.18f)   // right wrist
        )

        val perViewKeypoints = cameras.map { cam ->
            skeletonGt.map { joint ->
                val proj = CameraUtils.projectPoint(cam, joint, applyDistortion = false)
                Keypoint2D(proj.x, proj.y, confidence = 0.9f)
            }
        }

        val reconstructed = Triangulator.triangulateSkeleton(cameras, perViewKeypoints)

        assertEquals(skeletonGt.size, reconstructed.size)
        for (i in skeletonGt.indices) {
            val pt = reconstructed[i]
            assertTrue("Joint $i should have positive confidence", pt.confidence > 0.8f)
            val errMeters = distance3D(skeletonGt[i], pt.x, pt.y, pt.z)
            assertTrue(
                "Joint $i 3D error expected < 1mm, got ${errMeters}m",
                errMeters < 0.001f
            )
        }
    }

    @Test
    fun triangulatePoint_filtersLowConfidenceAndHandlesInsufficientViews() {
        val cameras = createFourCameraRig()
        val groundTruth = Vec3(-0.20f, 0.85f, 0.30f)

        val twoValidObs = cameras.mapIndexed { idx, cam ->
            val proj = CameraUtils.projectPoint(cam, groundTruth, applyDistortion = false)
            if (idx < 2) {
                Keypoint2D(proj.x, proj.y, confidence = 0.85f)
            } else {
                // Corrupted low-confidence detections that must be ignored
                Keypoint2D(proj.x + 500f, proj.y - 500f, confidence = 0.05f)
            }
        }

        val twoViewResult = Triangulator.triangulatePoint(cameras, twoValidObs, minConf = 0.1f)
        assertEquals(2, twoViewResult.usedViews)
        val errMeters = distance3D(
            groundTruth,
            twoViewResult.point.x,
            twoViewResult.point.y,
            twoViewResult.point.z
        )
        assertTrue("Expected < 1mm error from 2 valid views, got ${errMeters}m", errMeters < 0.001f)

        val oneValidObs = cameras.mapIndexed { idx, cam ->
            val proj = CameraUtils.projectPoint(cam, groundTruth, applyDistortion = false)
            Keypoint2D(proj.x, proj.y, confidence = if (idx == 0) 0.9f else 0.02f)
        }
        val failedResult = Triangulator.triangulatePoint(cameras, oneValidObs, minConf = 0.1f)
        assertEquals(1, failedResult.usedViews)
        assertEquals(0f, failedResult.point.confidence, 1e-6f)
    }

    @Test
    fun iterativeTriangulator_rejects200pxOutlierView_andRecoversTrue3DPoint() {
        val cameras = createFourCameraRig()
        val groundTruth = Vec3(0.35f, 1.15f, -0.25f)

        val corruptedObs = cameras.mapIndexed { idx, cam ->
            val proj = CameraUtils.projectPoint(cam, groundTruth, applyDistortion = false)
            if (idx == 2) {
                // Inject a 200px outlier into view 2
                Keypoint2D(proj.x + 200f, proj.y, confidence = 0.95f)
            } else {
                Keypoint2D(proj.x, proj.y, confidence = 0.95f)
            }
        }

        // Confirm naive DLT is significantly degraded by the 200px outlier
        val naiveResult = Triangulator.triangulatePoint(cameras, corruptedObs)
        val naiveErr = distance3D(
            groundTruth,
            naiveResult.point.x,
            naiveResult.point.y,
            naiveResult.point.z
        )
        assertTrue("Naive DLT should be corrupted by outlier (> 2cm), got ${naiveErr}m", naiveErr > 0.02f)

        // Robust iterative triangulator must drop the corrupted view and recover < 1mm accuracy
        val iterative = IterativeTriangulator(maxReprojErrorPx = 25f, minViews = 2, minConf = 0.1f)
        val robustResult = iterative.triangulateRobust(cameras, corruptedObs)

        assertEquals(3, robustResult.usedViews)
        assertTrue("Recovered point should have valid confidence", robustResult.point.confidence > 0.8f)
        assertTrue(
            "Robust reprojection error should be < 0.05px, got ${robustResult.reprojectionErrorPx}",
            robustResult.reprojectionErrorPx < 0.05f
        )

        val robustErr = distance3D(
            groundTruth,
            robustResult.point.x,
            robustResult.point.y,
            robustResult.point.z
        )
        assertTrue(
            "Robust 3D recovery error expected < 1mm (0.001m), got ${robustErr}m",
            robustErr < 0.001f
        )
    }

    @Test
    fun iterativeTriangulator_skeletonRobust_rejectsOutliersPerJoint() {
        val cameras = createFourCameraRig()
        val skeletonGt = listOf(
            Vec3(0.0f, 0.95f, 0.0f),
            Vec3(0.05f, 1.42f, -0.04f),
            Vec3(-0.38f, 1.20f, 0.15f),
            Vec3(0.42f, 1.12f, -0.22f)
        )

        val perViewKeypoints = cameras.mapIndexed { viewIdx, cam ->
            skeletonGt.mapIndexed { jointIdx, joint ->
                val proj = CameraUtils.projectPoint(cam, joint, applyDistortion = false)
                // Corrupt one distinct view per joint by 200px
                if (viewIdx == jointIdx % cameras.size) {
                    Keypoint2D(proj.x + 200f, proj.y - 120f, confidence = 0.9f)
                } else {
                    Keypoint2D(proj.x, proj.y, confidence = 0.9f)
                }
            }
        }

        val iterative = IterativeTriangulator(maxReprojErrorPx = 25f, minViews = 2, minConf = 0.1f)
        val reconstructed = iterative.triangulateSkeletonRobust(cameras, perViewKeypoints)

        assertEquals(skeletonGt.size, reconstructed.size)
        for (i in skeletonGt.indices) {
            val pt = reconstructed[i]
            assertTrue("Joint $i should remain valid after outlier rejection", pt.confidence > 0.8f)
            val errMeters = distance3D(skeletonGt[i], pt.x, pt.y, pt.z)
            assertTrue(
                "Joint $i robust 3D error expected < 1mm, got ${errMeters}m",
                errMeters < 0.001f
            )
        }
    }
}
