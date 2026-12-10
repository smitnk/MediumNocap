package com.smitnk.easymocap

import com.smitnk.easymocap.core.smpl.loadSyntheticSmplModel
import com.google.gson.JsonParser
import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.estimator.MediaPipePoseWrapper
import com.smitnk.easymocap.core.pipeline.DemoRunners
import com.smitnk.easymocap.core.pipeline.MocapFrame
import com.smitnk.easymocap.core.smpl.GlbMeshLoader
import com.smitnk.easymocap.core.smpl.SmplBodyModel
import com.smitnk.easymocap.core.smpl.SmplParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * End-to-end tests for streaming binary `.glb` loading (node hierarchy transforms,
 * embedded-texture skipping, high-poly spatial decimation) and real 10-second video-driven
 * SMPL LBS character animation on the user's `1000715568.mp4` gymnast clip.
 */
class GlbCharacterVideoTest {

    @Test
    fun glbLoader_appliesBlenderMixamoNodeTransformsAndSkipsTrailingTextures() {
        // Build a humanoid mesh authored in centimeters + Z-up (rotated -90 deg X via node transform)
        // plus a 2 MB trailing dummy texture payload inside BIN to verify texture skipping.
        val (verts, faces) = buildHumanoidCapsuleMesh(scaleCm = 100f, zUp = true)
        val glbBytes = packGlb(
            verts = verts,
            faces = faces,
            nodeScale = floatArrayOf(0.01f, 0.01f, 0.01f),
            // +90 deg around X turns Z-up into Y-up: q = (sin(45), 0, 0, cos(45))
            nodeRotation = floatArrayOf(-0.70710677f, 0f, 0f, 0.70710677f),
            trailingTextureBytes = 2 * 1024 * 1024
        )

        val model = SmplBodyModel("neutral")
        val (vCount, tCount) = model.loadExternalGlbStream(glbBytes.inputStream())
        assertTrue("Expected humanoid vertices > 100, got $vCount", vCount > 100)
        assertTrue("Expected humanoid triangles > 100, got $tCount", tCount > 100)

        val out = model.forwardPreview(SmplParams())
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        for (i in 0 until out.vertices.size / 3) {
            val y = out.vertices[i * 3 + 1]
            assertTrue("Vertex Y must be finite", y.isFinite())
            if (y < minY) minY = y
            if (y > maxY) maxY = y
        }
        val height = maxY - minY
        assertTrue("Normalized upright humanoid height should be ~1.6-2.0m, got $height", height in 1.3f..2.2f)
    }

    @Test
    fun glbLoader_autoDecimatesUltraHighPolyMeshForRealTimeAndroidSkinning() {
        // Generate a 20,000-triangle sphere mesh (> MAX_REALTIME_TRIANGLES = 12,000)
        val rings = 100
        val sectors = 100
        val verts = ArrayList<Float>()
        val faces = ArrayList<Int>()
        for (r in 0..rings) {
            val phi = PI * r / rings
            for (s in 0..sectors) {
                val theta = 2.0 * PI * s / sectors
                verts.add((0.5 * sin(phi) * cos(theta)).toFloat())
                verts.add((0.9 + 0.85 * cos(phi)).toFloat())
                verts.add((0.5 * sin(phi) * sin(theta)).toFloat())
            }
        }
        val stride = sectors + 1
        for (r in 0 until rings) {
            for (s in 0 until sectors) {
                val a = r * stride + s
                val b = a + stride
                val c = b + 1
                val d = a + 1
                faces.add(a); faces.add(b); faces.add(c)
                faces.add(a); faces.add(c); faces.add(d)
            }
        }
        val glbBytes = packGlb(verts.toFloatArray(), faces.toIntArray())
        val loaded = GlbMeshLoader.loadFromBytes(glbBytes)
        assertEquals(20_000, loaded.originalTriangleCount)
        assertTrue(
            "Decimated triangle count should be reduced below original (got ${loaded.faces.size / 3})",
            loaded.faces.size / 3 < loaded.originalTriangleCount
        )
        assertTrue("Decimated mesh must still have valid triangles", loaded.faces.size / 3 > 100)
    }

