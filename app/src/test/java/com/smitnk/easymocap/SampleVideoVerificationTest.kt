package com.smitnk.easymocap

import com.google.gson.JsonParser
import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.estimator.MediaPipePoseWrapper
import com.smitnk.easymocap.core.io.VideoFrameExtractor
import com.smitnk.easymocap.core.pipeline.DemoRunners
import com.smitnk.easymocap.core.pipeline.MocapFrame
import com.smitnk.easymocap.core.smpl.SmplBodyModel
import com.smitnk.easymocap.core.smpl.SmplParams
import com.smitnk.easymocap.core.stickfigure.StickFigureBuilder3D
import com.smitnk.easymocap.core.stickfigure.StickFigureStyle
import com.smitnk.easymocap.render.OrbitCamera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.sqrt

/**
 * End-to-end verification test against real MediaPipe Pose Landmarker detections extracted
 * from the user's 10-second sample video (`1000715568.mp4`), plus full-duration timestamp
 * sampling and external `.obj` character mesh skinning.
 */
class SampleVideoVerificationTest {

    @Test
    fun sampleGymnastVideo_isRightSideUpWhenStanding_invertsOnlyOnHandstand_andMovesSmoothly() {
        val stream = javaClass.classLoader?.getResourceAsStream("sample_gymnast_landmarks.json")
        assertNotNull("sample_gymnast_landmarks.json fixture must exist", stream)
        val jsonText = stream!!.bufferedReader().use { it.readText() }
        val root = JsonParser.parseString(jsonText).asJsonObject
        val width = root.get("width").asInt
        val height = root.get("height").asInt
        val framesArray = root.getAsJsonArray("frames")
        assertTrue("Expected at least 30 sampled frames", framesArray.size() >= 30)

        val cam = CameraParams.defaultMonocular(width, height)
        val rawFrames = ArrayList<MocapFrame>(framesArray.size())
        val frameTimes = ArrayList<Double>(framesArray.size())

        for (i in 0 until framesArray.size()) {
            val fObj = framesArray[i].asJsonObject
            val timeSec = fObj.get("timeSec").asDouble
            frameTimes.add(timeSec)
            val normArr = fObj.getAsJsonArray("norm")
            val worldArr = fObj.getAsJsonArray("world")

            val normList = ArrayList<FloatArray>(33)
            val worldList = ArrayList<FloatArray>(33)
            val vis = FloatArray(33)
            for (j in 0 until 33) {
                val n = normArr[j].asJsonArray
                val w = worldArr[j].asJsonArray
                normList.add(floatArrayOf(n[0].asFloat, n[1].asFloat, n[2].asFloat))
                worldList.add(floatArrayOf(w[0].asFloat, w[1].asFloat, w[2].asFloat))
                vis[j] = n[3].asFloat
            }

            val det = MediaPipePoseWrapper.convertRawLandmarks(
                normalizedXyz = normList,
                worldXyz = worldList,
                visibility = vis,
                imgWidth = width,
                imgHeight = height,
                bodyType = BodyType.BODY25
            )
            rawFrames.add(
                MocapFrame(
                    frameIndex = i,
                    timestampMs = (timeSec * 1000.0).toLong(),
                    persons2D = mapOf(cam.name to det.persons2D),
                    persons3D = det.persons3D
                )
            )
        }

        val processed = DemoRunners.createStickFigurePipeline(cam).run(rawFrames)
        assertEquals(rawFrames.size, processed.size)

        // 1. Standing start (t=0.0s) and dismount (t≈9.0s) MUST be right-side up: Nose.y > MidHip.y > Ankle.y, with a hip-centered origin
        val startIdx = 0
        val endStandingIdx = frameTimes.indexOfFirst { it >= 9.0 }.coerceAtLeast(processed.lastIndex - 2)
        for (idx in listOf(startIdx, endStandingIdx)) {
            val kpts = processed[idx].persons3D.first().keypoints
            val noseY = kpts[0].y
            val midHipY = kpts[8].y
            val ankleY = 0.5f * (kpts[11].y + kpts[14].y)
            assertTrue(
                "Standing frame #$idx (t=${frameTimes[idx]}s) must be upright: noseY=$noseY > midHipY=$midHipY > ankleY=$ankleY",
                noseY > midHipY && midHipY > ankleY && kotlin.math.abs(midHipY) < 0.03f
            )
        }

        // 2. Handstand frame (t≈7.0s) MUST reflect real inversion: Ankle.y > MidHip.y > Nose.y
        val handstandIdx = frameTimes.indexOfFirst { it >= 6.9 }
        assertTrue("Expected handstand frame around 7s", handstandIdx in processed.indices)
        val hsKpts = processed[handstandIdx].persons3D.first().keypoints
        val hsAnkleY = 0.5f * (hsKpts[11].y + hsKpts[14].y)
        val hsMidHipY = hsKpts[8].y
        val hsNoseY = hsKpts[0].y
        assertTrue(
            "Handstand frame #$handstandIdx must have ankles above head: ankleY=$hsAnkleY > midHipY=$hsMidHipY > noseY=$hsNoseY",
            hsAnkleY > hsMidHipY && hsMidHipY > hsNoseY
        )

        // 3. Verify real stick-figure 3D geometry & non-zero frame-to-frame motion across the clip
        val style = StickFigureStyle()
        val orbitCam = OrbitCamera()
        val mvp = orbitCam.mvpMatrixColumnMajor(aspect = 0.6f)
        assertEquals(16, mvp.size)

        var totalDisplacement = 0.0
        var movingTransitions = 0
        for (i in 1 until processed.size) {
            val prev = processed[i - 1].persons3D.first().keypoints
            val curr = processed[i].persons3D.first().keypoints
            var frameDelta = 0.0
            for (j in 0 until 15) {
                val dx = (curr[j].x - prev[j].x).toDouble()
                val dy = (curr[j].y - prev[j].y).toDouble()
                val dz = (curr[j].z - prev[j].z).toDouble()
                frameDelta += sqrt(dx * dx + dy * dy + dz * dz)
            }
            val meanJointDelta = frameDelta / 15.0
            totalDisplacement += meanJointDelta
            if (meanJointDelta > 0.01) movingTransitions++

            val stick3D = StickFigureBuilder3D.build3D(processed[i].persons3D.first(), style)
            assertTrue("Stick 3D must have line vertices", stick3D.lineVertices.size >= 12)
            assertNotNull("Stick 3D head center must exist", stick3D.headCenter)
            assertTrue("Stick 3D head center must be finite", stick3D.headCenter!!.y.isFinite())
        }
        assertTrue(
            "Expected continuous motion across sample video, movingTransitions=$movingTransitions",
            movingTransitions >= processed.size / 2
        )
        assertTrue("Expected total displacement > 2.0m, got $totalDisplacement", totalDisplacement > 2.0)

        // Export 4 keyframes (standing start, pommel circle, handstand, dismount) for visual inspection
        val outDir = File("build/verification")
        outDir.mkdirs()
        val keyIndices = listOf(0, processed.size / 3, handstandIdx, endStandingIdx)
        val sb = StringBuilder("[\n")
        keyIndices.forEachIndexed { kIdx, frameIdx ->
            val p3 = processed[frameIdx].persons3D.first()
            val stick = StickFigureBuilder3D.build3D(p3, style)
            val hc = stick.headCenter!!
            sb.append("  {\"timeSec\": ${frameTimes[frameIdx]}, \"frameIdx\": $frameIdx, ")
            sb.append("\"head\": [${hc.x}, ${hc.y}, ${hc.z}, ${stick.headRadius}], ")
            sb.append("\"bones\": [")
            val segCount = stick.lineVertices.size / 6
            for (s in 0 until segCount) {
                val base = s * 6
                sb.append(
                    "[${stick.lineVertices[base]}, ${stick.lineVertices[base + 1]}, ${stick.lineVertices[base + 2]}, " +
                        "${stick.lineVertices[base + 3]}, ${stick.lineVertices[base + 4]}, ${stick.lineVertices[base + 5]}, " +
                        "${stick.lineColors[base]}, ${stick.lineColors[base + 1]}, ${stick.lineColors[base + 2]}]"
                )
                if (s < segCount - 1) sb.append(",")
            }
            sb.append("]}")
            if (kIdx < keyIndices.lastIndex) sb.append(",")
            sb.append("\n")
        }
        sb.append("]\n")
        File(outDir, "gymnast_stick3d_keyframes.json").writeText(sb.toString())
    }

