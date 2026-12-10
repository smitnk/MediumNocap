package com.smitnk.easymocap.core.dataset

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SkeletonConfigTest {

    @Test
    fun topologiesHaveExactJointCountsAndValidKintreeBounds() {
        val expectedCounts = mapOf(
            BodyType.BODY25 to 25,
            BodyType.BODY15 to 15,
            BodyType.COCO to 17,
            BodyType.MPII to 16,
            BodyType.SMPL to 24,
            BodyType.SMPLH to 52,
            BodyType.MEDIAPIPE33 to 33
        )

        for (bodyType in BodyType.values()) {
            val topo = SkeletonConfig.getTopology(bodyType)
            assertEquals("bodyType mismatch", bodyType, topo.bodyType)
            assertEquals("nJoints mismatch for $bodyType", expectedCounts.getValue(bodyType), topo.nJoints)
            assertEquals("jointNames size mismatch for $bodyType", topo.nJoints, topo.jointNames.size)
            assertTrue("kintree should not be empty for $bodyType", topo.kintree.isNotEmpty())
            assertTrue("headJointIndex out of range for $bodyType", topo.headJointIndex in 0 until topo.nJoints)

            if (topo.neckJointIndex != -1) {
                assertTrue("neckJointIndex out of range for $bodyType", topo.neckJointIndex in 0 until topo.nJoints)
            }
            if (topo.hipCenterIndex != -1) {
                assertTrue("hipCenterIndex out of range for $bodyType", topo.hipCenterIndex in 0 until topo.nJoints)
            }

            for ((u, v) in topo.kintree) {
                assertTrue("Edge start $u out of bounds for $bodyType", u in 0 until topo.nJoints)
                assertTrue("Edge end $v out of bounds for $bodyType", v in 0 until topo.nJoints)
                assertTrue("Self-loop ($u, $v) in $bodyType", u != v)
            }
        }
    }

    @Test
    fun mediaPipe33ToBody25ComputesNeckAndMidHipMidpointsAccurately() {
        val mp = MutableList(33) { i ->
            Keypoint2D(x = i * 10f, y = i * 20f, confidence = 0.9f)
        }
        // Set LShoulder (11), RShoulder (12), LHip (23), RHip (24) explicitly
        mp[11] = Keypoint2D(x = 120f, y = 200f, confidence = 0.85f) // LShoulder
        mp[12] = Keypoint2D(x = 80f, y = 210f, confidence = 0.65f)  // RShoulder
        mp[23] = Keypoint2D(x = 115f, y = 400f, confidence = 0.95f) // LHip
        mp[24] = Keypoint2D(x = 85f, y = 410f, confidence = 0.70f)  // RHip
        mp[0] = Keypoint2D(x = 100f, y = 120f, confidence = 0.99f)  // Nose
        mp[31] = Keypoint2D(x = 118f, y = 700f, confidence = 0.80f) // LFootIndex
        mp[32] = Keypoint2D(x = 82f, y = 702f, confidence = 0.75f)  // RFootIndex

        val body25 = SkeletonConfig.mediaPipe33ToBody25(mp)
        assertEquals(25, body25.size)

        // Direct mappings
        assertEquals(mp[0], body25[0])   // Nose
        assertEquals(mp[12], body25[2])  // RShoulder
        assertEquals(mp[11], body25[5])  // LShoulder
        assertEquals(mp[24], body25[9])  // RHip
        assertEquals(mp[23], body25[12]) // LHip
        assertEquals(mp[31], body25[19]) // LBigToe
        assertEquals(mp[31], body25[20]) // LSmallToe
        assertEquals(mp[32], body25[22]) // RBigToe
        assertEquals(mp[32], body25[23]) // RSmallToe

        // Neck (1) = mid(LShoulder, RShoulder), conf = min
        assertEquals(100f, body25[1].x, 1e-4f)
        assertEquals(205f, body25[1].y, 1e-4f)
        assertEquals(0.65f, body25[1].confidence, 1e-4f)

        // MidHip (8) = mid(LHip, RHip), conf = min
        assertEquals(100f, body25[8].x, 1e-4f)
        assertEquals(405f, body25[8].y, 1e-4f)
        assertEquals(0.70f, body25[8].confidence, 1e-4f)
    }

    @Test
    fun mediaPipe33ToBody25_3DComputesNeckAndMidHipMidpointsAccurately() {
        val mp3d = MutableList(33) { i ->
            Keypoint3D(x = i * 0.01f, y = i * 0.02f, z = i * 0.03f, confidence = 0.9f)
        }
        mp3d[11] = Keypoint3D(0.15f, 1.40f, 0.02f, 0.80f)  // LShoulder
        mp3d[12] = Keypoint3D(-0.15f, 1.42f, -0.02f, 0.60f) // RShoulder
        mp3d[23] = Keypoint3D(0.10f, 0.90f, 0.04f, 0.90f)   // LHip
        mp3d[24] = Keypoint3D(-0.10f, 0.94f, -0.04f, 0.50f) // RHip

        val body25 = SkeletonConfig.mediaPipe33ToBody25_3D(mp3d)
        assertEquals(25, body25.size)

        // Neck
        assertEquals(0.0f, body25[1].x, 1e-5f)
        assertEquals(1.41f, body25[1].y, 1e-5f)
        assertEquals(0.0f, body25[1].z, 1e-5f)
        assertEquals(0.60f, body25[1].confidence, 1e-5f)

        // MidHip
        assertEquals(0.0f, body25[8].x, 1e-5f)
        assertEquals(0.92f, body25[8].y, 1e-5f)
        assertEquals(0.0f, body25[8].z, 1e-5f)
        assertEquals(0.50f, body25[8].confidence, 1e-5f)
    }

    @Test
    fun body25ToSmpl24MapsAll24JointsCorrectly() {
        val body25 = SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25)
        val smpl = SkeletonConfig.body25ToSmpl24(body25)

        assertEquals(24, smpl.size)
        // Pelvis, hips, knees, ankles, neck, head, shoulders/arms, elbows, wrists
        assertEquals(body25[8], smpl[0])   // MidHip
        assertEquals(body25[12], smpl[1])  // LUpLeg
        assertEquals(body25[9], smpl[2])   // RUpLeg
        assertEquals(body25[13], smpl[4])  // LLeg
        assertEquals(body25[10], smpl[5])  // RLeg
        assertEquals(body25[14], smpl[7])  // LFoot
        assertEquals(body25[11], smpl[8])  // RFoot
        assertEquals(body25[19], smpl[10]) // LToeBase
        assertEquals(body25[22], smpl[11]) // RToeBase
        assertEquals(body25[1], smpl[12])  // neck
        assertEquals(body25[0], smpl[15])  // head
        assertEquals(body25[5], smpl[16])  // LArm
        assertEquals(body25[2], smpl[17])  // RArm
        assertEquals(body25[6], smpl[18])  // LForeArm
        assertEquals(body25[3], smpl[19])  // RForeArm
        assertEquals(body25[7], smpl[20])  // LHand
        assertEquals(body25[4], smpl[21])  // RHand

        // Spine joints should strictly ascend in Y from MidHip to Neck
        assertTrue(smpl[0].y < smpl[3].y)
        assertTrue(smpl[3].y < smpl[6].y)
        assertTrue(smpl[6].y < smpl[9].y)
        assertTrue(smpl[9].y < smpl[12].y)
    }

    @Test
    fun neutralTPoseHasAnatomicalHeightAndBoundsAcrossBodyTypes() {
        val body25 = SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25)
        assertEquals(25, body25.size)

        val minY = body25.minOf { it.y }
        val maxY = body25.maxOf { it.y }
        val minX = body25.minOf { it.x }
        val maxX = body25.maxOf { it.x }

        // Feet at y = 0, eyes/head near 1.65-1.72m, armspan ~1.37m (wrist-to-wrist)
        assertEquals(0.0f, minY, 1e-4f)
        assertTrue("Expected T-pose eye/head height in [1.60, 1.75]m, got $maxY", maxY in 1.60f..1.75f)
        assertTrue("Expected symmetric T-pose armspan > 1.2m", (maxX - minX) > 1.20f)
        assertEquals(0.0f, (minX + maxX) * 0.5f, 0.02f)

        // Verify all BodyTypes generate the exact expected joint count
        for (bodyType in BodyType.values()) {
            val pose = SkeletonConfig.generateNeutralTPose3D(bodyType)
            assertEquals(
                "T-pose joint count mismatch for $bodyType",
                SkeletonConfig.getTopology(bodyType).nJoints,
                pose.size
            )
        }

        // MPII includes head_top explicitly at 1.72m
        val mpii = SkeletonConfig.generateNeutralTPose3D(BodyType.MPII)
        assertEquals(1.72f, mpii[9].y, 1e-4f)
    }
}
