package com.smitnk.easymocap.core.io

import com.smitnk.easymocap.core.smpl.loadSyntheticSmplModel
import com.google.gson.JsonParser
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.dataset.PersonKeypoints3D
import com.smitnk.easymocap.core.pipeline.MocapFrame
import com.smitnk.easymocap.core.smpl.SmplParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class MocapFileWriterTest {

    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun testKeypoints2DJsonRoundTripAndSchema() {
        val file = File(tempFolder.root, "annots/000001.json")
        val person0 = PersonKeypoints2D(
            personId = 0,
            bbox = floatArrayOf(100f, 50f, 320f, 480f, 0.96f),
            keypoints = List(25) { i ->
                Keypoint2D(x = 120f + i * 5f, y = 80f + i * 10f, confidence = 0.85f)
            },
            bodyType = BodyType.BODY25
        )
        val person1 = PersonKeypoints2D(
            personId = 1,
            bbox = floatArrayOf(500f, 60f, 700f, 460f, 0.91f),
            keypoints = List(25) { i ->
                Keypoint2D(x = 520f + i * 4f, y = 90f + i * 8f, confidence = 0.78f)
            },
            bodyType = BodyType.BODY25
        )

        MocapFileWriter.writeKeypoints2DJson(file, listOf(person1, person0), 1920, 1080)
        assertTrue(file.exists())

        // Verify exact EasyMocap annots JSON schema
        val root = JsonParser.parseString(file.readText()).asJsonObject
        assertEquals("000001.jpg", root.get("filename").asString)
        assertEquals(1920, root.get("width").asInt)
        assertEquals(1080, root.get("height").asInt)
        val annots = root.getAsJsonArray("annots")
        assertEquals(2, annots.size())
        assertTrue(annots[0].asJsonObject.has("personID"))
        assertTrue(annots[0].asJsonObject.has("bbox"))
        assertTrue(annots[0].asJsonObject.has("keypoints"))

        // Verify round-trip (sorted by personId)
        val loaded = MocapFileWriter.readKeypoints2DJson(file)
        assertEquals(2, loaded.size)
        assertEquals(0, loaded[0].personId)
        assertEquals(1, loaded[1].personId)
        assertEquals(BodyType.BODY25, loaded[0].bodyType)
        assertEquals(5, loaded[0].bbox.size)
        assertEquals(100f, loaded[0].bbox[0], 1e-4f)
        assertEquals(0.96f, loaded[0].bbox[4], 1e-4f)
        assertEquals(25, loaded[0].keypoints.size)
        assertEquals(125f, loaded[0].keypoints[1].x, 1e-4f)
        assertEquals(90f, loaded[0].keypoints[1].y, 1e-4f)
        assertEquals(0.85f, loaded[0].keypoints[1].confidence, 1e-4f)
    }

    @Test
    fun testKeypoints3DJsonRoundTripAndSchema() {
        val file = File(tempFolder.root, "keypoints3d/000000.json")
        val person = PersonKeypoints3D(
            personId = 0,
            keypoints = List(25) { i ->
                Keypoint3D(
                    x = i * 0.05f,
                    y = 1.0f - i * 0.02f,
                    z = 2.5f + i * 0.01f,
                    confidence = 0.92f
                )
            },
            bodyType = BodyType.BODY25
        )

        MocapFileWriter.writeKeypoints3DJson(file, listOf(person))
        assertTrue(file.exists())

        // Verify exact EasyMocap [{"id": 0, "keypoints3d": [[x,y,z,c], ...]}] schema
        val root = JsonParser.parseString(file.readText()).asJsonArray
        assertEquals(1, root.size())
        val entry = root[0].asJsonObject
        assertEquals(0, entry.get("id").asInt)
        val kpts3d = entry.getAsJsonArray("keypoints3d")
        assertEquals(25, kpts3d.size())
        assertEquals(4, kpts3d[0].asJsonArray.size())

        // Verify round-trip
        val loaded = MocapFileWriter.readKeypoints3DJson(file)
        assertEquals(1, loaded.size)
        assertEquals(0, loaded[0].personId)
        assertEquals(25, loaded[0].keypoints.size)
        assertEquals(0.25f, loaded[0].keypoints[5].x, 1e-5f)
        assertEquals(0.90f, loaded[0].keypoints[5].y, 1e-5f)
        assertEquals(2.55f, loaded[0].keypoints[5].z, 1e-5f)
        assertEquals(0.92f, loaded[0].keypoints[5].confidence, 1e-5f)
    }

    @Test
    fun testSmplParamsJsonFormatAndRoundTrip() {
        val file = File(tempFolder.root, "smpl/000000.json")
        val poses = FloatArray(69) { i -> (i % 7) * 0.05f }
        val shapes = FloatArray(10) { i -> (i - 5) * 0.1f }
        val params = SmplParams(
            id = 2,
            rh = floatArrayOf(0.1f, -0.2f, 0.3f),
            th = floatArrayOf(0.5f, 1.1f, 3.2f),
            poses = poses,
            shapes = shapes
        )

        MocapFileWriter.writeSmplParamsJson(file, listOf(params))
        assertTrue(file.exists())

        // Verify exact EasyMocap [{"id": ..., "Rh": [[...]], "Th": [[...]], "poses": [[...]], "shapes": [[...]]}]
        val root = JsonParser.parseString(file.readText()).asJsonArray
        assertEquals(1, root.size())
        val obj = root[0].asJsonObject
        assertEquals(2, obj.get("id").asInt)
        assertEquals(1, obj.getAsJsonArray("Rh").size())
        assertEquals(3, obj.getAsJsonArray("Rh")[0].asJsonArray.size())
        assertEquals(1, obj.getAsJsonArray("Th").size())
        assertEquals(3, obj.getAsJsonArray("Th")[0].asJsonArray.size())
        assertEquals(1, obj.getAsJsonArray("poses").size())
        assertEquals(69, obj.getAsJsonArray("poses")[0].asJsonArray.size())
        assertEquals(1, obj.getAsJsonArray("shapes").size())
        assertEquals(10, obj.getAsJsonArray("shapes")[0].asJsonArray.size())

        // Verify round-trip
        val loaded = MocapFileWriter.readSmplParamsJson(file)
        assertEquals(1, loaded.size)
        assertEquals(2, loaded[0].id)
        assertEquals(0.1f, loaded[0].rh[0], 1e-5f)
        assertEquals(3.2f, loaded[0].th[2], 1e-5f)
        assertEquals(poses[10], loaded[0].poses[10], 1e-5f)
        assertEquals(shapes[7], loaded[0].shapes[7], 1e-5f)
    }

    @Test
    fun testWriteObjMeshVertexAndFaceLines() {
        val file = File(tempFolder.root, "mesh/body.obj")
        val vertices = floatArrayOf(
            0f, 0f, 0f,
            1f, 0f, 0f,
            0f, 1f, 0f,
            0f, 0f, 1f
        )
        val faces = intArrayOf(
            0, 1, 2,
            0, 1, 3,
            1, 2, 3,
            0, 2, 3
        )

        MocapFileWriter.writeObjMesh(file, vertices, faces)
        assertTrue(file.exists())

        val lines = file.readLines()
        val vertexLines = lines.filter { it.startsWith("v ") }
        val faceLines = lines.filter { it.startsWith("f ") }

        assertEquals(4, vertexLines.size)
        assertEquals(4, faceLines.size)
        assertEquals("v 0.000000 0.000000 0.000000", vertexLines[0])
        assertEquals("v 1.000000 0.000000 0.000000", vertexLines[1])
        // 1-based Wavefront OBJ face indices
        assertEquals("f 1 2 3", faceLines[0])
        assertEquals("f 1 2 4", faceLines[1])
        assertEquals("f 2 3 4", faceLines[2])
        assertEquals("f 1 3 4", faceLines[3])
    }

    @Test
    fun testWriteBvhMotionHeaderAndFrames() {
        val file = File(tempFolder.root, "motion.bvh")
        val frames = listOf(
            SmplParams(
                id = 0,
                rh = floatArrayOf(0f, 0.2f, 0f),
                th = floatArrayOf(0f, 0f, 0f),
                poses = FloatArray(69),
                shapes = FloatArray(10)
            ),
            SmplParams(
                id = 0,
                rh = floatArrayOf(0f, 0.4f, 0f),
                th = floatArrayOf(0.1f, 0.02f, 0.05f),
                poses = FloatArray(69) { if (it == 0) 0.3f else 0f },
                shapes = FloatArray(10)
            )
        )

        MocapFileWriter.writeBvhMotion(file, frames, loadSyntheticSmplModel(), fps = 30f)
        assertTrue(file.exists())

        val content = file.readText()
        val lines = file.readLines()

        assertTrue("Missing HIERARCHY header", content.contains("HIERARCHY"))
        assertTrue("Missing ROOT MidHip", content.contains("ROOT MidHip"))
        assertTrue("Missing JOINT LUpLeg", content.contains("JOINT LUpLeg"))
        assertTrue("Missing JOINT head", content.contains("JOINT head"))
        assertTrue("Missing End Site", content.contains("End Site"))
        assertTrue("Missing MOTION section", content.contains("MOTION"))
        assertTrue("Missing Frames: 2", content.contains("Frames: 2"))
        assertTrue("Missing Frame Time:", content.contains("Frame Time: 0.033333"))

        // Verify each motion frame has 3 root translation + 24 * 3 Euler rotations = 75 floats
        val motionIdx = lines.indexOfFirst { it.startsWith("Frame Time:") }
        assertTrue(motionIdx >= 0)
        val dataLines = lines.drop(motionIdx + 1).filter { it.isNotBlank() }
        assertEquals(2, dataLines.size)
        for (line in dataLines) {
            val tokens = line.trim().split(Regex("\\s+"))
            assertEquals(75, tokens.size)
        }
    }

    @Test
    fun testExportSessionBundleDirectoryLayout() {
        val bundleDir = File(tempFolder.root, "session_bundle")
        val kp2d = PersonKeypoints2D(
            personId = 0,
            bbox = floatArrayOf(10f, 20f, 200f, 400f, 0.99f),
            keypoints = List(25) { Keypoint2D(50f, 50f, 0.9f) }
        )
        val kp3d = PersonKeypoints3D(
            personId = 0,
            keypoints = List(25) { Keypoint3D(0f, 1f, 2f, 0.9f) }
        )
        val smpl = SmplParams(id = 0)
        val frames = listOf(
            MocapFrame(
                frameIndex = 0,
                timestampMs = 0L,
                persons2D = mapOf("cam0" to listOf(kp2d)),
                persons3D = listOf(kp3d),
                smplParams = listOf(smpl)
            ),
            MocapFrame(
                frameIndex = 1,
                timestampMs = 33L,
                persons2D = mapOf("cam0" to listOf(kp2d)),
                persons3D = listOf(kp3d),
                smplParams = listOf(smpl)
            )
        )

        val resultDir = VideoStickFigureExporter().exportSessionBundle(bundleDir, frames, 1280, 720, loadSyntheticSmplModel())
        assertEquals(bundleDir, resultDir)
        assertTrue(File(bundleDir, "keypoints2d/000000.json").exists())
        assertTrue(File(bundleDir, "keypoints2d/000001.json").exists())
        assertTrue(File(bundleDir, "keypoints3d/000000.json").exists())
        assertTrue(File(bundleDir, "smpl/000000.json").exists())
        assertTrue(File(bundleDir, "session.json").exists())
        assertTrue(File(bundleDir, "motion.bvh").exists())
        assertTrue(File(bundleDir, "motion.bvh").readText().contains("Frames: 2"))
    }
    @Test
    fun exportSessionRetainsMissedFrameTimingWithoutWritingBvhAcrossGap() {
        val directory = File(tempFolder.root, "sparse_bundle")
        val model = loadSyntheticSmplModel()
        val frames = listOf(
            MocapFrame(0, 400L, smplParams = listOf(SmplParams())),
            MocapFrame(1, 457L),
            MocapFrame(2, 620L, smplParams = listOf(SmplParams()))
        )
        VideoStickFigureExporter().exportSessionBundle(directory, frames, 640, 480, model, source = "Live camera")
        val manifest = com.google.gson.JsonParser.parseString(File(directory, "session.json").readText()).asJsonObject
        val observations = manifest.getAsJsonArray("frames")
        assertEquals(57L, observations[1].asJsonObject.get("timestampMs").asLong)
        assertEquals(220L, observations[2].asJsonObject.get("timestampMs").asLong)
        assertTrue(manifest.get("bvh").isJsonNull)
        assertEquals("[]", File(directory, "smpl/000001.json").readText().trim())
        assertTrue(!File(directory, "motion.bvh").exists())
    }

}
