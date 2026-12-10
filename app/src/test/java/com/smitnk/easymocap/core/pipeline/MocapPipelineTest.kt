package com.smitnk.easymocap.core.pipeline

import com.smitnk.easymocap.core.smpl.loadSyntheticSmplModel
import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.camera.CameraUtils
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.dataset.SkeletonConfig
import com.smitnk.easymocap.core.math.Mat3
import com.smitnk.easymocap.core.math.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class MocapPipelineTest {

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

    private fun shiftSkeleton(kpts: List<Keypoint3D>, dx: Float, dy: Float = 0f, dz: Float = 0f): List<Keypoint3D> =
        kpts.map { Keypoint3D(it.x + dx, it.y + dy, it.z + dz, it.confidence) }

    private fun projectPerson2D(
        camera: CameraParams,
        skeleton3D: List<Keypoint3D>,
        personId: Int = 0
    ): PersonKeypoints2D {
        val kpts2d = skeleton3D.map { pt ->
            val uv = CameraUtils.projectPoint(camera, Vec3(pt.x, pt.y, pt.z), applyDistortion = false)
            Keypoint2D(uv.x, uv.y, confidence = 0.95f)
        }
        val minX = kpts2d.minOf { it.x }
        val minY = kpts2d.minOf { it.y }
        val maxX = kpts2d.maxOf { it.x }
        val maxY = kpts2d.maxOf { it.y }
        return PersonKeypoints2D(
            personId = personId,
            bbox = floatArrayOf(minX, minY, maxX, maxY, 0.98f),
            keypoints = kpts2d,
            bodyType = BodyType.BODY25
        )
    }

    private fun meanJointErrorMeters(gt: List<Keypoint3D>, pred: List<Keypoint3D>): Float {
        var sum = 0.0
        var count = 0
        for (i in gt.indices) {
            val p = pred[i]
            if (p.confidence > 0f) {
                val dx = (gt[i].x - p.x).toDouble()
                val dy = (gt[i].y - p.y).toDouble()
                val dz = (gt[i].z - p.z).toDouble()
                sum += sqrt(dx * dx + dy * dy + dz * dz)
                count++
            }
        }
        return if (count > 0) (sum / count).toFloat() else Float.POSITIVE_INFINITY
    }

    @Test
    fun mv1pPipeline_threeFrameSequence_reconstructs3DKeypointsFitsSmplAndEmitsProgress() {
        val cameras = createFourCameraRig()
        val baseTPose = SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25)
        val gtFrames = listOf(
            shiftSkeleton(baseTPose, dx = 0.00f),
            shiftSkeleton(baseTPose, dx = 0.15f),
            shiftSkeleton(baseTPose, dx = 0.30f)
        )

        val inputFrames = gtFrames.mapIndexed { idx, gt ->
            val perCam = cameras.associate { cam ->
                cam.name to listOf(projectPerson2D(cam, gt, personId = 0))
            }
            MocapFrame(
                frameIndex = idx,
                timestampMs = idx * 33L,
                persons2D = perCam
            )
        }

        val progressLog = mutableListOf<PipelineProgress>()
        val pipeline = DemoRunners.createMv1pPipeline(cameras, enableSmplFit = true, model = loadSyntheticSmplModel())
        val outputFrames = pipeline.run(inputFrames) { progressLog.add(it) }

        assertEquals(3, outputFrames.size)
        for (i in outputFrames.indices) {
            val frame = outputFrames[i]
            assertEquals(1, frame.persons3D.size)
            assertEquals(25, frame.persons3D[0].keypoints.size)

            val err = meanJointErrorMeters(gtFrames[i], frame.persons3D[0].keypoints)
            assertTrue("Frame $i 3D triangulation error expected < 0.01m, got ${err}m", err < 0.01f)

            assertEquals(1, frame.smplParams.size)
            val smpl = frame.smplParams[0]
            assertEquals(0, smpl.id)
            assertEquals(69, smpl.poses.size)
            assertEquals(10, smpl.shapes.size)
            assertTrue("SMPL rh must be finite", smpl.rh.all { it.isFinite() })
            assertTrue("SMPL th must be finite", smpl.th.all { it.isFinite() })
            assertTrue("SMPL poses must be finite", smpl.poses.all { it.isFinite() })
        }

        // 2 stages * 3 frames (atStep) + 2 stages (atFinal) = 8 progress events
        assertEquals(8, progressLog.size)
        assertTrue(progressLog.all { it.totalFrames == 3 })
        assertEquals("mv1p_triangulate", progressLog[0].stageName)
        assertEquals(1, progressLog[0].currentFrame)
        assertEquals("smpl_fit", progressLog.last().stageName)
        assertEquals(3, progressLog.last().currentFrame)
    }

    @Test
    fun monoSmplPipeline_threeFrameSequence_lifts3DFitsSmplAndEmitsProgress() {
        val camera = buildLookAtCamera(
            name = "cam0",
            cameraCenter = Vec3(0f, 1.0f, 3.0f),
            lookAt = Vec3(0f, 1.0f, 0f)
        )
        val baseTPose = SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25)
        val gtFrames = listOf(
            shiftSkeleton(baseTPose, dx = -0.10f),
            shiftSkeleton(baseTPose, dx = 0.00f),
            shiftSkeleton(baseTPose, dx = 0.10f)
        )

        val inputFrames = gtFrames.mapIndexed { idx, gt ->
            MocapFrame(
                frameIndex = idx,
                timestampMs = idx * 33L,
                persons2D = mapOf(camera.name to listOf(projectPerson2D(camera, gt, personId = 0)))
            )
        }

        val progressLog = mutableListOf<PipelineProgress>()
        val pipeline = DemoRunners.createMonoSmplPipeline(camera, loadSyntheticSmplModel(), enableSmoothing = true)
        val outputFrames = pipeline.run(inputFrames) { progressLog.add(it) }

        assertEquals(3, outputFrames.size)
        for (frame in outputFrames) {
            assertEquals(1, frame.persons3D.size)
            assertEquals(25, frame.persons3D[0].keypoints.size)
            assertTrue(
                "Lifted 3D joints must be finite and positive confidence",
                frame.persons3D[0].keypoints.all {
                    it.x.isFinite() && it.y.isFinite() && it.z.isFinite() && it.confidence > 0f
                }
            )

            assertEquals(1, frame.smplParams.size)
            val smpl = frame.smplParams[0]
            assertTrue("SMPL rh must be finite", smpl.rh.all { it.isFinite() })
            assertTrue("SMPL th must be finite", smpl.th.all { it.isFinite() })
            assertTrue("SMPL poses must be finite", smpl.poses.all { it.isFinite() })
            assertTrue("SMPL shapes must be finite", smpl.shapes.all { it.isFinite() })
        }

        // 2 stages * 3 frames (atStep) + 2 stages (atFinal) = 8 progress events
        assertEquals(8, progressLog.size)
        assertTrue(progressLog.any { it.stageName == "mono_lift_3d" })
        assertTrue(progressLog.any { it.stageName == "smpl_fit" })
        assertTrue(progressLog.all { it.totalFrames == 3 })
    }

    @Test
    fun mirrorPipeline_twoViewVirtualCamera_reconstructs3DKeypointsAndSmpl() {
        val camera = buildLookAtCamera(
            name = "cam0",
            cameraCenter = Vec3(1.2f, 1.1f, 3.0f),
            lookAt = Vec3(0f, 1.0f, 0f)
        )
        val mirrorNormal = Vec3(0f, 0f, 1f)
        val mirrorOffset = 1.5f // Mirror plane at z = -1.5
        val virtualCam = CameraUtils.mirrorCamera(camera, mirrorNormal, mirrorOffset)

        val baseTPose = SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25)
        val gtFrames = listOf(
            shiftSkeleton(baseTPose, dx = 0.0f),
            shiftSkeleton(baseTPose, dx = 0.05f),
            shiftSkeleton(baseTPose, dx = 0.10f)
        )

        val inputFrames = gtFrames.mapIndexed { idx, gt ->
            val realDet = projectPerson2D(camera, gt, personId = 0)
            val mirrorDet = projectPerson2D(virtualCam, gt, personId = 1)
            MocapFrame(
                frameIndex = idx,
                timestampMs = idx * 33L,
                persons2D = mapOf(camera.name to listOf(realDet, mirrorDet))
            )
        }

        val pipeline = DemoRunners.createMirrorPipeline(camera, mirrorNormal, mirrorOffset, loadSyntheticSmplModel())
        val outputFrames = pipeline.run(inputFrames)

        assertEquals(3, outputFrames.size)
        for (i in outputFrames.indices) {
            val frame = outputFrames[i]
            assertEquals(1, frame.persons3D.size)
            val err = meanJointErrorMeters(gtFrames[i], frame.persons3D[0].keypoints)
            assertTrue("Mirror frame $i 3D error expected < 0.01m, got ${err}m", err < 0.01f)
            assertEquals(1, frame.smplParams.size)
        }
    }

    @Test
    fun stickFigurePipeline_threeFrameSequence_producesSmoothed3DWithoutSmpl() {
        val camera = buildLookAtCamera(
            name = "cam0",
            cameraCenter = Vec3(0f, 1.0f, 3.0f),
            lookAt = Vec3(0f, 1.0f, 0f)
        )
        val baseTPose = SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25)
        val inputFrames = (0 until 3).map { idx ->
            val gt = shiftSkeleton(baseTPose, dx = idx * 0.08f)
            MocapFrame(
                frameIndex = idx,
                timestampMs = idx * 33L,
                persons2D = mapOf(camera.name to listOf(projectPerson2D(camera, gt, personId = 0)))
            )
        }

        val progressLog = mutableListOf<PipelineProgress>()
        val pipeline = DemoRunners.createStickFigurePipeline(camera)
        val outputFrames = pipeline.run(inputFrames) { progressLog.add(it) }

        assertEquals(3, outputFrames.size)
        for (frame in outputFrames) {
            assertEquals(1, frame.persons3D.size)
            assertEquals(25, frame.persons3D[0].keypoints.size)
            assertTrue("Stick-figure pipeline should skip SMPL fitting", frame.smplParams.isEmpty())
        }
        assertEquals(8, progressLog.size)
    }

    @Test
    fun mvmpPipeline_twoPersons_matchesAndTriangulatesBoth() {
        val cameras = createFourCameraRig()
        val baseTPose = SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25)
        val personA = shiftSkeleton(baseTPose, dx = -0.9f, dz = -0.5f)
        val personB = shiftSkeleton(baseTPose, dx = 0.9f, dz = 0.6f)

        val inputFrames = (0 until 2).map { idx ->
            val perCam = cameras.associate { cam ->
                cam.name to listOf(
                    projectPerson2D(cam, personA, personId = 0),
                    projectPerson2D(cam, personB, personId = 1)
                )
            }
            MocapFrame(
                frameIndex = idx,
                timestampMs = idx * 33L,
                persons2D = perCam
            )
        }

        val pipeline = DemoRunners.createMvmpPipeline(cameras, enableSmplFit = false)
        val outputFrames = pipeline.run(inputFrames)

        assertEquals(2, outputFrames.size)
        for (frame in outputFrames) {
            assertEquals(2, frame.persons3D.size)
            assertTrue(frame.persons3D.all { it.keypoints.size == 25 })
        }
    }

    @Test
    fun pipeline_executesAllAtStepBeforeAtFinal() {
        val events = mutableListOf<String>()
        val stageA = object : MocapStage {
            override val name = "stage_a"
            override fun atStep(frame: MocapFrame, stepIndex: Int): MocapFrame {
                events.add("A:step:$stepIndex")
                return frame
            }

            override fun atFinal(frames: List<MocapFrame>): List<MocapFrame> {
                events.add("A:final")
                return frames
            }
        }
        val stageB = object : MocapStage {
            override val name = "stage_b"
            override fun atStep(frame: MocapFrame, stepIndex: Int): MocapFrame {
                events.add("B:step:$stepIndex")
                return frame
            }

            override fun atFinal(frames: List<MocapFrame>): List<MocapFrame> {
                events.add("B:final")
                return frames
            }
        }

        val frames = (0 until 3).map { MocapFrame(frameIndex = it, timestampMs = it * 33L) }
        MocapPipeline(listOf(stageA, stageB)).run(frames)

        assertEquals(
            listOf(
                "A:step:0", "B:step:0",
                "A:step:1", "B:step:1",
                "A:step:2", "B:step:2",
                "A:final", "B:final"
            ),
            events
        )
    }
}
