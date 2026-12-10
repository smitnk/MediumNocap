package com.smitnk.easymocap.core.visualize

import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Indexed triangle mesh with tightly packed per-vertex attributes:
 * - [vertices]: `[x0, y0, z0, x1, y1, z1, ...]` (length `3 * vertexCount`)
 * - [normals]: `[nx0, ny0, nz0, ...]` unit vertex normals (length `3 * vertexCount`)
 * - [faces]: `[i0, i1, i2, ...]` 0-based triangle vertex indices (length `3 * faceCount`)
 * - [colors]: optional per-vertex RGB `[r0, g0, b0, ...]` in `[0, 1]` (length `3 * vertexCount`)
 */
data class TriangleMesh(
    val vertices: FloatArray,
    val normals: FloatArray,
    val faces: IntArray,
    val colors: FloatArray? = null
) {
    val vertexCount: Int
        get() = vertices.size / 3

    val faceCount: Int
        get() = faces.size / 3

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TriangleMesh) return false
        return vertices.contentEquals(other.vertices) &&
            normals.contentEquals(other.normals) &&
            faces.contentEquals(other.faces) &&
            (colors == null && other.colors == null ||
                colors != null && other.colors != null && colors.contentEquals(other.colors))
    }

    override fun hashCode(): Int {
        var result = vertices.contentHashCode()
        result = 31 * result + normals.contentHashCode()
        result = 31 * result + faces.contentHashCode()
        result = 31 * result + (colors?.contentHashCode() ?: 0)
        return result
    }
}

/**
 * Procedural and ASCII mesh geometry helpers ported from EasyMocap's
 * `easymocap/visualize/geometry.py` and `easymocap/visualize/skelmodel.py`.
 */
object MeshGeometry {

    private val WHITESPACE_REGEX = Regex("\\s+")

    /**
     * Parses EasyMocap's whitespace-delimited ASCII mesh files such as
     * `sphere_vertices_20.txt` (one `x y z` triple per line) and
     * `sphere_faces_20.txt` (one `i0 i1 i2` 0-based triangle index triple per line).
     *
     * @return Pair of packed vertex coordinates (`3 * V`) and triangle vertex indices (`3 * F`).
     */
    fun loadAsciiMesh(verticesText: String, facesText: String): Pair<FloatArray, IntArray> {
        val vertList = ArrayList<Float>(2560)
        for (rawLine in verticesText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(WHITESPACE_REGEX)
            require(parts.size >= 3) { "Expected 3 float coordinates per vertex line, got: '$line'" }
            vertList.add(parts[0].toFloat())
            vertList.add(parts[1].toFloat())
            vertList.add(parts[2].toFloat())
        }

        val faceList = ArrayList<Int>(4608)
        for (rawLine in facesText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            val parts = line.split(WHITESPACE_REGEX)
            require(parts.size >= 3) { "Expected 3 integer indices per face line, got: '$line'" }
            faceList.add(parts[0].toInt())
            faceList.add(parts[1].toInt())
            faceList.add(parts[2].toInt())
        }

        val vertices = FloatArray(vertList.size) { vertList[it] }
        val faces = IntArray(faceList.size) { faceList[it] }
        return vertices to faces
    }

