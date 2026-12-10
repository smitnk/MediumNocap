package com.smitnk.easymocap.core.smpl

import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.dataset.SkeletonConfig
import com.smitnk.easymocap.core.math.Mat4
import com.smitnk.easymocap.core.math.Vec3
import java.io.InputStream
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Output of a single forward pass through [SmplBodyModel].
 *
 * @property joints3d Posed 24 SMPL 3D joints in world coordinates (meters).
 * @property jointTransforms 24 world-space 4x4 homogeneous joint transform matrices.
 * @property vertices Flat vertex buffer `[x0, y0, z0, ...]` of the posed body mesh.
 * @property faces Flat triangle index buffer `[i0, i1, i2, ...]` indexing into [vertices].
 */
data class SmplOutput(
    val joints3d: List<Keypoint3D>,
    val jointTransforms: List<Mat4>,
    val vertices: FloatArray,
    val faces: IntArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SmplOutput) return false
        return joints3d == other.joints3d &&
            jointTransforms == other.jointTransforms &&
            vertices.contentEquals(other.vertices) &&
            faces.contentEquals(other.faces)
    }

    override fun hashCode(): Int {
        var result = joints3d.hashCode()
        result = 31 * result + jointTransforms.hashCode()
        result = 31 * result + vertices.contentHashCode()
        result = 31 * result + faces.contentHashCode()
        return result
    }
}

/**
 * Runs EasyMocap's SMPL forward pass using a user-supplied dense model archive.
 * The legacy procedural renderer and custom character assets use [forwardPreview].
 */
class SmplBodyModel(val gender: String = "neutral") {
    @Volatile private var authenticModel: DenseSmplModel? = null
    @Volatile private var customPreview: PreviewTemplate? = null

    private val defaultPreview by lazy {
        val joints = buildCalibratedRestJoints(gender)
        PreviewTemplate(joints, buildProceduralBodyMesh(joints))
    }

    val isAuthenticModelLoaded: Boolean get() = authenticModel != null

    /** Consumes and closes a dense SMPL NPZ stream. Replaces the current model after validation. */
    fun loadModel(input: InputStream) {
        authenticModel = SmplNpzLoader.load(input)
    }

    /** Returns the loaded SMPL model's 24 neutral joints at zero shape and pose. */
    fun getRestJoints(): List<Vec3> = requireModel().restJoints()

    fun getRestJoints(shapes: FloatArray): List<Vec3> = requireModel().restJoints(shapes)

    /** Evaluates the loaded model's full-resolution mesh and 24 world-space skeletal joints. */
    fun forward(params: SmplParams): SmplOutput = requireModel().forward(params)

    /** Evaluates the loaded model's 24 world-space skeletal joints without building the mesh. */
    fun forwardJoints(params: SmplParams): List<Keypoint3D> = requireModel().forwardJoints(params)

    private fun requireModel(): DenseSmplModel = checkNotNull(authenticModel) {
        "Load a dense SMPL model (.npz) before evaluating SMPL"
    }

    private fun previewTemplate(): PreviewTemplate = customPreview ?: defaultPreview

    fun getPreviewRestJoints(): List<Vec3> = previewTemplate().joints.toList()

    /** Installs a mesh for [forwardPreview] with inverse-distance skinning weights. */
    fun loadCustomTemplate(
        restJoints: List<Vec3>,
        vertices: FloatArray,
        faces: IntArray
    ) {
        require(restJoints.size == LbsKinematics.NUM_SMPL_JOINTS) {
            "Expected ${LbsKinematics.NUM_SMPL_JOINTS} rest joints, got ${restJoints.size}"
        }
        require(vertices.isNotEmpty() && vertices.size % 3 == 0) {
            "vertices must be non-empty with length divisible by 3, got ${vertices.size}"
        }
        require(faces.size % 3 == 0) {
            "faces length must be divisible by 3, got ${faces.size}"
        }
        val numVerts = vertices.size / 3
        for (idx in faces) {
            require(idx in 0 until numVerts) {
                "Face index $idx out of range [0, $numVerts)"
            }
        }

        val joints = restJoints.toList()
        val copiedVertices = vertices.copyOf()
        val (indices, weights) = computeAutomaticSkinWeights(joints, copiedVertices)
        customPreview = PreviewTemplate(joints, ProceduralMesh(copiedVertices, faces.copyOf(), indices, weights))
    }

