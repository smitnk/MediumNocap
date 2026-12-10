package com.smitnk.easymocap.core.visualize

import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.dataset.SkeletonConfig
import com.smitnk.easymocap.core.math.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.sqrt

class SkelModelTest {

    private fun resolveAssetFile(relativePath: String): File {
        val candidates = listOf(
            File("src/main/assets/$relativePath"),
            File("app/src/main/assets/$relativePath")
        )
        return candidates.firstOrNull { it.isFile }
            ?: error("Could not locate asset '$relativePath' from working dir '${File(".").absolutePath}'")
    }

    private fun loadBundledSphere(): Pair<FloatArray, IntArray> {
        val vertsText = resolveAssetFile(SkelModel.SPHERE_VERTICES_ASSET).readText(Charsets.UTF_8)
        val facesText = resolveAssetFile(SkelModel.SPHERE_FACES_ASSET).readText(Charsets.UTF_8)
        return MeshGeometry.loadAsciiMesh(vertsText, facesText)
    }

    @Test
    fun loadAsciiMesh_parsesRealBundledSphereAssets() {
        val (verts, faces) = loadBundledSphere()
        val vertexCount = verts.size / 3
        val faceCount = faces.size / 3

        assertEquals(762, vertexCount)
        assertEquals(1520, faceCount)

        for (v in 0 until vertexCount) {
            val x = verts[v * 3]
            val y = verts[v * 3 + 1]
            val z = verts[v * 3 + 2]
            assertTrue("Vertex $v has non-finite coordinate", x.isFinite() && y.isFinite() && z.isFinite())
            val radius = sqrt((x * x + y * y + z * z).toDouble()).toFloat()
            assertEquals("Sphere vertex $v should lie on unit sphere", 1f, radius, 1e-2f)
        }

        for (i in faces.indices) {
            val idx = faces[i]
            assertTrue("Face index $idx out of bounds [0, $vertexCount)", idx in 0 until vertexCount)
        }
    }

    @Test
    fun calTransformation_matchesMidpointLengthAndEndpoints() {
        val model = SkelModel(BodyType.BODY25)

        val cases = listOf(
            Vec3(0f, 0f, 0f) to Vec3(0f, 1f, 0f),
            Vec3(1f, 2f, 3f) to Vec3(1.5f, 2.5f, 3.5f),
            Vec3(0f, 0f, 0f) to Vec3(0.4f, 0f, 0f),   // parallel to -X
            Vec3(0.4f, 0f, 0f) to Vec3(0f, 0f, 0f)    // parallel to +X
        )

        for ((vi, vj) in cases) {
            val (t, length) = model.calTransformation(vi, vj, r = 1f, ratio = 10f)
            val expectedMid = (vi + vj) * 0.5f
            val expectedLen = (vi - vj).norm()

            assertEquals("Length mismatch for $vi -> $vj", expectedLen, length, 1e-5f)
            assertEquals("Midpoint X mismatch", expectedMid.x, t[0, 3], 1e-5f)
            assertEquals("Midpoint Y mismatch", expectedMid.y, t[1, 3], 1e-5f)
            assertEquals("Midpoint Z mismatch", expectedMid.z, t[2, 3], 1e-5f)

            // Origin maps to midpoint
            val originMapped = t.transformPoint(Vec3.ZERO)
            assertEquals(expectedMid.x, originMapped.x, 1e-5f)
            assertEquals(expectedMid.y, originMapped.y, 1e-5f)
            assertEquals(expectedMid.z, originMapped.z, 1e-5f)

            // Unit direction along (vi - vj) maps to vi, and opposite maps to vj
            val dir = (vi - vj).normalized()
            val mappedPos = t.transformPoint(dir)
            val mappedNeg = t.transformPoint(-dir)
            assertEquals(vi.x, mappedPos.x, 1e-4f)
            assertEquals(vi.y, mappedPos.y, 1e-4f)
            assertEquals(vi.z, mappedPos.z, 1e-4f)
            assertEquals(vj.x, mappedNeg.x, 1e-4f)
            assertEquals(vj.y, mappedNeg.y, 1e-4f)
            assertEquals(vj.z, mappedNeg.z, 1e-4f)
        }
    }