    @Test
    fun videoFrameExtractor_coversFullDurationWithoutEarlyTruncation() {
        val ts10s = VideoFrameExtractor.buildSamplingTimestamps(durationMs = 10_000L, stepMs = 67L, maxFrames = 240)
        assertTrue("10s video should extract ~150 frames, got ${ts10s.size}", ts10s.size in 145..155)
        assertEquals(0L, ts10s.first())
        assertTrue("Last frame must reach end of 10s clip, got ${ts10s.last()}", ts10s.last() >= 9900L)

        val ts30s = VideoFrameExtractor.buildSamplingTimestamps(durationMs = 30_000L, stepMs = 67L, maxFrames = 240)
        assertEquals(240, ts30s.size)
        assertEquals(0L, ts30s.first())
        assertEquals(29_999L, ts30s.last())
    }

    @Test
    fun smplBodyModel_loadsExternalObjCharacterAndSkinsSmoothly() {
        val sampleObj = """
            # Simple humanoid prism OBJ
            v -0.25 0.0 -0.15
            v  0.25 0.0 -0.15
            v  0.25 0.0  0.15
            v -0.25 0.0  0.15
            v -0.30 1.8 -0.15
            v  0.30 1.8 -0.15
            v  0.30 1.8  0.15
            v -0.30 1.8  0.15
            f 1/1/1 2/2/1 3/3/1 4/4/1
            f 5 6 7 8
            f 1 2 6 5
            f 2 3 7 6
            f 3 4 8 7
            f 4 1 5 8
        """.trimIndent()

        val model = SmplBodyModel("neutral")
        val (verts, tris) = model.loadExternalObjMesh(sampleObj)
        assertEquals(8, verts)
        assertEquals(12, tris)

        val out = model.forwardPreview(SmplParams())
        assertEquals(8 * 3, out.vertices.size)
        assertEquals(12 * 3, out.faces.size)
        assertTrue("All skinned vertices must be finite", out.vertices.all { it.isFinite() })
    }

