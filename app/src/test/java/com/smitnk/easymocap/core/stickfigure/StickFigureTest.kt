package com.smitnk.easymocap.core.stickfigure

import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.dataset.PersonKeypoints3D
import com.smitnk.easymocap.core.dataset.SkeletonConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class StickFigureTest {

    private fun projectTo2D(
        kps3d: List<Keypoint3D>,
        bodyType: BodyType,
        scalePx: Float = 400f
    ): PersonKeypoints2D {
        val kps2d = kps3d.map { kp ->
            Keypoint2D(
                x = 540f + kp.x * scalePx,
                y = 960f - kp.y * scalePx,
                confidence = kp.confidence
            )
        }
        return PersonKeypoints2D(
            personId = 1,
            bbox = floatArrayOf(200f, 200f, 880f, 1000f, 0.99f),
            keypoints = kps2d,
            bodyType = bodyType
        )
    }

    @Test
    fun buildGeometry2D_body25_hasCleanSegmentsAndHead() {
        val person = projectTo2D(SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25), BodyType.BODY25)
        val geom = StickFigureRenderer2D.buildGeometry(person)

        assertEquals(16, geom.segments.size)
        assertNotNull(geom.head)
        assertTrue("Head radius must be positive", geom.head!!.radius > 0f)
        assertTrue("Joint dots should be populated", geom.joints.isNotEmpty())
        assertTrue(geom.segments.all { it.x1.isFinite() && it.y1.isFinite() && it.x2.isFinite() && it.y2.isFinite() })
    }

    @Test
    fun buildGeometry2D_coco_hasCleanSegmentsAndHead() {
        val person = projectTo2D(SkeletonConfig.generateNeutralTPose3D(BodyType.COCO), BodyType.COCO)
        val geom = StickFigureRenderer2D.buildGeometry(person)

        assertEquals(14, geom.segments.size)
        assertNotNull(geom.head)
        assertTrue("COCO head radius must be positive", geom.head!!.radius > 0f)
        assertTrue(geom.joints.isNotEmpty())
    }

    @Test
    fun buildGeometry2D_smpl_hasCleanSegmentsAndHead() {
        val person = projectTo2D(SkeletonConfig.generateNeutralTPose3D(BodyType.SMPL), BodyType.SMPL)
        val geom = StickFigureRenderer2D.buildGeometry(person)

        assertEquals(21, geom.segments.size)
        assertNotNull(geom.head)
        assertTrue("SMPL head radius must be positive", geom.head!!.radius > 0f)
        assertTrue(geom.joints.isNotEmpty())
    }

    @Test
    fun buildGeometry2D_mediaPipe33_hasCleanSegmentsAndHead() {
        val person = projectTo2D(
            SkeletonConfig.generateNeutralTPose3D(BodyType.MEDIAPIPE33),
            BodyType.MEDIAPIPE33
        )
        val geom = StickFigureRenderer2D.buildGeometry(person)

        assertEquals(16, geom.segments.size)
        assertNotNull(geom.head)
        assertTrue("MediaPipe33 head radius must be positive", geom.head!!.radius > 0f)
        assertTrue(geom.joints.isNotEmpty())
    }

    @Test
    fun buildGeometry2D_confidenceFilteringDropsLowConfJoints() {
        val base = projectTo2D(SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25), BodyType.BODY25)
        val fullGeom = StickFigureRenderer2D.buildGeometry(base, StickFigureStyle(minConfidence = 0.15f))

        // Drop left arm (LElbow = 6, LWrist = 7) and right ankle (11) below threshold.
        val degradedKps = base.keypoints.mapIndexed { idx, kp ->
            if (idx == 6 || idx == 7 || idx == 11) kp.copy(confidence = 0.05f) else kp
        }
        val degradedPerson = base.copy(keypoints = degradedKps)
        val filteredGeom = StickFigureRenderer2D.buildGeometry(
            degradedPerson,
            StickFigureStyle(minConfidence = 0.15f)
        )

        // Dropping LElbow(6), LWrist(7), RAnkle(11) removes: (5->6), (6->7), (10->11), (11->22) = 4 segments.
        assertEquals(fullGeom.segments.size - 4, filteredGeom.segments.size)
        assertTrue(filteredGeom.joints.size < fullGeom.joints.size)
        assertNotNull(filteredGeom.head)
    }

    @Test
    fun buildGeometry2D_missingNoseFallsBackToTorsoLengthForHead() {
        val base = projectTo2D(SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25), BodyType.BODY25)
        val noNose = base.copy(
            keypoints = base.keypoints.mapIndexed { idx, kp ->
                if (idx == 0) kp.copy(confidence = 0.0f) else kp
            }
        )
        val geom = StickFigureRenderer2D.buildGeometry(noNose, StickFigureStyle(minConfidence = 0.15f))
        assertNotNull("Head should fall back to torso-based estimate when nose is missing", geom.head)
        assertTrue(geom.head!!.radius > 0f)
    }

    @Test
    fun build3D_body25NeutralTPose_producesFiniteVerticesColorsAndProportionalHead() {
        val kps3d = SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25)
        val person3d = PersonKeypoints3D(
            personId = 1,
            keypoints = kps3d,
            bodyType = BodyType.BODY25
        )
        val style = StickFigureStyle(theme = StickFigureTheme.EASYMOCAP_COLOR)
        val data = StickFigureBuilder3D.build3D(person3d, style)

        assertTrue("3D line vertices should be non-empty", data.lineVertices.isNotEmpty())
        assertEquals("Each segment has 2 vertices x 3 coords", 0, data.lineVertices.size % 6)
        assertEquals("Line colors must match vertex count", data.lineVertices.size, data.lineColors.size)
        assertTrue("All 3D vertices must be finite", data.lineVertices.all { it.isFinite() })
        assertTrue("All RGB color values must be in [0, 1]", data.lineColors.all { it in 0f..1f })

        assertNotNull("3D head center must be present", data.headCenter)
        assertTrue(
            "3D head radius should be proportional (~0.10-0.14m), got ${data.headRadius}",
            data.headRadius in 0.10f..0.14f
        )
        assertTrue("3D joint centers should be populated", data.jointCenters.isNotEmpty())
        assertEquals(0, data.jointCenters.size % 3)
        assertTrue(data.jointCenters.all { it.isFinite() })
    }
}
