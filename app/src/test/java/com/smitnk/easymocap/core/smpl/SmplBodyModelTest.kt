package com.smitnk.easymocap.core.smpl

import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.math.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sqrt

class SmplBodyModelTest {

    private val eps = 1e-4f

    @Test
    fun zeroPoseTPoseHas24JointsAndCalibratedHeight() {
        val model = SmplBodyModel(gender = "neutral")
        val output = model.forwardPreview(SmplParams())

        assertEquals(24, output.joints3d.size)
        assertEquals(24, output.jointTransforms.size)
        assertTrue("Procedural mesh should have vertices", output.vertices.size >= 300)
        assertEquals(0, output.vertices.size % 3)
        assertTrue("Procedural mesh should have triangle faces", output.faces.size >= 300)
        assertEquals(0, output.faces.size % 3)

        val numVerts = output.vertices.size / 3
        for (idx in output.faces) {
            assertTrue("Face index $idx out of bounds [0, $numVerts)", idx in 0 until numVerts)
        }

        // Verify skeleton joint height (head y ~1.625m, toe y = 0.0m)
        val minJointY = output.joints3d.minOf { it.y }
        val maxJointY = output.joints3d.maxOf { it.y }
        val jointHeight = maxJointY - minJointY
        assertTrue("Expected T-pose joint height in [1.55, 1.75]m, got $jointHeight", jointHeight in 1.55f..1.75f)

        // Verify full mesh bounding height is ~1.72m (crown to sole)
        var minVertY = Float.POSITIVE_INFINITY
        var maxVertY = Float.NEGATIVE_INFINITY
        for (i in 0 until numVerts) {
            val y = output.vertices[i * 3 + 1]
            if (y < minVertY) minVertY = y
            if (y > maxVertY) maxVertY = y
        }
        val meshHeight = maxVertY - minVertY
        assertTrue("Expected T-pose mesh height ~1.72m, got $meshHeight", meshHeight in 1.65f..1.80f)
    }

    @Test
    fun globalTranslationThShiftsAllJointsAndVerticesByExactTh() {
        val model = SmplBodyModel()
        val restOut = model.forwardPreview(SmplParams())

        val tx = 1.25f
        val ty = -0.40f
        val tz = 3.75f
        val translatedOut = model.forwardPreview(SmplParams(th = floatArrayOf(tx, ty, tz)))

        assertEquals(restOut.joints3d.size, translatedOut.joints3d.size)
        for (i in restOut.joints3d.indices) {
            assertEquals(restOut.joints3d[i].x + tx, translatedOut.joints3d[i].x, eps)
            assertEquals(restOut.joints3d[i].y + ty, translatedOut.joints3d[i].y, eps)
            assertEquals(restOut.joints3d[i].z + tz, translatedOut.joints3d[i].z, eps)
        }

        assertEquals(restOut.vertices.size, translatedOut.vertices.size)
        val numVerts = restOut.vertices.size / 3
        for (v in 0 until numVerts) {
            assertEquals(restOut.vertices[v * 3] + tx, translatedOut.vertices[v * 3], eps)
            assertEquals(restOut.vertices[v * 3 + 1] + ty, translatedOut.vertices[v * 3 + 1], eps)
            assertEquals(restOut.vertices[v * 3 + 2] + tz, translatedOut.vertices[v * 3 + 2], eps)
        }
    }

    @Test
    fun globalRotationRh90DegAroundYRotatesJointsAndVerticesAccurately() {
        val model = SmplBodyModel()
        val restOut = model.forwardPreview(SmplParams())

        val halfPi = (PI / 2.0).toFloat()
        val rotatedOut = model.forwardPreview(SmplParams(rh = floatArrayOf(0f, halfPi, 0f)))

        // Right-handed rotation by +90 deg around +Y maps (x, y, z) -> (z, y, -x)
        for (i in restOut.joints3d.indices) {
            val r = restOut.joints3d[i]
            val p = rotatedOut.joints3d[i]
            assertEquals("Joint $i X", r.z, p.x, eps)
            assertEquals("Joint $i Y", r.y, p.y, eps)
            assertEquals("Joint $i Z", -r.x, p.z, eps)
        }

        val numVerts = restOut.vertices.size / 3
        for (v in 0 until numVerts) {
            val rx = restOut.vertices[v * 3]
            val ry = restOut.vertices[v * 3 + 1]
            val rz = restOut.vertices[v * 3 + 2]
            assertEquals(rz, rotatedOut.vertices[v * 3], eps)
            assertEquals(ry, rotatedOut.vertices[v * 3 + 1], eps)
            assertEquals(-rx, rotatedOut.vertices[v * 3 + 2], eps)
        }
    }

