package com.smitnk.easymocap.render

import com.smitnk.easymocap.core.math.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class OrbitCameraTest {

    @Test
    fun eyePositionMatchesSphericalDistanceAndFrontDirection() {
        val cam = OrbitCamera(
            target = Vec3(0f, 0.9f, 0f),
            distance = 3.2f,
            yawDeg = 0f,
            pitchDeg = 0f
        )

        val eye = cam.eyePosition()
        assertEquals(0f, eye.x, 1e-4f)
        assertEquals(0.9f, eye.y, 1e-4f)
        assertEquals(3.2f, eye.z, 1e-4f)
        assertEquals(3.2f, (eye - cam.target).norm(), 1e-4f)

        cam.orbit(deltaYawDeg = 45f, deltaPitchDeg = 30f)
        val orbitedEye = cam.eyePosition()
        assertEquals(cam.distance, (orbitedEye - cam.target).norm(), 1e-4f)
        assertTrue(orbitedEye.y > cam.target.y)
    }

    @Test
    fun pitchIsClampedBetweenMinus85And85() {
        val cam = OrbitCamera(pitchDeg = 0f)

        cam.orbit(deltaYawDeg = 0f, deltaPitchDeg = 120f)
        assertEquals(85f, cam.pitchDeg, 1e-5f)

        cam.orbit(deltaYawDeg = 0f, deltaPitchDeg = -300f)
        assertEquals(-85f, cam.pitchDeg, 1e-5f)
    }

    @Test
    fun zoomIsClampedBetweenMinAndMaxDistance() {
        val cam = OrbitCamera(distance = 3.2f)

        cam.zoom(0.01f)
        assertEquals(0.6f, cam.distance, 1e-5f)

        cam.zoom(100f)
        assertEquals(15f, cam.distance, 1e-5f)

        // Invalid scale factors should be ignored
        cam.zoom(0f)
        assertEquals(15f, cam.distance, 1e-5f)
        cam.zoom(-2f)
        assertEquals(15f, cam.distance, 1e-5f)
        cam.zoom(Float.NaN)
        assertEquals(15f, cam.distance, 1e-5f)
    }

    @Test
    fun presetViewsResetTargetAndOrientCameraDistinctly() {
        val cam = OrbitCamera()
        cam.pan(50f, -30f)
        cam.orbit(135f, -40f)
        cam.zoom(2.5f)

        cam.resetFront()
        val frontEye = cam.eyePosition()
        assertEquals(Vec3(0f, 0.9f, 0f), cam.target)
        assertTrue(frontEye.z > cam.target.z)
        assertEquals(0f, frontEye.x, 1e-4f)

        cam.resetSide()
        val sideEye = cam.eyePosition()
        assertEquals(Vec3(0f, 0.9f, 0f), cam.target)
        assertTrue(sideEye.x > cam.target.x)
        assertEquals(0f, sideEye.z, 1e-4f)

        cam.resetTop()
        val topEye = cam.eyePosition()
        assertEquals(Vec3(0f, 0.9f, 0f), cam.target)
        assertTrue(topEye.y > frontEye.y + 1.5f)
        assertNotEquals(frontEye, sideEye)
        assertNotEquals(sideEye, topEye)
    }

    @Test
    fun mvpMatrixIsFiniteNonSingularAndCentersTargetInNdc() {
        val cam = OrbitCamera()
        val aspect = 16f / 9f
        val mvp = cam.mvpMatrixColumnMajor(aspect)

        assertEquals(16, mvp.size)
        for (v in mvp) {
            assertTrue("Expected finite MVP element, got $v", v.isFinite())
        }

        val det = determinant4x4ColumnMajor(mvp)
        assertTrue("Expected non-singular MVP matrix, det=$det", abs(det) > 1e-5)

        // Project camera target through column-major MVP: should land at NDC (0, 0, z) with |z| <= 1
        val t = cam.target
        val cx = mvp[0] * t.x + mvp[4] * t.y + mvp[8] * t.z + mvp[12]
        val cy = mvp[1] * t.x + mvp[5] * t.y + mvp[9] * t.z + mvp[13]
        val cz = mvp[2] * t.x + mvp[6] * t.y + mvp[10] * t.z + mvp[14]
        val cw = mvp[3] * t.x + mvp[7] * t.y + mvp[11] * t.z + mvp[15]

        assertTrue("Expected positive clip w for target, got $cw", cw > 0f)
        assertEquals(0f, cx / cw, 1e-4f)
        assertEquals(0f, cy / cw, 1e-4f)
        val ndcZ = cz / cw
        assertTrue("Expected target NDC z in [-1, 1], got $ndcZ", ndcZ in -1f..1f)
    }

    private fun determinant4x4ColumnMajor(m: FloatArray): Double {
        // Row r, col c is at m[c * 4 + r]
        fun a(r: Int, c: Int): Double = m[c * 4 + r].toDouble()
        fun det3(
            r0: Int, r1: Int, r2: Int,
            c0: Int, c1: Int, c2: Int
        ): Double =
            a(r0, c0) * (a(r1, c1) * a(r2, c2) - a(r1, c2) * a(r2, c1)) -
                a(r0, c1) * (a(r1, c0) * a(r2, c2) - a(r1, c2) * a(r2, c0)) +
                a(r0, c2) * (a(r1, c0) * a(r2, c1) - a(r1, c1) * a(r2, c0))

        return a(0, 0) * det3(1, 2, 3, 1, 2, 3) -
            a(0, 1) * det3(1, 2, 3, 0, 2, 3) +
            a(0, 2) * det3(1, 2, 3, 0, 1, 3) -
            a(0, 3) * det3(1, 2, 3, 0, 1, 2)
    }
}
