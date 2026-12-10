package com.smitnk.easymocap.core.smpl

import com.google.gson.Gson
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

class DenseSmplModelTest {
    private val tolerance = 2e-6f

    @Test
    fun forwardMatchesEasyMocapBlendShapesAndJointHierarchy() {
        val reference = reference()
        val model = loadModel()
        val params = reference.params()
        val output = model.forward(params)

        assertTrue(model.isAuthenticModelLoaded)
        assertArrayEquals(reference.faces, output.faces)
        assertArrayEquals(reference.vertices, output.vertices, tolerance)
        assertEquals(24, output.jointTransforms.size)
        val fastJoints = model.forwardJoints(params)
        val neutralJoints = model.getRestJoints()
        for (joint in 0 until 24) {
            val posed = output.joints3d[joint]
            val fast = fastJoints[joint]
            assertArrayEquals(reference.joints[joint], floatArrayOf(posed.x, posed.y, posed.z), tolerance)
            assertArrayEquals(reference.joints[joint], floatArrayOf(fast.x, fast.y, fast.z), tolerance)
            assertArrayEquals(reference.transforms[joint], output.jointTransforms[joint].data, tolerance)
            assertArrayEquals(reference.neutral_joints[joint], neutralJoints[joint].toFloatArray(), tolerance)
        }
    }

    @Test
    fun omittedRootMatchesZeroLocalRootWhileRetainingWorldOrientation() {
        val model = loadModel()
        val params = reference().params()
        val bodyOnly = params.copy(poses = params.poses.copyOfRange(3, 72))
        val zeroLocalRoot = params.copy(poses = bodyOnly.fullPoses72())

        val withoutRoot = model.forward(bodyOnly)
        val withZeroRoot = model.forward(zeroLocalRoot)
        assertEquals(withZeroRoot, withoutRoot)
        assertTrue(!model.forward(params).vertices.contentEquals(withoutRoot.vertices))
    }

    @Test
    fun transposedPoseDirectionsProduceTheSameMesh() {
        val weightsWithTransposedBasis = rewriteFixture { key, bytes ->
            if (key != "posedirs.npy") return@rewriteFixture bytes
            val coordinates = 27
            val features = 207
            val source = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
            val payload = payloadOffset(bytes)
            val transposed = ByteBuffer.allocate(coordinates * features * 4).order(ByteOrder.BIG_ENDIAN)
            for (feature in 0 until features) {
                for (coordinate in 0 until coordinates) {
                    transposed.putFloat(source.getFloat(payload + (coordinate * features + feature) * 4))
                }
            }
            npy(">f4", "$features, $coordinates", transposed.array(), version = 2)
        }
        val model = SmplBodyModel()
        model.loadModel(weightsWithTransposedBasis.inputStream())
        val reference = reference()
        assertArrayEquals(reference.vertices, model.forward(reference.params()).vertices, tolerance)
    }

    @Test
    fun authenticForwardRequiresModelEvenAfterCustomPreviewImport() {
        val model = SmplBodyModel()
        model.loadCustomTemplate(
            model.getPreviewRestJoints(), floatArrayOf(0f, 0f, 0f, 1f, 0f, 0f, 0f, 1f, 0f), intArrayOf(0, 1, 2)
        )
        assertFalse(model.isAuthenticModelLoaded)
        assertEquals(9, model.forwardPreview(SmplParams()).vertices.size)
        assertThrows(IllegalStateException::class.java) { model.forward(SmplParams()) }
        assertThrows(IllegalStateException::class.java) { model.forwardJoints(SmplParams()) }
        assertThrows(IllegalStateException::class.java) { model.getRestJoints() }
    }

    @Test
    fun malformedModelLeavesPreviouslyLoadedModelIntact() {
        val model = loadModel()
        val reference = reference()
        val archive = rewriteFixture { key, bytes ->
            if (key == "weights.npy") {
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putFloat(payloadOffset(bytes), 0f)
            }
            bytes
        }
        val error = assertThrows(IllegalArgumentException::class.java) { model.loadModel(archive.inputStream()) }
        assertTrue(error.message.orEmpty().contains("must sum to 1"))
        assertTrue(model.isAuthenticModelLoaded)
        assertArrayEquals(reference.vertices, model.forward(reference.params()).vertices, tolerance)
    }