    /**
     * Loads an external Wavefront `.obj` character or SMPL body mesh, normalizes its scale and
     * vertical alignment to match the calibrated 24-joint SMPL rest skeleton, and automatically
     * computes smooth 4-influence LBS skinning weights via [loadCustomTemplate].
     *
     * @return Pair of `(vertexCount, triangleCount)` loaded.
     */
    fun loadExternalObjMesh(objText: String): Pair<Int, Int> {
        val rawVerts = ArrayList<Float>()
        val rawFaces = ArrayList<Int>()
        for (rawLine in objText.lineSequence()) {
            val line = rawLine.trim()
            if (line.isEmpty() || line.startsWith("#")) continue
            if (line.startsWith("v ")) {
                val parts = line.split(Regex("\\s+"))
                if (parts.size >= 4) {
                    val x = parts[1].toFloatOrNull() ?: continue
                    val y = parts[2].toFloatOrNull() ?: continue
                    val z = parts[3].toFloatOrNull() ?: continue
                    rawVerts.add(x)
                    rawVerts.add(y)
                    rawVerts.add(z)
                }
            } else if (line.startsWith("f ")) {
                val parts = line.split(Regex("\\s+"))
                val vertCount = rawVerts.size / 3
                val poly = ArrayList<Int>(parts.size - 1)
                for (i in 1 until parts.size) {
                    val idxStr = parts[i].substringBefore('/')
                    val rawIdx = idxStr.toIntOrNull() ?: continue
                    val zeroBased = if (rawIdx < 0) vertCount + rawIdx else rawIdx - 1
                    if (zeroBased in 0 until vertCount) {
                        poly.add(zeroBased)
                    }
                }
                for (k in 1 until poly.size - 1) {
                    rawFaces.add(poly[0])
                    rawFaces.add(poly[k])
                    rawFaces.add(poly[k + 1])
                }
            }
        }

        val numVerts = rawVerts.size / 3
        require(numVerts >= 3 && rawFaces.size >= 3) {
            "OBJ file must contain at least 3 vertices and 1 triangle face"
        }

        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        for (v in 0 until numVerts) {
            val x = rawVerts[v * 3]
            val y = rawVerts[v * 3 + 1]
            val z = rawVerts[v * 3 + 2]
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
        }

        val previewJoints = previewTemplate().joints
        val restMinY = previewJoints.minOf { it.y } - 0.08f
        val restMaxY = previewJoints.maxOf { it.y } + 0.12f
        val targetHeight = max(0.5f, restMaxY - restMinY)
        val objHeight = max(1e-4f, maxY - minY)
        val scale = targetHeight / objHeight
        val cx = 0.5f * (minX + maxX)
        val cz = 0.5f * (minZ + maxZ)

        val normalized = FloatArray(rawVerts.size)
        for (v in 0 until numVerts) {
            normalized[v * 3] = (rawVerts[v * 3] - cx) * scale
            normalized[v * 3 + 1] = (rawVerts[v * 3 + 1] - minY) * scale + restMinY
            normalized[v * 3 + 2] = (rawVerts[v * 3 + 2] - cz) * scale
        }

        loadCustomTemplate(
            restJoints = previewJoints,
            vertices = normalized,
            faces = rawFaces.toIntArray()
        )
        return Pair(numVerts, rawFaces.size / 3)
    }

    /**
     * Loads an external binary glTF 2.0 (`.glb`) character mesh from a [ByteArray].
     */
    fun loadExternalGlbMesh(glbBytes: ByteArray): Pair<Int, Int> {
        return loadExternalGlbStream(glbBytes.inputStream())
    }

