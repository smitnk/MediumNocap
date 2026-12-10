package com.smitnk.easymocap.core.camera

import com.smitnk.easymocap.core.math.Mat3
import com.smitnk.easymocap.core.math.Rodrigues
import com.smitnk.easymocap.core.math.Vec2
import com.smitnk.easymocap.core.math.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.sqrt

class CameraUtilsTest {

    private fun makeCamera(
        name: String,
        rvec: Vec3,
        t: Vec3,
        fx: Float = 1000f,
        fy: Float = 1005f,
        cx: Float = 960f,
        cy: Float = 540f,
        dist: FloatArray = floatArrayOf(-0.12f, 0.04f, 0.001f, -0.0015f, -0.01f),
        width: Int = 1920,
        height: Int = 1080
    ): CameraParams {
        val k = Mat3(
            floatArrayOf(
                fx, 0f, cx,
                0f, fy, cy,
                0f, 0f, 1f
            )
        )
        val r = Rodrigues.rodrigues(rvec)
        return CameraParams(
            name = name,
            K = k,
            dist = dist,
            R = r,
            T = t,
            width = width,
            height = height
        )
    }

    @Test
    fun testProjectPointMatchesProjectionMatrix() {
        val cam = makeCamera(
            name = "cam0",
            rvec = Vec3(0.15f, -0.25f, 0.08f),
            t = Vec3(0.4f, -0.2f, 3.2f),
            dist = FloatArray(5)
        )
        val worldPt = Vec3(0.75f, -0.45f, 1.1f)
        val projected = CameraUtils.projectPoint(cam, worldPt, applyDistortion = false)

        val p = cam.projectionMatrix3x4()
        val u = p[0][0] * worldPt.x + p[0][1] * worldPt.y + p[0][2] * worldPt.z + p[0][3]
        val v = p[1][0] * worldPt.x + p[1][1] * worldPt.y + p[1][2] * worldPt.z + p[1][3]
        val w = p[2][0] * worldPt.x + p[2][1] * worldPt.y + p[2][2] * worldPt.z + p[2][3]

        assertEquals((u / w).toFloat(), projected.x, 1e-3f)
        assertEquals((v / w).toFloat(), projected.y, 1e-3f)
        assertEquals(Pair(1000f, 1005f), cam.focalLength())
        assertEquals(Vec2(960f, 540f), cam.principalPoint())
    }

    @Test
    fun testUndistortPointRoundTrip() {
        val cam = makeCamera(
            name = "cam_dist",
            rvec = Vec3(0.1f, 0.2f, -0.05f),
            t = Vec3(0.1f, -0.3f, 2.8f),
            dist = floatArrayOf(-0.15f, 0.06f, 0.002f, -0.001f, -0.015f)
        )
        val pts = listOf(
            Vec3(0.0f, 0.0f, 1.0f),
            Vec3(0.6f, -0.4f, 1.2f),
            Vec3(-0.7f, 0.5f, 0.9f)
        )

        val undistortedExpected = CameraUtils.projectPoints(cam, pts, applyDistortion = false)
        val distorted = CameraUtils.projectPoints(cam, pts, applyDistortion = true)

        for (i in pts.indices) {
            val recovered = CameraUtils.undistortPoint(cam, distorted[i], iterations = 8)
            assertEquals("x mismatch at index $i", undistortedExpected[i].x, recovered.x, 1e-2f)
            assertEquals("y mismatch at index $i", undistortedExpected[i].y, recovered.y, 1e-2f)
        }
    }

    @Test
    fun testCameraCenterSatisfiesRCPlusTEqualsZero() {
        val cam = makeCamera(
            name = "cam_center",
            rvec = Vec3(0.35f, -0.6f, 0.2f),
            t = Vec3(1.2f, -0.8f, 4.5f)
        )
        val c = cam.cameraCenter()
        val r = cam.R.data

        val rx = r[0] * c.x + r[1] * c.y + r[2] * c.z + cam.T.x
        val ry = r[3] * c.x + r[4] * c.y + r[5] * c.z + cam.T.y
        val rz = r[6] * c.x + r[7] * c.y + r[8] * c.z + cam.T.z

        assertEquals(0f, rx, 1e-4f)
        assertEquals(0f, ry, 1e-4f)
        assertEquals(0f, rz, 1e-4f)
    }

    @Test
    fun testFundamentalMatrixAndEpipolarDistance() {
        val camA = makeCamera(
            name = "01",
            rvec = Vec3(0.05f, -0.35f, 0.02f),
            t = Vec3(-1.0f, 0.2f, 3.5f),
            dist = FloatArray(5)
        )
        val camB = makeCamera(
            name = "02",
            rvec = Vec3(-0.08f, 0.42f, -0.05f),
            t = Vec3(1.1f, -0.15f, 3.8f),
            fx = 1050f,
            fy = 1045f,
            cx = 950f,
            cy = 550f,
            dist = FloatArray(5)
        )

        val fMat = CameraUtils.fundamentalMatrix(camA, camB)
        val worldPt = Vec3(0.35f, 0.65f, 0.85f)
        val ptA = CameraUtils.projectPoint(camA, worldPt, applyDistortion = false)
        val ptB = CameraUtils.projectPoint(camB, worldPt, applyDistortion = false)

        // Verify x_b^T * F * x_a == 0
        val xa = doubleArrayOf(ptA.x.toDouble(), ptA.y.toDouble(), 1.0)
        val xb = doubleArrayOf(ptB.x.toDouble(), ptB.y.toDouble(), 1.0)
        var algebraic = 0.0
        for (i in 0 until 3) {
            var rowSum = 0.0
            for (j in 0 until 3) {
                rowSum += fMat[i][j] * xa[j]
            }
            algebraic += xb[i] * rowSum
        }

        assertEquals(0.0, algebraic, 1e-5)
        assertEquals(0.0, CameraUtils.epipolarDistance(fMat, ptA, ptB), 1e-3)

        // Perturbed point should have positive epipolar distance
        val perturbedB = Vec2(ptB.x, ptB.y + 25f)
        assertTrue(CameraUtils.epipolarDistance(fMat, ptA, perturbedB) > 1.0)
    }