    @Test
    fun rejectsMissingPickledTruncatedAndMalformedArrays() {
        assertInvalid("Missing arrays: v_template") { key, bytes ->
            bytes.takeUnless { key == "v_template.npy" }
        }
        assertInvalid("dense J_regressor") { key, bytes ->
            if (key == "J_regressor.npy") npy("|O", "", byteArrayOf()) else bytes
        }
        assertInvalid("Cannot read SMPL NPZ") { key, bytes ->
            if (key == "shapedirs.npy") bytes.copyOf(bytes.size - 1) else bytes
        }
        assertInvalid("weights must have shape") { key, bytes ->
            if (key == "weights.npy") npy("<f4", "9, 3", byteArrayOf()) else bytes
        }
        assertInvalid("non-finite") { key, bytes ->
            if (key == "v_template.npy") {
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putDouble(payloadOffset(bytes), Double.NaN)
            }
            bytes
        }
        assertInvalid("outside v_template") { key, bytes ->
            if (key == "f.npy") {
                ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN).putInt(payloadOffset(bytes), 9)
            }
            bytes
        }
        assertInvalid("must precede its child") { key, bytes ->
            if (key == "kintree_table.npy") {
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putInt(payloadOffset(bytes) + 8, 23)
            }
            bytes
        }
        assertInvalid("data beyond its declared shape") { key, bytes ->
            if (key == "weights.npy") bytes + byteArrayOf(42) else bytes
        }
        assertInvalid("invalid NPY header size") { key, bytes ->
            if (key == "weights.npy") {
                ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).putShort(8, Short.MAX_VALUE)
            }
            bytes
        }
    }

    private fun assertInvalid(message: String, transform: (String, ByteArray) -> ByteArray?) {
        val model = SmplBodyModel()
        val archive = rewriteFixture(transform)
        val error = assertThrows(IllegalArgumentException::class.java) { model.loadModel(archive.inputStream()) }
        assertTrue("Expected '$message' in '${error.message}'", error.message.orEmpty().contains(message))
        assertFalse(model.isAuthenticModelLoaded)
    }

    private fun loadModel(): SmplBodyModel = SmplBodyModel().apply {
        loadModel(checkNotNull(javaClass.getResourceAsStream("/smpl/synthetic_smpl.npz")))
    }

    private fun reference(): Reference = checkNotNull(javaClass.getResourceAsStream("/smpl/easymocap_reference.json"))
        .bufferedReader().use { Gson().fromJson(it, Reference::class.java) }

    private fun rewriteFixture(transform: (String, ByteArray) -> ByteArray?): ByteArray {
        val output = ByteArrayOutputStream()
        ZipOutputStream(output).use { destination ->
            val fixture = checkNotNull(javaClass.getResourceAsStream("/smpl/synthetic_smpl.npz"))
            ZipInputStream(fixture).use { source ->
                while (true) {
                    val entry = source.nextEntry ?: break
                    val replacement = transform(entry.name, source.readBytes()) ?: continue
                    destination.putNextEntry(ZipEntry(entry.name))
                    destination.write(replacement)
                    destination.closeEntry()
                }
            }
        }
        return output.toByteArray()
    }

    private fun payloadOffset(bytes: ByteArray): Int =
        10 + (ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN).getShort(8).toInt() and 0xffff)

    private fun npy(descriptor: String, shape: String, payload: ByteArray, version: Int = 1): ByteArray {
        val dictionary = "{'descr': '$descriptor', 'fortran_order': False, 'shape': ($shape), }"
        val prefixSize = if (version == 1) 10 else 12
        val padding = 64 - (prefixSize + dictionary.length + 1) % 64
        val header = (dictionary + " ".repeat(padding) + "\n").toByteArray(Charsets.US_ASCII)
        val output = ByteBuffer.allocate(prefixSize + header.size + payload.size).order(ByteOrder.LITTLE_ENDIAN)
        output.put(byteArrayOf(0x93.toByte(), 0x4e, 0x55, 0x4d, 0x50, 0x59, version.toByte(), 0))
        if (version == 1) output.putShort(header.size.toShort()) else output.putInt(header.size)
        output.put(header).put(payload)
        return output.array()
    }

    private data class Reference(
        val poses: FloatArray,
        val shapes: FloatArray,
        val rh: FloatArray,
        val th: FloatArray,
        val vertices: FloatArray,
        val joints: Array<FloatArray>,
        val transforms: Array<FloatArray>,
        val neutral_joints: Array<FloatArray>,
        val faces: IntArray
    ) {
        fun params(): SmplParams = SmplParams(rh = rh, th = th, poses = poses, shapes = shapes)
    }
}