    @Test
    fun buildMesh_onBody25NeutralTPoseWithBundledAssets_producesValidMeshAndUnitNormals() {
        val (sphereVerts, sphereFaces) = loadBundledSphere()
        val model = SkelModel(
            bodyType = BodyType.BODY25,
            jointRadius = 0.025f,
            sphereVerts = sphereVerts,
            sphereFaces = sphereFaces
        )

        val keypoints = SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25)
        val rgb = floatArrayOf(0.2f, 0.7f, 0.95f)
        val mesh = model.buildMesh(keypoints, minConf = 0.1f, rgb = rgb)

        val topology = SkeletonConfig.getTopology(BodyType.BODY25)
        val expectedPrimitives = topology.nJoints + topology.kintree.size
        val expectedVerts = expectedPrimitives * (sphereVerts.size / 3)
        val expectedFaces = expectedPrimitives * (sphereFaces.size / 3)

        assertTrue("Mesh vertices should be non-empty", mesh.vertices.isNotEmpty())
        assertTrue("Mesh faces should be non-empty", mesh.faces.isNotEmpty())
        assertEquals(expectedVerts, mesh.vertexCount)
        assertEquals(expectedFaces, mesh.faceCount)
        assertEquals(mesh.vertices.size, mesh.normals.size)
        assertNotNull(mesh.colors)
        assertEquals(mesh.vertices.size, mesh.colors!!.size)

        // All vertices finite
        for (i in mesh.vertices.indices) {
            assertTrue("Vertex value at $i must be finite", mesh.vertices[i].isFinite())
        }

        // All face indices valid
        for (i in mesh.faces.indices) {
            val idx = mesh.faces[i]
            assertTrue("Face index $idx out of bounds [0, ${mesh.vertexCount})", idx in 0 until mesh.vertexCount)
        }

        // All normals finite and unit-length
        for (v in 0 until mesh.vertexCount) {
            val nx = mesh.normals[v * 3]
            val ny = mesh.normals[v * 3 + 1]
            val nz = mesh.normals[v * 3 + 2]
            assertTrue("Normal $v must be finite", nx.isFinite() && ny.isFinite() && nz.isFinite())
            val len = sqrt((nx * nx + ny * ny + nz * nz).toDouble()).toFloat()
            assertTrue("Normal $v should be unit-length, got $len", abs(len - 1f) < 1e-3f)
        }

        // Verify color packing
        assertEquals(rgb[0], mesh.colors!![0], 1e-6f)
        assertEquals(rgb[1], mesh.colors!![1], 1e-6f)
        assertEquals(rgb[2], mesh.colors!![2], 1e-6f)
    }

    @Test
    fun buildMesh_fallbackProceduralSphere_andLowConfidenceFiltering() {
        val model = SkelModel(BodyType.BODY25)
        val keypoints = SkeletonConfig.generateNeutralTPose3D(BodyType.BODY25).mapIndexed { idx, kp ->
            if (idx == 0) Keypoint3D(kp.x, kp.y, kp.z, confidence = 0.0f) else kp
        }

        val mesh = model.buildMesh(keypoints, minConf = 0.1f)
        assertTrue(mesh.vertexCount > 0)
        assertTrue(mesh.faceCount > 0)

        // Verify all normals are unit length on procedural fallback sphere too
        for (v in 0 until mesh.vertexCount) {
            val nx = mesh.normals[v * 3]
            val ny = mesh.normals[v * 3 + 1]
            val nz = mesh.normals[v * 3 + 2]
            val len = sqrt((nx * nx + ny * ny + nz * nz).toDouble()).toFloat()
            assertTrue("Procedural normal $v should be unit-length, got $len", abs(len - 1f) < 1e-3f)
        }
    }
}
