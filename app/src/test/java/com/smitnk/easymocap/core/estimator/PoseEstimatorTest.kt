package com.smitnk.easymocap.core.estimator

import com.smitnk.easymocap.core.dataset.BodyType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class PoseEstimatorTest {

    @Test
    fun syntheticWalkPoseEstimator_producesValid25JointAnimationAcrossFrames() {
        val estimator = SyntheticWalkPoseEstimator(BodyType.BODY25)
        val width = 1280
        val height = 720

        val frame0 = estimator.estimateFrame(width, height, timestampMs = 100L)
        val frame1 = estimator.estimateFrame(width, height, timestampMs = 350L)
        val frame2 = estimator.estimateFrame(width, height, timestampMs = 600L)

        for (frame in listOf(frame0, frame1, frame2)) {
            assertEquals(1, frame.persons2D.size)
            assertEquals(1, frame.persons3D.size)

            val p2d = frame.persons2D[0]
            val p3d = frame.persons3D[0]

            assertEquals(BodyType.BODY25, p2d.bodyType)
            assertEquals(BodyType.BODY25, p3d.bodyType)
            assertEquals(25, p2d.keypoints.size)
            assertEquals(25, p3d.keypoints.size)
            assertEquals(5, p2d.bbox.size)

            assertTrue("bbox x0 < x1", p2d.bbox[0] < p2d.bbox[2])
            assertTrue("bbox y0 < y1", p2d.bbox[1] < p2d.bbox[3])
            assertTrue("bbox conf > 0.5", p2d.bbox[4] > 0.5f)

            for (kp in p2d.keypoints) {
                assertTrue(kp.x.isFinite() && kp.y.isFinite())
                assertTrue("x in [0, width]", kp.x in 0f..width.toFloat())
                assertTrue("y in [0, height]", kp.y in 0f..height.toFloat())
                assertTrue("confidence > 0", kp.confidence > 0f)
            }

            for (kp in p3d.keypoints) {
                assertTrue(kp.x.isFinite() && kp.y.isFinite() && kp.z.isFinite())
            }
            assertTrue("Nose above MidHip", p3d.keypoints[0].y > p3d.keypoints[8].y)
            assertTrue("MidHip above RAnkle", p3d.keypoints[8].y > p3d.keypoints[11].y)
        }

        val rWrist0 = frame0.persons3D[0].keypoints[4]
        val rWrist1 = frame1.persons3D[0].keypoints[4]
        val rAnkle0 = frame0.persons3D[0].keypoints[11]
        val rAnkle2 = frame2.persons3D[0].keypoints[11]

        val wristDelta = hypot((rWrist1.x - rWrist0.x).toDouble(), (rWrist1.y - rWrist0.y).toDouble())
        val ankleDeltaZ = abs(rAnkle2.z - rAnkle0.z)

        assertTrue("Expected waving right wrist motion, delta=$wristDelta", wristDelta > 0.02)
        assertTrue("Expected walking ankle motion in Z, delta=$ankleDeltaZ", ankleDeltaZ > 0.02f)

        estimator.close()
    }

    @Test
    fun syntheticWalkPoseEstimator_supportsMediaPipe33Topology() {
        val estimator = SyntheticWalkPoseEstimator(BodyType.MEDIAPIPE33)
        val frame = estimator.estimateFrame(640, 480, timestampMs = 200L)

        assertEquals(1, frame.persons2D.size)
        assertEquals(33, frame.persons2D[0].keypoints.size)
        assertEquals(33, frame.persons3D[0].keypoints.size)
        assertEquals(BodyType.MEDIAPIPE33, frame.persons2D[0].bodyType)
        estimator.close()
    }

    @Test
    fun convertRawLandmarks_flipsMediaPipeYDownToOpenGLYUpAndMapsToBody25() {
        val imgWidth = 1000
        val imgHeight = 800

        // Authentic MediaPipe world coordinates: +Y = DOWN, +Z = AWAY, hip-centered at (0,0,0)
        val normalized = MutableList(33) { floatArrayOf(0.5f, 0.5f, 0.0f) }
        val world = MutableList(33) { floatArrayOf(0.0f, 0.0f, 0.0f) }
        val visibility = FloatArray(33) { 0.9f }

        // Nose (MP 0 -> Body25 0): above hips -> negative Y in MediaPipe world space
        normalized[0] = floatArrayOf(0.50f, 0.20f, -0.10f)
        world[0] = floatArrayOf(0.00f, -0.70f, -0.10f)
        visibility[0] = 0.99f

        // LShoulder (MP 11 -> Body25 5), RShoulder (MP 12 -> Body25 2)
        normalized[11] = floatArrayOf(0.60f, 0.35f, 0.0f)
        normalized[12] = floatArrayOf(0.40f, 0.35f, 0.0f)
        world[11] = floatArrayOf(0.20f, -0.50f, 0.00f)
        world[12] = floatArrayOf(-0.20f, -0.50f, 0.00f)
        visibility[11] = 0.95f
        visibility[12] = 0.80f

        // LHip (MP 23 -> Body25 12), RHip (MP 24 -> Body25 9): centered at Y = 0 in MediaPipe
        normalized[23] = floatArrayOf(0.56f, 0.60f, 0.0f)
        normalized[24] = floatArrayOf(0.44f, 0.60f, 0.0f)
        world[23] = floatArrayOf(0.12f, 0.00f, 0.02f)
        world[24] = floatArrayOf(-0.12f, 0.00f, -0.02f)
        visibility[23] = 0.70f
        visibility[24] = 0.85f

        // LAnkle (MP 27 -> Body25 14), RAnkle (MP 28 -> Body25 11): below hips -> positive Y
        normalized[27] = floatArrayOf(0.58f, 0.85f, 0.0f)
        normalized[28] = floatArrayOf(0.42f, 0.85f, 0.0f)
        world[27] = floatArrayOf(0.12f, 0.82f, 0.0f)
        world[28] = floatArrayOf(-0.12f, 0.82f, 0.0f)

        // LFootIndex (MP 31 -> Body25 19, 20), RHeel (MP 30 -> Body25 24): lowest points
        normalized[31] = floatArrayOf(0.62f, 0.90f, 0.0f)
        normalized[30] = floatArrayOf(0.38f, 0.90f, 0.0f)
        world[31] = floatArrayOf(0.12f, 0.90f, 0.0f)
        world[30] = floatArrayOf(-0.12f, 0.90f, 0.0f)

        val result = MediaPipePoseWrapper.convertRawLandmarks(
            normalizedXyz = normalized,
            worldXyz = world,
            visibility = visibility,
            imgWidth = imgWidth,
            imgHeight = imgHeight,
            bodyType = BodyType.BODY25
        )

        assertEquals(1, result.persons2D.size)
        assertEquals(1, result.persons3D.size)

        val p2d = result.persons2D[0]
        val p3d = result.persons3D[0]
        assertEquals(25, p2d.keypoints.size)
        assertEquals(25, p3d.keypoints.size)
        assertEquals(BodyType.BODY25, p2d.bodyType)

        // Verify 2D pixel scaling
        assertEquals(500f, p2d.keypoints[0].x, 1e-3f)
        assertEquals(160f, p2d.keypoints[0].y, 1e-3f)
        assertEquals(0.99f, p2d.keypoints[0].confidence, 1e-4f)

        assertEquals(400f, p2d.keypoints[2].x, 1e-3f)
        assertEquals(280f, p2d.keypoints[2].y, 1e-3f)
        assertEquals(600f, p2d.keypoints[5].x, 1e-3f)
        assertEquals(280f, p2d.keypoints[5].y, 1e-3f)

        // Preserve hip-relative metric coordinates; never ground every pose or invent translation.
        assertEquals(0.70f, p3d.keypoints[0].y, 1e-4f)
        assertEquals(0.50f, p3d.keypoints[1].y, 1e-4f)
        assertEquals(0.00f, p3d.keypoints[8].y, 1e-4f)
        assertEquals(-0.82f, p3d.keypoints[11].y, 1e-4f)
        assertEquals(-0.90f, p3d.keypoints[19].y, 1e-4f)
        assertTrue("Nose must be above Neck", p3d.keypoints[0].y > p3d.keypoints[1].y)
        assertTrue("Neck must be above MidHip", p3d.keypoints[1].y > p3d.keypoints[8].y)
        assertTrue("MidHip must be above Ankle", p3d.keypoints[8].y > p3d.keypoints[11].y)

        // Verify tight bounding box
        assertEquals(5, p2d.bbox.size)
        assertEquals(356f, p2d.bbox[0], 1e-2f)
        assertEquals(104f, p2d.bbox[1], 1e-2f)
        assertEquals(644f, p2d.bbox[2], 1e-2f)
        assertEquals(776f, p2d.bbox[3], 1e-2f)
        assertTrue("bbox mean confidence should be in (0.7, 1.0)", p2d.bbox[4] in 0.7f..1.0f)
    }

    @Test
    fun convertRawLandmarks_preserves33JointsForMediaPipe33AndHandlesEmptyInput() {
        val empty = MediaPipePoseWrapper.convertRawLandmarks(
            normalizedXyz = emptyList(),
            worldXyz = emptyList(),
            visibility = FloatArray(0),
            imgWidth = 640,
            imgHeight = 480
        )
        assertTrue(empty.persons2D.isEmpty())
        assertTrue(empty.persons3D.isEmpty())

        val norm = List(33) { i -> floatArrayOf(0.2f + i * 0.015f, 0.1f + i * 0.02f, 0f) }
        val world = List(33) { i -> floatArrayOf(i * 0.01f, i * 0.02f, 0.1f) }
        val vis = FloatArray(33) { 0.85f }

        val mpResult = MediaPipePoseWrapper.convertRawLandmarks(
            normalizedXyz = norm,
            worldXyz = world,
            visibility = vis,
            imgWidth = 640,
            imgHeight = 480,
            bodyType = BodyType.MEDIAPIPE33
        )
        assertEquals(1, mpResult.persons2D.size)
        assertEquals(33, mpResult.persons2D[0].keypoints.size)
        assertEquals(33, mpResult.persons3D[0].keypoints.size)
        assertEquals(BodyType.MEDIAPIPE33, mpResult.persons2D[0].bodyType)
        assertEquals(0.2f * 640f, mpResult.persons2D[0].keypoints[0].x, 1e-3f)
        assertEquals(0.1f * 480f, mpResult.persons2D[0].keypoints[0].y, 1e-3f)
    }

    @Test
    fun missingWorldLandmarksDoNotFabricateMetricDepth() {
        val result = MediaPipePoseWrapper.convertRawLandmarks(
            List(33) { floatArrayOf(0.5f, 0.5f, 0f) }, emptyList(),
            FloatArray(33) { 1f }, 640, 480
        )
        assertEquals(1, result.persons2D.size)
        assertTrue(result.persons3D.isEmpty())
    }

    @Test
    fun imageTranslationDoesNotInventWorldTranslation() {
        val world = List(33) { floatArrayOf(0.1f, 0.2f, 0.3f) }
        fun convert(x: Float) = MediaPipePoseWrapper.convertRawLandmarks(
            List(33) { floatArrayOf(x, 0.5f, 0f) }, world,
            FloatArray(33) { 1f }, 640, 480
        )
        assertEquals(convert(0.2f).persons3D, convert(0.8f).persons3D)
    }
}