    /**
     * Streams an external binary glTF 2.0 (`.glb`) character mesh without buffering huge
     * embedded 4K textures, applies scene node transforms, auto-decimates ultra-high-poly meshes
     * for smooth real-time Android LBS skinning, normalizes to the SMPL rest skeleton, and
     * installs automatic 4-influence skinning weights via [loadCustomTemplate].
     *
     * @return Pair of `(activeVertexCount, activeTriangleCount)` loaded.
     */
    fun loadExternalGlbStream(input: InputStream): Pair<Int, Int> {
        val loaded = GlbMeshLoader.loadFromStream(input)
        val rawVerts = loaded.vertices
        val numVerts = rawVerts.size / 3

        var minX = Float.POSITIVE_INFINITY
        var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY
        var maxY = Float.NEGATIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY
        var maxZ = Float.NEGATIVE_INFINITY
        for (v in 0 until numVerts) {
            val x = rawVerts[v * 3]
            val y = rawVerts[v * 3 + 1]
            val z = rawVerts[v * 3 + 2]
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
        }

        val previewJoints = previewTemplate().joints
        val restMinY = previewJoints.minOf { it.y } - 0.08f
        val restMaxY = previewJoints.maxOf { it.y } + 0.12f
        val targetHeight = max(0.5f, restMaxY - restMinY)
        val meshHeight = max(1e-4f, maxY - minY)
        val scale = targetHeight / meshHeight
        val cx = 0.5f * (minX + maxX)
        val cz = 0.5f * (minZ + maxZ)

        val normalized = FloatArray(rawVerts.size)
        for (v in 0 until numVerts) {
            normalized[v * 3] = (rawVerts[v * 3] - cx) * scale
            normalized[v * 3 + 1] = (rawVerts[v * 3 + 1] - minY) * scale + restMinY
            normalized[v * 3 + 2] = (rawVerts[v * 3 + 2] - cz) * scale
        }

        loadCustomTemplate(
            restJoints = previewJoints,
            vertices = normalized,
            faces = loaded.faces
        )
        return Pair(numVerts, loaded.faces.size / 3)
    }

    /** Evaluates the legacy procedural or imported character mesh for previews. */
    fun forwardPreview(params: SmplParams): SmplOutput {
        val preview = previewTemplate()
        val (shapedJoints, shapedVertices) = applyShapeBetas(
            restJoints = preview.joints,
            restVertices = preview.mesh.vertices,
            shapes = params.shapes
        )

        val rh = Vec3(params.rh[0], params.rh[1], params.rh[2])
        val th = Vec3(params.th[0], params.th[1], params.th[2])

        val (posedJoints, worldTransforms) = LbsKinematics.forwardKinematics(
            restJoints = shapedJoints,
            rh = rh,
            th = th,
            bodyPoses = params.poses
        )

        val skinningTransforms = LbsKinematics.computeSkinningTransforms(
            restJoints = shapedJoints,
            worldTransforms = worldTransforms
        )

        val posedVertices = LbsKinematics.linearBlendSkinning(
            restVertices = shapedVertices,
            skinningTransforms = skinningTransforms,
            skinJointIndices = preview.mesh.jointIndices,
            skinJointWeights = preview.mesh.jointWeights,
            influencesPerVertex = MAX_INFLUENCES
        )

        val keypoints3d = posedJoints.map { j ->
            Keypoint3D(x = j.x, y = j.y, z = j.z, confidence = 1f)
        }

        return SmplOutput(
            joints3d = keypoints3d,
            jointTransforms = worldTransforms,
            vertices = posedVertices,
            faces = preview.mesh.faces.copyOf()
        )
    }