    @Test
    fun elbowAndKneeRotationsPreserveExactBoneLengths() {
        val model = SmplBodyModel()
        val restOut = model.forwardPreview(SmplParams())

        // Rotate both elbows (SMPL joints 18 & 19) and both knees (SMPL joints 4 & 5)
        val poses = FloatArray(69)
        // Joint i (1..23) starts at (i - 1) * 3 in 69-float poses array
        // Joint 4 (LLeg / left knee): bend 80 deg around X
        poses[(4 - 1) * 3] = 1.40f
        // Joint 5 (RLeg / right knee): bend 60 deg around X + slight Y twist
        poses[(5 - 1) * 3] = 1.05f
        poses[(5 - 1) * 3 + 1] = 0.25f
        // Joint 18 (LForeArm / left elbow): bend 90 deg around Y
        poses[(18 - 1) * 3 + 1] = -(PI / 2.0).toFloat()
        // Joint 19 (RForeArm / right elbow): bend 75 deg around Y + Z
        poses[(19 - 1) * 3 + 1] = 1.10f
        poses[(19 - 1) * 3 + 2] = 0.45f

        val posedOut = model.forwardPreview(SmplParams(poses = poses))

        // Verify every single bone in SMPL_PARENTS preserves its exact Euclidean length
        for (child in 1 until LbsKinematics.NUM_SMPL_JOINTS) {
            val parent = LbsKinematics.SMPL_PARENTS[child]
            val restLen = dist(restOut.joints3d[parent], restOut.joints3d[child])
            val posedLen = dist(posedOut.joints3d[parent], posedOut.joints3d[child])
            assertEquals(
                "Bone ($parent -> $child) length changed",
                restLen,
                posedLen,
                eps
            )
        }

        // Confirm child joints downstream of elbows and knees actually moved
        assertTrue("Left wrist should move", dist(restOut.joints3d[20], posedOut.joints3d[20]) > 0.10f)
        assertTrue("Right wrist should move", dist(restOut.joints3d[21], posedOut.joints3d[21]) > 0.10f)
        assertTrue("Left ankle should move", dist(restOut.joints3d[7], posedOut.joints3d[7]) > 0.10f)
        assertTrue("Right ankle should move", dist(restOut.joints3d[8], posedOut.joints3d[8]) > 0.10f)
    }

    @Test
    fun bodyParamsCopyAndEasyMocapMapAndCustomTemplateWork() {
        val original = SmplParams(
            id = 7,
            rh = floatArrayOf(0.1f, 0.2f, 0.3f),
            th = floatArrayOf(1f, 2f, 3f),
            poses = FloatArray(69) { it * 0.01f },
            shapes = FloatArray(10) { it * 0.1f }
        )
        val cloned = original.copyParams()
        assertEquals(original, cloned)
        cloned.th[0] = 99f
        assertNotEquals(original, cloned)

        val map = original.toEasyMocapMap()
        assertEquals(7, map["id"])
        assertTrue(map.containsKey("Rh"))
        assertTrue(map.containsKey("Th"))
        assertTrue(map.containsKey("poses"))
        assertTrue(map.containsKey("shapes"))

        // Verify loadCustomTemplate works end-to-end with forwardPreview()
        val model = SmplBodyModel()
        val customJoints = model.getPreviewRestJoints()
        val customVerts = floatArrayOf(
            0f, 0f, 0f,
            0.2f, 0f, 0f,
            0f, 1.0f, 0f
        )
        val customFaces = intArrayOf(0, 1, 2)
        model.loadCustomTemplate(customJoints, customVerts, customFaces)

        val out = model.forwardPreview(SmplParams(th = floatArrayOf(0f, 2f, 0f)))
        assertEquals(24, out.joints3d.size)
        assertEquals(9, out.vertices.size)
        assertEquals(3, out.faces.size)
        assertEquals(2.0f, out.vertices[1], eps)
        assertEquals(3.0f, out.vertices[7], eps)
    }

    private fun dist(a: Keypoint3D, b: Keypoint3D): Float {
        val dx = a.x - b.x
        val dy = a.y - b.y
        val dz = a.z - b.z
        return sqrt((dx * dx + dy * dy + dz * dz).toDouble()).toFloat()
    }
}