    @Test
    fun testMirrorCameraReflectsWorldPointsAndCenter() {
        val cam = makeCamera(
            name = "01",
            rvec = Vec3(0.12f, -0.22f, 0.05f),
            t = Vec3(0.3f, -0.1f, 3.0f),
            dist = FloatArray(5)
        )
        // Mirror plane: n^T x + d = 0 with n = (0, 1, 0), d = -2.0 (plane y = 2.0)
        val normal = Vec3(0f, 2f, 0f) // intentionally non-unit to test normalization
        val offset = -2.0f
        val mirroredCam = CameraUtils.mirrorCamera(cam, normal, offset)

        val worldPt = Vec3(0.4f, 0.5f, 1.2f)
        // Reflection of (0.4, 0.5, 1.2) across y = 2.0 is (0.4, 3.5, 1.2)
        val reflectedPt = Vec3(0.4f, 3.5f, 1.2f)

        val projMirroredCam = CameraUtils.projectPoint(mirroredCam, worldPt, applyDistortion = false)
        val projOrigCamReflected = CameraUtils.projectPoint(cam, reflectedPt, applyDistortion = false)

        assertEquals(projOrigCamReflected.x, projMirroredCam.x, 1e-3f)
        assertEquals(projOrigCamReflected.y, projMirroredCam.y, 1e-3f)

        // Camera center of mirrored camera should be reflection of original center across y = 2.0
        val cOrig = cam.cameraCenter()
        val cMirror = mirroredCam.cameraCenter()
        assertEquals(cOrig.x, cMirror.x, 1e-4f)
        assertEquals(4.0f - cOrig.y, cMirror.y, 1e-4f)
        assertEquals(cOrig.z, cMirror.z, 1e-4f)
    }

    @Test
    fun testEasyMocapYamlRoundTrip() {
        val cam1 = makeCamera(
            name = "01",
            rvec = Vec3(0.2f, -0.35f, 0.1f),
            t = Vec3(0.5f, -0.4f, 3.1f),
            dist = floatArrayOf(-0.11f, 0.03f, 0.001f, -0.002f, 0.005f),
            width = 1920,
            height = 1080
        )
        val cam2 = makeCamera(
            name = "02",
            rvec = Vec3(-0.15f, 0.5f, -0.25f),
            t = Vec3(-1.2f, 0.3f, 2.9f),
            fx = 1200f,
            fy = 1205f,
            cx = 640f,
            cy = 360f,
            dist = floatArrayOf(0.05f, -0.02f, 0.0f, 0.0f, 0.0f),
            width = 1280,
            height = 720
        )

        val (intriYaml, extriYaml) = CameraUtils.serializeToEasyMocapYaml(listOf(cam1, cam2))
        val parsed = CameraUtils.parseEasyMocapYaml(intriYaml, extriYaml)

        assertEquals(2, parsed.size)
        val originals = listOf(cam1, cam2)
        for (idx in originals.indices) {
            val expected = originals[idx]
            val actual = parsed[idx]
            assertEquals(expected.name, actual.name)
            assertEquals(expected.width, actual.width)
            assertEquals(expected.height, actual.height)
            for (i in 0 until 9) {
                assertEquals(expected.K.data[i], actual.K.data[i], 1e-4f)
                assertEquals(expected.R.data[i], actual.R.data[i], 1e-4f)
            }
            assertEquals(expected.dist.size, actual.dist.size)
            for (i in expected.dist.indices) {
                assertEquals(expected.dist[i], actual.dist[i], 1e-5f)
            }
            assertEquals(expected.T.x, actual.T.x, 1e-4f)
            assertEquals(expected.T.y, actual.T.y, 1e-4f)
            assertEquals(expected.T.z, actual.T.z, 1e-4f)
        }
    }

    @Test
    fun testDefaultMonocular() {
        val cam = CameraParams.defaultMonocular(width = 1080, height = 1920, fovDeg = 60f)
        assertEquals(1080, cam.width)
        assertEquals(1920, cam.height)
        val expectedFocal = (540.0 * sqrt(3.0)).toFloat()
        val (fx, fy) = cam.focalLength()
        assertTrue(abs(fx - expectedFocal) < 1e-2f)
        assertTrue(abs(fy - expectedFocal) < 1e-2f)
        assertEquals(Vec2(540f, 960f), cam.principalPoint())
    }
}
