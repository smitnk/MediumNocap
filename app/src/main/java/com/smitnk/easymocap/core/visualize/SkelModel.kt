package com.smitnk.easymocap.core.visualize

import android.content.res.AssetManager
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.dataset.SkeletonConfig
import com.smitnk.easymocap.core.math.Mat3
import com.smitnk.easymocap.core.math.Mat4
import com.smitnk.easymocap.core.math.Rodrigues
import com.smitnk.easymocap.core.math.Vec3
import kotlin.math.acos
import kotlin.math.max
import kotlin.math.min

/**
 * Faithful Kotlin port of EasyMocap's `easymocap/visualize/skelmodel.py` (`SkelModel` and `calTransformation`).
 *
 * Builds a 3D triangle mesh for a skeleton by placing scaled unit spheres at every valid joint
 * and stretched ellipsoids aligned along every valid kinematic limb edge.
 */
class SkelModel(
    val bodyType: BodyType = BodyType.BODY25,
    val jointRadius: Float = 0.025f,
    sphereVerts: FloatArray? = null,
    sphereFaces: IntArray? = null
) {
    private val topology = SkeletonConfig.getTopology(bodyType)
    val nJoints: Int = topology.nJoints
    val kintree: List<Pair<Int, Int>> = topology.kintree

    private val baseVertices: FloatArray
    private val baseFaces: IntArray
    private val baseVertexCount: Int

    init {
        val (verts, faces) = if (sphereVerts != null && sphereFaces != null) {
            require(sphereVerts.isNotEmpty() && sphereVerts.size % 3 == 0) {
                "sphereVerts must be non-empty with length divisible by 3, got ${sphereVerts.size}"
            }
            require(sphereFaces.isNotEmpty() && sphereFaces.size % 3 == 0) {
                "sphereFaces must be non-empty with length divisible by 3, got ${sphereFaces.size}"
            }
            sphereVerts.copyOf() to facesCopy(sphereFaces)
        } else {
            MeshGeometry.generateUnitSphere()
        }
        baseVertices = verts
        baseFaces = faces
        baseVertexCount = baseVertices.size / 3
    }

    /**
     * Exact port of EasyMocap's `calTransformation(v_i, v_j, r, ratio=10)`.
     *
     * Computes the 4x4 affine transform `T` that maps a unit sphere centered at the origin
     * onto an ellipsoid spanning from [vi] to [vj] centered at their midpoint `(vi + vj) / 2`:
     * - Semi-major axis along `vi - vj`: `length / (2 * r)`
     * - Semi-minor axes perpendicular to `vi - vj`: `shrink = min(max(length / ratio, 0.005), 0.05)`
     * - Linear block: `R * diag(length / (2 * r), shrink, shrink) * R^T`
     * - Translation block: `(vi + vj) / 2`
     *
     * @return Pair of `(T, length)` where `T` is the row-major 4x4 transformation matrix and
     * `length` is the Euclidean distance `||vi - vj||`.
     */
    fun calTransformation(
        vi: Vec3,
        vj: Vec3,
        r: Float = 1f,
        ratio: Float = 10f
    ): Pair<Mat4, Float> {
        val xaxis = Vec3(1f, 0f, 0f)
        val midpoint = (vi + vj) * 0.5f
        val diff = vi - vj
        val length = diff.norm()

        if (length < 1e-8f) {
            return Mat4.fromRt(Mat3.zeros(), midpoint) to 0f
        }

        val direc = diff / length
        val cross = xaxis.cross(direc)
        val crossNorm = cross.norm()
        val rotMat = if (crossNorm > 1e-3f) {
            val dot = direc.dot(xaxis).toDouble().coerceIn(-1.0, 1.0)
            val angle = acos(dot).toFloat()
            val rotVec = (cross / crossNorm) * angle
            Rodrigues.rodrigues(rotVec)
        } else {
            Mat3.identity()
        }

        // Set the minimal/maximal limb radius (for fingers, face, and body limbs)
        val shrink = min(max(length / ratio, 0.005f), 0.05f)
        val semiMajor = length / (2f * r)
        val eigval = Mat3.of(
            semiMajor, 0f, 0f,
            0f, shrink, 0f,
            0f, 0f, shrink
        )

        val linear = rotMat * eigval * rotMat.transpose()
        val transform = Mat4.fromRt(linear, midpoint)
        return transform to length
    }

    /**
     * Builds a combined [TriangleMesh] for a single 3D skeleton, placing stretched ellipsoids
     * along every valid kintree limb (`confidence >= minConf` and `length <= 2.0f` meters) and
     * scaled unit spheres at every valid joint (`confidence >= minConf`), matching `SkelModel.__call__`.
     */
    fun buildMesh(
        keypoints3d: List<Keypoint3D>,
        minConf: Float = 0.1f,
        rgb: FloatArray = floatArrayOf(0.2f, 0.7f, 0.95f)
    ): TriangleMesh {
        require(rgb.size >= 3) { "rgb must contain at least 3 components, got ${rgb.size}" }

        // Collect valid limb transforms first (matching SkelModel.__call__ order)
        val limbTransforms = ArrayList<Mat4>(kintree.size)
        for ((i, j) in kintree) {
            if (i !in keypoints3d.indices || j !in keypoints3d.indices) continue
            val ki = keypoints3d[i]
            val kj = keypoints3d[j]
            if (ki.confidence < minConf || kj.confidence < minConf) continue
            val vi = Vec3(ki.x, ki.y, ki.z)
            val vj = Vec3(kj.x, kj.y, kj.z)
            val (transform, length) = calTransformation(vi, vj, r = 1f)
            if (length <= 1e-6f || length > 2f) continue
            limbTransforms.add(transform)
        }

        // Collect valid joints
        val jointCountLimit = min(nJoints, keypoints3d.size)
        val validJointIndices = ArrayList<Int>(jointCountLimit)
        for (nj in 0 until jointCountLimit) {
            if (keypoints3d[nj].confidence >= minConf) {
                validJointIndices.add(nj)
            }
        }

        val totalPrimitives = limbTransforms.size + validJointIndices.size
        if (totalPrimitives == 0) {
            return TriangleMesh(
                vertices = FloatArray(0),
                normals = FloatArray(0),
                faces = IntArray(0),
                colors = FloatArray(0)
            )
        }

        val totalVerts = totalPrimitives * baseVertexCount
        val totalFaceIndices = totalPrimitives * baseFaces.size
        val vertices = FloatArray(totalVerts * 3)
        val faces = IntArray(totalFaceIndices)

        var vOut = 0
        var fOut = 0
        var vertexOffset = 0

        // 1. Append stretched limb ellipsoids: v' = T[:3,:3] * v + T[:3,3]
        for (t in limbTransforms) {
            val d = t.data
            val m00 = d[0]; val m01 = d[1]; val m02 = d[2]; val tx = d[3]
            val m10 = d[4]; val m11 = d[5]; val m12 = d[6]; val ty = d[7]
            val m20 = d[8]; val m21 = d[9]; val m22 = d[10]; val tz = d[11]

            var k = 0
            while (k < baseVertices.size) {
                val bx = baseVertices[k]
                val by = baseVertices[k + 1]
                val bz = baseVertices[k + 2]
                k += 3

                vertices[vOut++] = m00 * bx + m01 * by + m02 * bz + tx
                vertices[vOut++] = m10 * bx + m11 * by + m12 * bz + ty
                vertices[vOut++] = m20 * bx + m21 * by + m22 * bz + tz
            }

            for (fi in baseFaces) {
                faces[fOut++] = fi + vertexOffset
            }
            vertexOffset += baseVertexCount
        }

        // 2. Append scaled joint spheres: v' = v * r_ + jointPos
        for (nj in validJointIndices) {
            val kp = keypoints3d[nj]
            val rJoint = if (bodyType == BodyType.SMPLH && nj >= 22) jointRadius * 0.5f else jointRadius
            val jx = kp.x
            val jy = kp.y
            val jz = kp.z

            var k = 0
            while (k < baseVertices.size) {
                vertices[vOut++] = baseVertices[k] * rJoint + jx
                vertices[vOut++] = baseVertices[k + 1] * rJoint + jy
                vertices[vOut++] = baseVertices[k + 2] * rJoint + jz
                k += 3
            }

            for (fi in baseFaces) {
                faces[fOut++] = fi + vertexOffset
            }
            vertexOffset += baseVertexCount
        }

        val colors = FloatArray(totalVerts * 3)
        val cr = rgb[0]
        val cg = rgb[1]
        val cb = rgb[2]
        var cOut = 0
        while (cOut < colors.size) {
            colors[cOut++] = cr
            colors[cOut++] = cg
            colors[cOut++] = cb
        }

        val normals = MeshGeometry.computeVertexNormals(vertices, faces)
        return TriangleMesh(
            vertices = vertices,
            normals = normals,
            faces = faces,
            colors = colors
        )
    }

    private fun facesCopy(src: IntArray): IntArray = src.copyOf()

    companion object {
        const val SPHERE_VERTICES_ASSET = "easymocap/visualize/sphere_vertices_20.txt"
        const val SPHERE_FACES_ASSET = "easymocap/visualize/sphere_faces_20.txt"

        /**
         * Loads EasyMocap's bundled `sphere_vertices_20.txt` and `sphere_faces_20.txt`
         * from Android assets and constructs a [SkelModel].
         */
        fun fromAssets(
            assetManager: AssetManager,
            bodyType: BodyType = BodyType.BODY25
        ): SkelModel {
            val verticesText = assetManager.open(SPHERE_VERTICES_ASSET)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val facesText = assetManager.open(SPHERE_FACES_ASSET)
                .bufferedReader(Charsets.UTF_8)
                .use { it.readText() }
            val (verts, faces) = MeshGeometry.loadAsciiMesh(verticesText, facesText)
            return SkelModel(
                bodyType = bodyType,
                sphereVerts = verts,
                sphereFaces = faces
            )
        }
    }
}