    private fun applyShapeBetas(
        restJoints: List<Vec3>,
        restVertices: FloatArray,
        shapes: FloatArray
    ): Pair<List<Vec3>, FloatArray> {
        var allZero = true
        for (b in shapes) {
            if (b != 0f) {
                allZero = false
                break
            }
        }
        if (allZero) {
            return Pair(restJoints, restVertices)
        }

        // Parametric shape basis calibrated to SMPL-like beta semantics:
        // beta[0]: overall height / stature
        // beta[1]: overall body width / girth
        // beta[2]: limb length proportion
        // beta[3]: shoulder / upper-body width
        // beta[4]: hip / lower-body width
        // beta[5]: torso depth (Z)
        val heightScale = (1f + 0.05f * shapes[0]).coerceIn(0.65f, 1.45f)
        val widthScale = (1f + 0.06f * shapes[1]).coerceIn(0.65f, 1.50f)
        val limbScale = (1f + 0.04f * shapes[2]).coerceIn(0.75f, 1.35f)
        val shoulderScale = (1f + 0.05f * shapes[3]).coerceIn(0.75f, 1.35f)
        val hipScale = (1f + 0.05f * shapes[4]).coerceIn(0.75f, 1.35f)
        val depthScale = (1f + 0.05f * shapes[5]).coerceIn(0.70f, 1.45f)

        val pelvis = restJoints[0]
        val minY = restJoints.minOf { it.y }

        val shapedJoints = restJoints.mapIndexed { idx, j ->
            val xFactor = when (idx) {
                13, 14, 16, 17, 18, 19, 20, 21, 22, 23 -> widthScale * shoulderScale * limbScale
                1, 2, 4, 5, 7, 8, 10, 11 -> widthScale * hipScale
                else -> widthScale
            }
            val yFactor = when (idx) {
                1, 2, 4, 5, 7, 8, 10, 11 -> heightScale * limbScale
                else -> heightScale
            }
            val zFactor = widthScale * depthScale
            Vec3(
                x = pelvis.x + (j.x - pelvis.x) * xFactor,
                y = minY + (j.y - minY) * yFactor,
                z = pelvis.z + (j.z - pelvis.z) * zFactor
            )
        }

        val numVerts = restVertices.size / 3
        val shapedVertices = FloatArray(restVertices.size)
        for (v in 0 until numVerts) {
            val vx = restVertices[v * 3]
            val vy = restVertices[v * 3 + 1]
            val vz = restVertices[v * 3 + 2]

            // Blend upper vs lower body horizontal scale smoothly around pelvis height
            val upperBlend = ((vy - pelvis.y) / 0.45f).coerceIn(0f, 1f)
            val regionXScale = hipScale * (1f - upperBlend) + shoulderScale * upperBlend
            val xFactor = widthScale * regionXScale * (1f + (limbScale - 1f) * upperBlend)
            val yFactor = heightScale * (limbScale * (1f - upperBlend) + upperBlend)
            val zFactor = widthScale * depthScale

            shapedVertices[v * 3] = pelvis.x + (vx - pelvis.x) * xFactor
            shapedVertices[v * 3 + 1] = minY + (vy - minY) * yFactor
            shapedVertices[v * 3 + 2] = pelvis.z + (vz - pelvis.z) * zFactor
        }

        return Pair(shapedJoints, shapedVertices)
    }

    private data class ProceduralMesh(
        val vertices: FloatArray,
        val faces: IntArray,
        val jointIndices: IntArray,
        val jointWeights: FloatArray
    )

    private data class PreviewTemplate(val joints: List<Vec3>, val mesh: ProceduralMesh)