    @Test
    fun smplBodyModel_loadsExternalBinaryGlbCharacterAndSkinsSmoothly() {
        // Build a valid spec-compliant binary glTF 2.0 (.glb) pyramid mesh in-memory
        val verts = floatArrayOf(
            -0.3f, 0.0f, -0.2f,
             0.3f, 0.0f, -0.2f,
             0.0f, 0.0f,  0.3f,
             0.0f, 1.7f,  0.0f
        )
        val indices = shortArrayOf(0, 1, 2, 0, 1, 3, 1, 2, 3, 2, 0, 3)

        val posBytes = ByteBuffer.allocate(verts.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            verts.forEach { putFloat(it) }
        }.array()
        val idxBytes = ByteBuffer.allocate(indices.size * 2).order(ByteOrder.LITTLE_ENDIAN).apply {
            indices.forEach { putShort(it) }
        }.array()
        val rawBin = posBytes + idxBytes
        val binPad = (4 - (rawBin.size % 4)) % 4
        val binChunkData = rawBin + ByteArray(binPad)

        val jsonStr = """{"asset":{"version":"2.0"},"buffers":[{"byteLength":${rawBin.size}}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":${posBytes.size}},{"buffer":0,"byteOffset":${posBytes.size},"byteLength":${idxBytes.size}}],"accessors":[{"bufferView":0,"componentType":5126,"count":4,"type":"VEC3"},{"bufferView":1,"componentType":5123,"count":12,"type":"SCALAR"}],"meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1}]}]}"""
        val rawJson = jsonStr.toByteArray(Charsets.UTF_8)
        val jsonPad = (4 - (rawJson.size % 4)) % 4
        val jsonChunkData = rawJson + ByteArray(jsonPad) { ' '.code.toByte() }

        val totalLen = 12 + 8 + jsonChunkData.size + 8 + binChunkData.size
        val glb = ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46546C67) // glTF
            putInt(2)
            putInt(totalLen)
            putInt(jsonChunkData.size)
            putInt(0x4E4F534A) // JSON
            put(jsonChunkData)
            putInt(binChunkData.size)
            putInt(0x004E4942) // BIN
            put(binChunkData)
        }.array()

        val model = SmplBodyModel("neutral")
        val (vCount, tCount) = model.loadExternalGlbMesh(glb)
        assertEquals(4, vCount)
        assertEquals(4, tCount)

        val out = model.forwardPreview(SmplParams())
        assertEquals(4 * 3, out.vertices.size)
        assertEquals(4 * 3, out.faces.size)
        assertTrue("All GLB skinned vertices must be finite", out.vertices.all { it.isFinite() })
    }

    @Test
    fun sampleGymnastAll240Frames_exportsFullStick3DSequenceForVideoPreview() {
        val all240File = File("build/verification/sample_gymnast_all240.json")
        if (!all240File.exists()) return
        val root = JsonParser.parseString(all240File.readText()).asJsonObject
        val width = root.get("width").asInt
        val height = root.get("height").asInt
        val framesArray = root.getAsJsonArray("frames")
        val cam = CameraParams.defaultMonocular(width, height)
        val rawFrames = ArrayList<MocapFrame>(framesArray.size())
        val times = ArrayList<Double>(framesArray.size())

        for (i in 0 until framesArray.size()) {
            val fObj = framesArray[i].asJsonObject
            times.add(fObj.get("timeSec").asDouble)
            val normArr = fObj.getAsJsonArray("norm")
            val worldArr = fObj.getAsJsonArray("world")
            val normList = ArrayList<FloatArray>(33)
            val worldList = ArrayList<FloatArray>(33)
            val vis = FloatArray(33)
            for (j in 0 until 33) {
                val n = normArr[j].asJsonArray
                val w = worldArr[j].asJsonArray
                normList.add(floatArrayOf(n[0].asFloat, n[1].asFloat, n[2].asFloat))
                worldList.add(floatArrayOf(w[0].asFloat, w[1].asFloat, w[2].asFloat))
                vis[j] = n[3].asFloat
            }
            val det = MediaPipePoseWrapper.convertRawLandmarks(normList, worldList, vis, width, height, BodyType.BODY25)
            rawFrames.add(MocapFrame(i, (times[i] * 1000.0).toLong(), mapOf(cam.name to det.persons2D), det.persons3D))
        }

        val processed = DemoRunners.createStickFigurePipeline(cam).run(rawFrames)
        assertEquals(framesArray.size(), processed.size)

        val style = StickFigureStyle()
        val sb = StringBuilder("[\n")
        for (i in processed.indices) {
            val stick = StickFigureBuilder3D.build3D(processed[i].persons3D.first(), style)
            val hc = stick.headCenter!!
            sb.append("{\"t\":${times[i]},\"h\":[${hc.x},${hc.y},${hc.z},${stick.headRadius}],\"b\":[")
            val segCount = stick.lineVertices.size / 6
            for (s in 0 until segCount) {
                val base = s * 6
                sb.append("[${stick.lineVertices[base]},${stick.lineVertices[base+1]},${stick.lineVertices[base+2]},${stick.lineVertices[base+3]},${stick.lineVertices[base+4]},${stick.lineVertices[base+5]},${stick.lineColors[base]},${stick.lineColors[base+1]},${stick.lineColors[base+2]}]")
                if (s < segCount - 1) sb.append(",")
            }
            sb.append("]}")
            if (i < processed.lastIndex) sb.append(",")
            sb.append("\n")
        }
        sb.append("]\n")
        File("build/verification/gymnast_stick3d_all240.json").writeText(sb.toString())
    }
}