    @Test
    fun glbCharacterDrivenByGymnastVideo_animatesAcrossFull10Seconds() {
        val stream = javaClass.classLoader?.getResourceAsStream("sample_gymnast_landmarks.json")
        assertTrue("sample_gymnast_landmarks.json must exist", stream != null)
        val root = JsonParser.parseString(stream!!.bufferedReader().use { it.readText() }).asJsonObject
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

        // Run full EasyMocap Mono-SMPL pipeline (fits SMPL params to the gymnast's 3D keypoints)
        val processed = DemoRunners.createBodyFitPipeline(loadSyntheticSmplModel()).run(rawFrames)
        assertEquals(rawFrames.size, processed.size)
        assertTrue("Every frame must have fitted SMPL params", processed.all { it.smplParams.isNotEmpty() })

        // Load humanoid GLB character onto SmplBodyModel and skin every frame
        val (hVerts, hFaces) = buildHumanoidCapsuleMesh(scaleCm = 1f, zUp = false)
        val glbBytes = packGlb(hVerts, hFaces)
        val model = SmplBodyModel("neutral")
        val (vCount, tCount) = model.loadExternalGlbStream(glbBytes.inputStream())
        assertTrue(vCount > 100 && tCount > 100)

        val outDir = File("build/verification").apply { mkdirs() }
        val sb = StringBuilder("{\"faces\":[")
        var prevVerts: FloatArray? = null
        var totalMeshMotion = 0.0

        val firstOut = model.forwardPreview(processed[0].smplParams.first())
        for (k in firstOut.faces.indices) {
            sb.append(firstOut.faces[k])
            if (k < firstOut.faces.lastIndex) sb.append(",")
        }
        sb.append("],\"frames\":[\n")

        for (i in processed.indices) {
            val out = model.forwardPreview(processed[i].smplParams.first())
            assertTrue("All skinned GLB vertices must be finite", out.vertices.all { it.isFinite() })
            if (prevVerts != null) {
                var delta = 0.0
                for (v in 0 until out.vertices.size / 3) {
                    val dx = (out.vertices[v * 3] - prevVerts!![v * 3]).toDouble()
                    val dy = (out.vertices[v * 3 + 1] - prevVerts!![v * 3 + 1]).toDouble()
                    val dz = (out.vertices[v * 3 + 2] - prevVerts!![v * 3 + 2]).toDouble()
                    delta += sqrt(dx * dx + dy * dy + dz * dz)
                }
                totalMeshMotion += delta / (out.vertices.size / 3)
            }
            prevVerts = out.vertices.copyOf()

            sb.append("{\"t\":${times[i]},\"v\":[")
            for (k in out.vertices.indices) {
                sb.append(String.format(java.util.Locale.US, "%.3f", out.vertices[k]))
                if (k < out.vertices.lastIndex) sb.append(",")
            }
            sb.append("]}")
            if (i < processed.lastIndex) sb.append(",")
            sb.append("\n")
        }
        sb.append("]}\n")
        File(outDir, "gymnast_glb_character_frames.json").writeText(sb.toString())

        assertTrue("Expected significant animated GLB mesh motion across 10s clip, got $totalMeshMotion", totalMeshMotion > 1.0)
    }