    companion object {
        private const val MAX_INFLUENCES = 4

        private fun buildCalibratedRestJoints(gender: String): List<Vec3> {
            val neutralSmpl = SkeletonConfig.generateNeutralTPose3D(BodyType.SMPL)
            val normalizedGender = gender.trim().lowercase()
            val heightMul = when (normalizedGender) {
                "male" -> 1.02f
                "female" -> 0.95f
                else -> 1.00f
            }
            val shoulderMul = when (normalizedGender) {
                "male" -> 1.05f
                "female" -> 0.93f
                else -> 1.00f
            }
            val hipMul = when (normalizedGender) {
                "male" -> 0.98f
                "female" -> 1.04f
                else -> 1.00f
            }

            return neutralSmpl.mapIndexed { idx, kp ->
                val xMul = when (idx) {
                    13, 14, 16, 17, 18, 19, 20, 21, 22, 23 -> shoulderMul
                    1, 2, 4, 5, 7, 8, 10, 11 -> hipMul
                    else -> 1.0f
                }
                Vec3(kp.x * xMul, kp.y * heightMul, kp.z * heightMul)
            }
        }

        /**
         * Builds a low-poly articulated SMPL-compatible capsule/torso/head body mesh in rest T-pose
         * with normalized LBS skinning weights per vertex.
         */
        private fun buildProceduralBodyMesh(joints: List<Vec3>): ProceduralMesh {
            val verts = ArrayList<Float>()
            val faces = ArrayList<Int>()
            val jIndices = ArrayList<Int>()
            val jWeights = ArrayList<Float>()

            fun addVertex(p: Vec3, j0: Int, w0: Float, j1: Int = 0, w1: Float = 0f): Int {
                val idx = verts.size / 3
                verts.add(p.x)
                verts.add(p.y)
                verts.add(p.z)
                val sum = w0 + w1
                val nw0 = if (sum > 1e-8f) w0 / sum else 1f
                val nw1 = if (sum > 1e-8f) w1 / sum else 0f
                jIndices.add(j0); jIndices.add(j1); jIndices.add(0); jIndices.add(0)
                jWeights.add(nw0); jWeights.add(nw1); jWeights.add(0f); jWeights.add(0f)
                return idx
            }

            fun buildOrthonormalBasis(dir: Vec3): Pair<Vec3, Vec3> {
                val ref = if (abs(dir.y) < 0.9f) Vec3(0f, 1f, 0f) else Vec3(1f, 0f, 0f)
                val u = dir.cross(ref).normalized()
                val v = dir.cross(u).normalized()
                return Pair(u, v)
            }

            fun addCapsuleSegment(
                parentJoint: Int,
                childJoint: Int,
                radiusStartX: Float,
                radiusStartZ: Float,
                radiusEndX: Float,
                radiusEndZ: Float,
                radialSegments: Int = 8,
                lengthRings: Int = 3
            ) {
                val a = joints[parentJoint]
                val b = joints[childJoint]
                val diff = b - a
                val len = diff.norm()
                if (len < 1e-5f) return
                val axis = diff / len
                val (u, v) = buildOrthonormalBasis(axis)

                val ringStarts = IntArray(lengthRings + 1)
                for (r in 0..lengthRings) {
                    val t = r.toFloat() / lengthRings.toFloat()
                    val center = a + diff * t
                    val rx = radiusStartX * (1f - t) + radiusEndX * t
                    val rz = radiusStartZ * (1f - t) + radiusEndZ * t
                    ringStarts[r] = verts.size / 3
                    for (s in 0 until radialSegments) {
                        val angle = (2.0 * PI * s / radialSegments).toFloat()
                        val offset = u * (cos(angle) * rx) + v * (sin(angle) * rz)
                        addVertex(center + offset, parentJoint, 1f - t, childJoint, t)
                    }
                }

                // Side quads split into triangles
                for (r in 0 until lengthRings) {
                    val r0 = ringStarts[r]
                    val r1 = ringStarts[r + 1]
                    for (s in 0 until radialSegments) {
                        val sNext = (s + 1) % radialSegments
                        val i00 = r0 + s
                        val i01 = r0 + sNext
                        val i10 = r1 + s
                        val i11 = r1 + sNext
                        faces.add(i00); faces.add(i10); faces.add(i11)
                        faces.add(i00); faces.add(i11); faces.add(i01)
                    }
                }

                // Start & end caps
                val capStart = addVertex(a, parentJoint, 1f)
                val capEnd = addVertex(b, childJoint, 1f)
                for (s in 0 until radialSegments) {
                    val sNext = (s + 1) % radialSegments
                    faces.add(capStart); faces.add(ringStarts[0] + sNext); faces.add(ringStarts[0] + s)
                    faces.add(capEnd); faces.add(ringStarts[lengthRings] + s); faces.add(ringStarts[lengthRings] + sNext)
                }
            }

            fun addEllipsoid(
                jointIdx: Int,
                centerOffset: Vec3,
                rx: Float,
                ry: Float,
                rz: Float,
                latSteps: Int = 6,
                lonSteps: Int = 10
            ) {
                val center = joints[jointIdx] + centerOffset
                val topIdx = addVertex(center + Vec3(0f, ry, 0f), jointIdx, 1f)
                val ringStarts = IntArray(latSteps - 1)
                for (lat in 1 until latSteps) {
                    val phi = (PI * lat / latSteps).toFloat()
                    val sinPhi = sin(phi)
                    val cosPhi = cos(phi)
                    ringStarts[lat - 1] = verts.size / 3
                    for (lon in 0 until lonSteps) {
                        val theta = (2.0 * PI * lon / lonSteps).toFloat()
                        val p = Vec3(
                            center.x + rx * sinPhi * cos(theta),
                            center.y + ry * cosPhi,
                            center.z + rz * sinPhi * sin(theta)
                        )
                        addVertex(p, jointIdx, 1f)
                    }
                }
                val botIdx = addVertex(center + Vec3(0f, -ry, 0f), jointIdx, 1f)

                // Top cap
                val firstRing = ringStarts[0]
                for (lon in 0 until lonSteps) {
                    val next = (lon + 1) % lonSteps
                    faces.add(topIdx); faces.add(firstRing + lon); faces.add(firstRing + next)
                }
                // Middle bands
                for (lat in 0 until latSteps - 2) {
                    val r0 = ringStarts[lat]
                    val r1 = ringStarts[lat + 1]
                    for (lon in 0 until lonSteps) {
                        val next = (lon + 1) % lonSteps
                        faces.add(r0 + lon); faces.add(r1 + lon); faces.add(r1 + next)
                        faces.add(r0 + lon); faces.add(r1 + next); faces.add(r0 + next)
                    }
                }
                // Bottom cap
                val lastRing = ringStarts[latSteps - 2]
                for (lon in 0 until lonSteps) {
                    val next = (lon + 1) % lonSteps
                    faces.add(botIdx); faces.add(lastRing + next); faces.add(lastRing + lon)
                }
            }

            // Torso chain: pelvis -> spine -> spine1 -> spine2 -> neck
            addCapsuleSegment(0, 3, 0.145f, 0.100f, 0.135f, 0.095f, radialSegments = 10, lengthRings = 2)
            addCapsuleSegment(3, 6, 0.135f, 0.095f, 0.145f, 0.105f, radialSegments = 10, lengthRings = 2)
            addCapsuleSegment(6, 9, 0.145f, 0.105f, 0.165f, 0.110f, radialSegments = 10, lengthRings = 2)
            addCapsuleSegment(9, 12, 0.150f, 0.100f, 0.060f, 0.060f, radialSegments = 10, lengthRings = 2)
            // Neck to head
            addCapsuleSegment(12, 15, 0.058f, 0.058f, 0.055f, 0.055f, radialSegments = 8, lengthRings = 2)
            // Head ellipsoid (top of crown sits ~0.095m above head joint -> ~1.72m total neutral height)
            addEllipsoid(15, Vec3(0f, 0.005f, -0.045f), 0.082f, 0.095f, 0.095f)

            // Pelvis hip connectors & legs
            addCapsuleSegment(0, 1, 0.100f, 0.090f, 0.090f, 0.085f, radialSegments = 8, lengthRings = 1)
            addCapsuleSegment(0, 2, 0.100f, 0.090f, 0.090f, 0.085f, radialSegments = 8, lengthRings = 1)
            addCapsuleSegment(1, 4, 0.085f, 0.085f, 0.062f, 0.062f, radialSegments = 8, lengthRings = 3)
            addCapsuleSegment(2, 5, 0.085f, 0.085f, 0.062f, 0.062f, radialSegments = 8, lengthRings = 3)
            addCapsuleSegment(4, 7, 0.060f, 0.060f, 0.042f, 0.042f, radialSegments = 8, lengthRings = 3)
            addCapsuleSegment(5, 8, 0.060f, 0.060f, 0.042f, 0.042f, radialSegments = 8, lengthRings = 3)
            addCapsuleSegment(7, 10, 0.044f, 0.036f, 0.040f, 0.025f, radialSegments = 8, lengthRings = 2)
            addCapsuleSegment(8, 11, 0.044f, 0.036f, 0.040f, 0.025f, radialSegments = 8, lengthRings = 2)

            // Shoulders & arms
            addCapsuleSegment(9, 13, 0.075f, 0.070f, 0.062f, 0.060f, radialSegments = 8, lengthRings = 1)
            addCapsuleSegment(9, 14, 0.075f, 0.070f, 0.062f, 0.060f, radialSegments = 8, lengthRings = 1)
            addCapsuleSegment(13, 16, 0.062f, 0.060f, 0.056f, 0.056f, radialSegments = 8, lengthRings = 1)
            addCapsuleSegment(14, 17, 0.062f, 0.060f, 0.056f, 0.056f, radialSegments = 8, lengthRings = 1)
            addCapsuleSegment(16, 18, 0.052f, 0.052f, 0.042f, 0.042f, radialSegments = 8, lengthRings = 3)
            addCapsuleSegment(17, 19, 0.052f, 0.052f, 0.042f, 0.042f, radialSegments = 8, lengthRings = 3)
            addCapsuleSegment(18, 20, 0.040f, 0.040f, 0.030f, 0.030f, radialSegments = 8, lengthRings = 3)
            addCapsuleSegment(19, 21, 0.040f, 0.040f, 0.030f, 0.030f, radialSegments = 8, lengthRings = 3)
            addCapsuleSegment(20, 22, 0.030f, 0.018f, 0.026f, 0.014f, radialSegments = 6, lengthRings = 2)
            addCapsuleSegment(21, 23, 0.030f, 0.018f, 0.026f, 0.014f, radialSegments = 6, lengthRings = 2)

            return ProceduralMesh(
                vertices = verts.toFloatArray(),
                faces = faces.toIntArray(),
                jointIndices = jIndices.toIntArray(),
                jointWeights = jWeights.toFloatArray()
            )
        }

        /**
         * Computes smooth normalized LBS skinning weights (nearest [MAX_INFLUENCES] joints per vertex)
         * for arbitrary custom SMPL templates loaded via [loadCustomTemplate].
         */
        private fun computeAutomaticSkinWeights(
            restJoints: List<Vec3>,
            vertices: FloatArray
        ): Pair<IntArray, FloatArray> {
            val numVerts = vertices.size / 3
            val indices = IntArray(numVerts * MAX_INFLUENCES)
            val weights = FloatArray(numVerts * MAX_INFLUENCES)
            val distSq = FloatArray(LbsKinematics.NUM_SMPL_JOINTS)

            for (v in 0 until numVerts) {
                val vx = vertices[v * 3]
                val vy = vertices[v * 3 + 1]
                val vz = vertices[v * 3 + 2]

                for (j in 0 until LbsKinematics.NUM_SMPL_JOINTS) {
                    val jp = restJoints[j]
                    val dx = vx - jp.x
                    val dy = vy - jp.y
                    val dz = vz - jp.z
                    distSq[j] = dx * dx + dy * dy + dz * dz
                }

                // Select top MAX_INFLUENCES closest joints
                val bestJoints = IntArray(MAX_INFLUENCES) { -1 }
                val bestDists = FloatArray(MAX_INFLUENCES) { Float.POSITIVE_INFINITY }
                for (j in 0 until LbsKinematics.NUM_SMPL_JOINTS) {
                    val d = distSq[j]
                    if (d < bestDists[MAX_INFLUENCES - 1]) {
                        var pos = MAX_INFLUENCES - 1
                        while (pos > 0 && d < bestDists[pos - 1]) {
                            bestDists[pos] = bestDists[pos - 1]
                            bestJoints[pos] = bestJoints[pos - 1]
                            pos--
                        }
                        bestDists[pos] = d
                        bestJoints[pos] = j
                    }
                }

                val base = v * MAX_INFLUENCES
                var sumW = 0f
                for (k in 0 until MAX_INFLUENCES) {
                    indices[base + k] = bestJoints[k]
                    val d = sqrt(max(0f, bestDists[k]).toDouble()).toFloat()
                    val w = 1f / (d + 1e-4f).let { it * it }
                    weights[base + k] = w
                    sumW += w
                }
                val invSum = if (sumW > 1e-12f) 1f / sumW else 1f
                for (k in 0 until MAX_INFLUENCES) {
                    weights[base + k] *= invSum
                }
            }

            return Pair(indices, weights)
        }
    }
}
