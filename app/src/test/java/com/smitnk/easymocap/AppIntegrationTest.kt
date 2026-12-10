package com.smitnk.easymocap

import com.smitnk.easymocap.core.smpl.loadSyntheticSmplModel
import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.camera.CameraUtils
import com.smitnk.easymocap.core.config.ConfigLoader
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.estimator.SyntheticWalkPoseEstimator
import com.smitnk.easymocap.core.io.MocapFileWriter
import com.smitnk.easymocap.core.math.Vec3
import com.smitnk.easymocap.core.pipeline.DemoRunners
import com.smitnk.easymocap.core.pipeline.MocapFrame
import com.smitnk.easymocap.core.stickfigure.StickFigureBuilder3D
import com.smitnk.easymocap.core.stickfigure.StickFigureRenderer2D
import com.smitnk.easymocap.core.stickfigure.StickFigureStyle
import com.smitnk.easymocap.core.stickfigure.StickFigureTheme
import com.smitnk.easymocap.core.visualize.SkelModel
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

class AppIntegrationTest {

    @Test
    fun fullEndToEndEasyMocapAndStickFigurePipeline_producesValidOutputs() {
        // 1. Load real EasyMocap mocap_index.yml bundled in assets
        val indexFile = File("src/main/assets/easymocap/config/mocap_index.yml")
        assertTrue("Bundled mocap_index.yml must exist", indexFile.exists())
        val presets = ConfigLoader.parseMocapIndex(indexFile.readText())
        assertTrue("Should parse multiple EasyMocap presets", presets.size >= 5)

        // 2. Generate 5 frames of synthetic walking motion and run mono-smpl pipeline
        val cam = CameraParams.defaultMonocular(1080, 1920)
        val estimator = SyntheticWalkPoseEstimator(BodyType.BODY25)
        val inputFrames = (0 until 5).map { idx ->
            val det = estimator.estimateFrame(idx, 1080, 1920)
            val projected = det.persons3D.map { p3 ->
                val k2 = p3.keypoints.map { kp ->
                    val uv = CameraUtils.projectPoint(cam, Vec3(kp.x, kp.y, kp.z), applyDistortion = false)
                    Keypoint2D(uv.x, uv.y, kp.confidence)
                }
                PersonKeypoints2D(p3.personId, floatArrayOf(0f, 0f, 1080f, 1920f, 0.95f), k2, BodyType.BODY25)
            }
            MocapFrame(idx, idx * 40L, mapOf(cam.name to projected), det.persons3D)
        }

        val model = loadSyntheticSmplModel()
        val pipeline = DemoRunners.createBodyFitPipeline(model)
        val outputFrames = pipeline.run(inputFrames)
        assertTrue(outputFrames.size == 5)
        assertTrue(outputFrames.all { it.persons3D.isNotEmpty() && it.smplParams.isNotEmpty() })

        // 3. Build Stick Figure 2D, Stick Figure 3D, SkelModel 3D, and SMPL Mesh
        val style = StickFigureStyle(theme = StickFigureTheme.CLASSIC_WHITE, drawHeadCircle = true)
        val p2d = outputFrames.first().persons2D.values.first().first()
        val p3d = outputFrames.first().persons3D.first()
        val stick2D = StickFigureRenderer2D.buildGeometry(p2d, style)
        val stick3D = StickFigureBuilder3D.build3D(p3d, style)
        val skelMesh = SkelModel(BodyType.BODY25).buildMesh(p3d.keypoints)
        val smplOut = model.forward(outputFrames.first().smplParams.first())

        assertTrue(stick2D.segments.size >= 10)
        assertNotNull(stick2D.head)
        assertTrue(stick3D.lineVertices.isNotEmpty())
        assertTrue(skelMesh.vertices.isNotEmpty())
        assertTrue(smplOut.vertices.isNotEmpty())

        // 4. Export EasyMocap JSON, OBJ, and BVH to temp directory and verify
        val tmpDir = Files.createTempDirectory("easymocap_e2e").toFile()
        try {
            val k2File = File(tmpDir, "000000_2d.json")
            val k3File = File(tmpDir, "000000_3d.json")
            val smplFile = File(tmpDir, "000000_smpl.json")
            val objFile = File(tmpDir, "000000.obj")
            val bvhFile = File(tmpDir, "motion.bvh")

            MocapFileWriter.writeKeypoints2DJson(k2File, listOf(p2d), 1080, 1920)
            MocapFileWriter.writeKeypoints3DJson(k3File, listOf(p3d))
            MocapFileWriter.writeSmplParamsJson(smplFile, outputFrames.first().smplParams)
            MocapFileWriter.writeObjMesh(objFile, smplOut.vertices, smplOut.faces)
            MocapFileWriter.writeBvhMotion(bvhFile, outputFrames.map { it.smplParams.first() }, model)

            assertTrue(k2File.length() > 100)
            assertTrue(k3File.length() > 100)
            assertTrue(smplFile.length() > 100)
            assertTrue(objFile.length() > 100)
            assertTrue(bvhFile.readText().contains("HIERARCHY"))
        } finally {
            tmpDir.deleteRecursively()
        }
    }
}