    private fun buildHumanoidCapsuleMesh(scaleCm: Float, zUp: Boolean): Pair<FloatArray, IntArray> {
        val verts = ArrayList<Float>()
        val faces = ArrayList<Int>()

        fun addBox(cx: Float, cy: Float, cz: Float, sx: Float, sy: Float, sz: Float) {
            val base = verts.size / 3
            val pts = arrayOf(
                floatArrayOf(-sx, -sy, -sz), floatArrayOf(sx, -sy, -sz),
                floatArrayOf(sx, sy, -sz), floatArrayOf(-sx, sy, -sz),
                floatArrayOf(-sx, -sy, sz), floatArrayOf(sx, -sy, sz),
                floatArrayOf(sx, sy, sz), floatArrayOf(-sx, sy, sz)
            )
            for (p in pts) {
                val x = (cx + p[0]) * scaleCm
                val y = (cy + p[1]) * scaleCm
                val z = (cz + p[2]) * scaleCm
                if (zUp) {
                    // Store as Z-up before node rotation (inverse of -90 deg X)
                    verts.add(x); verts.add(-z); verts.add(y)
                } else {
                    verts.add(x); verts.add(y); verts.add(z)
                }
            }
            val tris = intArrayOf(
                0, 2, 1, 0, 3, 2, 4, 5, 6, 4, 6, 7,
                0, 1, 5, 0, 5, 4, 2, 3, 7, 2, 7, 6,
                0, 4, 7, 0, 7, 3, 1, 2, 6, 1, 6, 5
            )
            for (t in tris) faces.add(base + t)
        }

        // Subdivided humanoid torso, head, arms, legs aligned to SMPL T-pose
        addBox(0f, 1.62f, 0f, 0.10f, 0.12f, 0.11f) // Head
        addBox(0f, 1.44f, 0f, 0.05f, 0.06f, 0.05f) // Neck
        addBox(0f, 1.24f, 0f, 0.17f, 0.16f, 0.11f) // Upper torso
        addBox(0f, 0.98f, 0f, 0.14f, 0.12f, 0.10f) // Pelvis/hips
        // Left & right arms
        addBox(-0.28f, 1.36f, 0f, 0.12f, 0.05f, 0.05f)
        addBox(-0.52f, 1.36f, 0f, 0.12f, 0.045f, 0.045f)
        addBox(0.28f, 1.36f, 0f, 0.12f, 0.05f, 0.05f)
        addBox(0.52f, 1.36f, 0f, 0.12f, 0.045f, 0.045f)
        // Left & right legs
        addBox(-0.10f, 0.68f, 0f, 0.065f, 0.20f, 0.065f)
        addBox(-0.10f, 0.28f, 0f, 0.05f, 0.20f, 0.05f)
        addBox(-0.10f, 0.04f, 0.04f, 0.05f, 0.04f, 0.10f)
        addBox(0.10f, 0.68f, 0f, 0.065f, 0.20f, 0.065f)
        addBox(0.10f, 0.28f, 0f, 0.05f, 0.20f, 0.05f)
        addBox(0.10f, 0.04f, 0.04f, 0.05f, 0.04f, 0.10f)

        return Pair(verts.toFloatArray(), faces.toIntArray())
    }

    private fun packGlb(
        verts: FloatArray,
        faces: IntArray,
        nodeScale: FloatArray? = null,
        nodeRotation: FloatArray? = null,
        trailingTextureBytes: Int = 0
    ): ByteArray {
        val posBytes = ByteBuffer.allocate(verts.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            verts.forEach { putFloat(it) }
        }.array()
        val idxBytes = ByteBuffer.allocate(faces.size * 4).order(ByteOrder.LITTLE_ENDIAN).apply {
            faces.forEach { putInt(it) }
        }.array()
        val rawBinLen = posBytes.size + idxBytes.size + trailingTextureBytes
        val binPad = (4 - (rawBinLen % 4)) % 4
        val binChunk = ByteArray(rawBinLen + binPad)
        System.arraycopy(posBytes, 0, binChunk, 0, posBytes.size)
        System.arraycopy(idxBytes, 0, binChunk, posBytes.size, idxBytes.size)

        val scaleJson = nodeScale?.let { ",\"scale\":[${it[0]},${it[1]},${it[2]}]" } ?: ""
        val rotJson = nodeRotation?.let { ",\"rotation\":[${it[0]},${it[1]},${it[2]},${it[3]}]" } ?: ""
        val jsonStr = """{"asset":{"version":"2.0"},"scene":0,"scenes":[{"nodes":[0]}],"nodes":[{"mesh":0$scaleJson$rotJson}],"buffers":[{"byteLength":$rawBinLen}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":${posBytes.size}},{"buffer":0,"byteOffset":${posBytes.size},"byteLength":${idxBytes.size}}],"accessors":[{"bufferView":0,"componentType":5126,"count":${verts.size / 3},"type":"VEC3"},{"bufferView":1,"componentType":5125,"count":${faces.size},"type":"SCALAR"}],"meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1}]}]}"""
        val rawJson = jsonStr.toByteArray(Charsets.UTF_8)
        val jsonPad = (4 - (rawJson.size % 4)) % 4
        val jsonChunk = rawJson + ByteArray(jsonPad) { ' '.code.toByte() }

        val totalLen = 12 + 8 + jsonChunk.size + 8 + binChunk.size
        return ByteBuffer.allocate(totalLen).order(ByteOrder.LITTLE_ENDIAN).apply {
            putInt(0x46546C67)
            putInt(2)
            putInt(totalLen)
            putInt(jsonChunk.size)
            putInt(0x4E4F534A)
            put(jsonChunk)
            putInt(binChunk.size)
            putInt(0x004E4942)
            put(binChunk)
        }.array()
    }
}