    /**
     * Generates a closed unit-radius UV sphere centered at the origin with Z-up poles
     * (matching EasyMocap's `sphere_vertices_20.txt` orientation and outward CCW winding).
     * Used as a fallback when bundled ASCII mesh assets are not provided.
     *
     * @param latSegs Number of latitude bands (must be >= 2).
     * @param lonSegs Number of longitude segments (must be >= 3).
     * @return Pair of packed vertex coordinates (`3 * V`) and triangle vertex indices (`3 * F`).
     */
    fun generateUnitSphere(latSegs: Int = 8, lonSegs: Int = 12): Pair<FloatArray, IntArray> {
        require(latSegs >= 2) { "latSegs must be >= 2, got $latSegs" }
        require(lonSegs >= 3) { "lonSegs must be >= 3, got $lonSegs" }

        val ringCount = latSegs - 1
        val vertexCount = 2 + ringCount * lonSegs
        val vertices = FloatArray(vertexCount * 3)

        // Index 0: North pole (0, 0, 1)
        vertices[0] = 0f
        vertices[1] = 0f
        vertices[2] = 1f

        var vIdx = 1
        for (r in 1..ringCount) {
            val theta = PI * r / latSegs
            val sinTheta = sin(theta)
            val cosTheta = cos(theta)
            for (c in 0 until lonSegs) {
                val phi = 2.0 * PI * c / lonSegs
                val x = (sinTheta * cos(phi)).toFloat()
                val y = (sinTheta * sin(phi)).toFloat()
                val z = cosTheta.toFloat()
                val base = vIdx * 3
                vertices[base] = x
                vertices[base + 1] = y
                vertices[base + 2] = z
                vIdx++
            }
        }

        // Last index: South pole (0, 0, -1)
        val southPoleIdx = vIdx
        vertices[southPoleIdx * 3] = 0f
        vertices[southPoleIdx * 3 + 1] = 0f
        vertices[southPoleIdx * 3 + 2] = -1f

        // Triangle count: lonSegs (top cap) + 2 * (ringCount - 1) * lonSegs (quads) + lonSegs (bottom cap)
        val faceCount = 2 * lonSegs * (latSegs - 1)
        val faces = IntArray(faceCount * 3)
        var fPtr = 0

        // Top cap (CCW outward around +Z)
        for (c in 0 until lonSegs) {
            val nextC = (c + 1) % lonSegs
            faces[fPtr++] = 0
            faces[fPtr++] = 1 + c
            faces[fPtr++] = 1 + nextC
        }

        // Middle latitude bands
        for (r in 0 until ringCount - 1) {
            val rowA = 1 + r * lonSegs
            val rowB = 1 + (r + 1) * lonSegs
            for (c in 0 until lonSegs) {
                val nextC = (c + 1) % lonSegs
                val a = rowA + c
                val b = rowA + nextC
                val d = rowB + c
                val e = rowB + nextC

                faces[fPtr++] = a
                faces[fPtr++] = d
                faces[fPtr++] = e

                faces[fPtr++] = a
                faces[fPtr++] = e
                faces[fPtr++] = b
            }
        }

        // Bottom cap (CCW outward around -Z)
        val lastRingBase = 1 + (ringCount - 1) * lonSegs
        for (c in 0 until lonSegs) {
            val nextC = (c + 1) % lonSegs
            faces[fPtr++] = southPoleIdx
            faces[fPtr++] = lastRingBase + nextC
            faces[fPtr++] = lastRingBase + c
        }

        return vertices to faces
    }

    /**
     * Computes area-weighted smooth per-vertex unit normals from packed triangle vertices and faces.
     * Any degenerate or unreferenced vertex falls back to `(0, 0, 1)` so all normals remain unit-length and finite.
     */
    fun computeVertexNormals(vertices: FloatArray, faces: IntArray): FloatArray {
        require(vertices.size % 3 == 0) { "vertices length must be a multiple of 3, got ${vertices.size}" }
        require(faces.size % 3 == 0) { "faces length must be a multiple of 3, got ${faces.size}" }

        val vertexCount = vertices.size / 3
        val acc = DoubleArray(vertices.size)

        var f = 0
        while (f < faces.size) {
            val i0 = faces[f]
            val i1 = faces[f + 1]
            val i2 = faces[f + 2]
            f += 3

            if (i0 !in 0 until vertexCount || i1 !in 0 until vertexCount || i2 !in 0 until vertexCount) {
                continue
            }

            val b0 = i0 * 3
            val b1 = i1 * 3
            val b2 = i2 * 3

            val e1x = vertices[b1].toDouble() - vertices[b0].toDouble()
            val e1y = vertices[b1 + 1].toDouble() - vertices[b0 + 1].toDouble()
            val e1z = vertices[b1 + 2].toDouble() - vertices[b0 + 2].toDouble()

            val e2x = vertices[b2].toDouble() - vertices[b0].toDouble()
            val e2y = vertices[b2 + 1].toDouble() - vertices[b0 + 1].toDouble()
            val e2z = vertices[b2 + 2].toDouble() - vertices[b0 + 2].toDouble()

            val nx = e1y * e2z - e1z * e2y
            val ny = e1z * e2x - e1x * e2z
            val nz = e1x * e2y - e1y * e2x

            acc[b0] += nx
            acc[b0 + 1] += ny
            acc[b0 + 2] += nz

            acc[b1] += nx
            acc[b1 + 1] += ny
            acc[b1 + 2] += nz

            acc[b2] += nx
            acc[b2 + 1] += ny
            acc[b2 + 2] += nz
        }

        val normals = FloatArray(vertices.size)
        for (v in 0 until vertexCount) {
            val base = v * 3
            val nx = acc[base]
            val ny = acc[base + 1]
            val nz = acc[base + 2]
            val len = sqrt(nx * nx + ny * ny + nz * nz)
            if (len > 1e-12) {
                val invLen = 1.0 / len
                normals[base] = (nx * invLen).toFloat()
                normals[base + 1] = (ny * invLen).toFloat()
                normals[base + 2] = (nz * invLen).toFloat()
            } else {
                normals[base] = 0f
                normals[base + 1] = 0f
                normals[base + 2] = 1f
            }
        }
        return normals
    }
}
