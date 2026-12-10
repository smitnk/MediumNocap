package com.smitnk.easymocap.core.io

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonParser
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.dataset.PersonKeypoints3D
import com.smitnk.easymocap.core.dataset.SkeletonConfig
import com.smitnk.easymocap.core.math.Mat3
import com.smitnk.easymocap.core.math.Rodrigues
import com.smitnk.easymocap.core.math.Vec3
import com.smitnk.easymocap.core.smpl.LbsKinematics
import com.smitnk.easymocap.core.smpl.SmplBodyModel
import com.smitnk.easymocap.core.smpl.SmplParams
import java.io.BufferedWriter
import java.io.File
import java.io.FileWriter
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.asin
import kotlin.math.atan2
import kotlin.math.cos

/**
 * Faithful Kotlin port of EasyMocap's `easymocap/mytools/reader.py`, `writer.py`, and
 * `file_utils.py` JSON/mesh/animation I/O using Gson, plus standard 24-joint SMPL BVH
 * motion export and Wavefront `.obj` mesh export.
 */
object MocapFileWriter {

    private val gson: Gson = GsonBuilder()
        .setPrettyPrinting()
        .serializeSpecialFloatingPointValues()
        .create()

    private const val RAD_TO_DEG = 180.0 / PI

    /**
     * Writes 2D person keypoints in the exact EasyMocap `annots` JSON schema:
     * ```json
     * {
     *   "filename": "000000.jpg",
     *   "height": 1080,
     *   "width": 1920,
     *   "annots": [
     *     {
     *       "personID": 0,
     *       "bbox": [xMin, yMin, xMax, yMax, score],
     *       "keypoints": [[x, y, conf], ...]
     *     }
     *   ]
     * }
     * ```
     */
    fun writeKeypoints2DJson(
        file: File,
        persons: List<PersonKeypoints2D>,
        imgWidth: Int,
        imgHeight: Int
    ) {
        ensureParentDir(file)

        val annots = persons.map { person ->
            linkedMapOf<String, Any>(
                "personID" to person.personId,
                "bbox" to person.bbox.map { it.toDouble() },
                "keypoints" to person.keypoints.map { kp ->
                    listOf(kp.x.toDouble(), kp.y.toDouble(), kp.confidence.toDouble())
                }
            )
        }

        val payload = linkedMapOf<String, Any>(
            "filename" to "${file.nameWithoutExtension}.jpg",
            "height" to imgHeight,
            "width" to imgWidth,
            "annots" to annots
        )

        file.writeText(gson.toJson(payload), Charsets.UTF_8)
    }

    /**
     * Reads 2D person keypoints from an EasyMocap `annots` JSON file (matching
     * `read_annot` in `easymocap/mytools/file_utils.py` and `read_keypoints2d` in `reader.py`).
     *
     * Supports both the standard object wrapper (`{"annots": [...]}`) and bare top-level arrays,
     * both `personID` and `id` keys, and both `keypoints` and `keypoints2d` keys.
     */
    fun readKeypoints2DJson(file: File): List<PersonKeypoints2D> {
        val root = JsonParser.parseString(file.readText(Charsets.UTF_8))
        val annotsArray: JsonArray = when {
            root.isJsonObject -> root.asJsonObject.getAsJsonArray("annots") ?: JsonArray()
            root.isJsonArray -> root.asJsonArray
            else -> return emptyList()
        }

        val persons = ArrayList<PersonKeypoints2D>(annotsArray.size())
        for (elem in annotsArray) {
            if (!elem.isJsonObject) continue
            val obj = elem.asJsonObject

            val personId = when {
                obj.has("personID") -> obj.get("personID").asInt
                obj.has("id") -> obj.get("id").asInt
                else -> 0
            }

            val kptsJson = when {
                obj.has("keypoints") && obj.get("keypoints").isJsonArray ->
                    obj.getAsJsonArray("keypoints")
                obj.has("keypoints2d") && obj.get("keypoints2d").isJsonArray ->
                    obj.getAsJsonArray("keypoints2d")
                else -> JsonArray()
            }

            val keypoints = ArrayList<Keypoint2D>(kptsJson.size())
            for (kpElem in kptsJson) {
                if (!kpElem.isJsonArray) continue
                val arr = kpElem.asJsonArray
                if (arr.size() < 2) continue
                val x = arr[0].asFloat
                val y = arr[1].asFloat
                val rawConf = if (arr.size() >= 3) arr[2].asFloat else 1f
                val conf = if (rawConf < 0f) 0f else rawConf
                keypoints.add(Keypoint2D(x = x, y = y, confidence = conf))
            }

            val bbox = parseBbox(obj.get("bbox"), keypoints)
            val bodyType = inferBodyType(keypoints.size)

            persons.add(
                PersonKeypoints2D(
                    personId = personId,
                    bbox = bbox,
                    keypoints = keypoints,
                    bodyType = bodyType
                )
            )
        }

        persons.sortBy { it.personId }
        return persons
    }

    /**
     * Writes 3D person keypoints in the exact EasyMocap `keypoints3d` JSON schema:
     * ```json
     * [
     *   {
     *     "id": 0,
     *     "keypoints3d": [[x, y, z, c], ...]
     *   }
     * ]
     * ```
     */
    fun writeKeypoints3DJson(file: File, persons: List<PersonKeypoints3D>) {
        ensureParentDir(file)

        val payload = persons.map { person ->
            linkedMapOf<String, Any>(
                "id" to person.personId,
                "keypoints3d" to person.keypoints.map { kp ->
                    listOf(
                        kp.x.toDouble(),
                        kp.y.toDouble(),
                        kp.z.toDouble(),
                        kp.confidence.toDouble()
                    )
                }
            )
        }

        file.writeText(gson.toJson(payload), Charsets.UTF_8)
    }

    /**
     * Reads 3D person keypoints from an EasyMocap `keypoints3d` JSON file (matching
     * `read_keypoints3d` in `easymocap/mytools/reader.py`).
     *
     * Supports both 4-column `[x, y, z, c]` and 3-column `[x, y, z]` arrays (defaulting
     * confidence to `1.0f`), and both `id` and `personID` keys.
     */
    fun readKeypoints3DJson(file: File): List<PersonKeypoints3D> {
        val root = JsonParser.parseString(file.readText(Charsets.UTF_8))
        val itemsArray: JsonArray = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> root.asJsonObject.getAsJsonArray("annots") ?: JsonArray()
            else -> return emptyList()
        }

        val persons = ArrayList<PersonKeypoints3D>(itemsArray.size())
        for (elem in itemsArray) {
            if (!elem.isJsonObject) continue
            val obj = elem.asJsonObject

            val personId = when {
                obj.has("id") -> obj.get("id").asInt
                obj.has("personID") -> obj.get("personID").asInt
                else -> 0
            }

            val kptsJson = obj.getAsJsonArray("keypoints3d") ?: JsonArray()
            val keypoints = ArrayList<Keypoint3D>(kptsJson.size())
            for (kpElem in kptsJson) {
                if (!kpElem.isJsonArray) continue
                val arr = kpElem.asJsonArray
                if (arr.size() < 3) continue
                val x = arr[0].asFloat
                val y = arr[1].asFloat
                val z = arr[2].asFloat
                val conf = if (arr.size() >= 4) arr[3].asFloat else 1f
                keypoints.add(Keypoint3D(x = x, y = y, z = z, confidence = conf))
            }

            persons.add(
                PersonKeypoints3D(
                    personId = personId,
                    keypoints = keypoints,
                    bodyType = inferBodyType(keypoints.size)
                )
            )
        }

        return persons
    }

    /**
     * Writes fitted SMPL parameters in the exact EasyMocap `smpl` JSON schema:
     * ```json
     * [
     *   {
     *     "id": 0,
     *     "Rh": [[rx, ry, rz]],
     *     "Th": [[tx, ty, tz]],
     *     "poses": [[...]],
     *     "shapes": [[...]]
     *   }
     * ]
     * ```
     */
    fun writeSmplParamsJson(file: File, paramsList: List<SmplParams>) {
        ensureParentDir(file)
        val payload = paramsList.map { it.toEasyMocapMap() }
        file.writeText(gson.toJson(payload), Charsets.UTF_8)
    }

    /**
     * Reads SMPL parameter records from an EasyMocap `smpl` JSON file (matching
     * `read_smpl` in `easymocap/mytools/reader.py`).
     */
    fun readSmplParamsJson(file: File): List<SmplParams> {
        val root = JsonParser.parseString(file.readText(Charsets.UTF_8))
        val itemsArray: JsonArray = when {
            root.isJsonArray -> root.asJsonArray
            root.isJsonObject -> root.asJsonObject.getAsJsonArray("annots") ?: JsonArray()
            else -> return emptyList()
        }

        val out = ArrayList<SmplParams>(itemsArray.size())
        for (elem in itemsArray) {
            if (!elem.isJsonObject) continue
            val obj = elem.asJsonObject

            val id = when {
                obj.has("id") -> obj.get("id").asInt
                obj.has("personID") -> obj.get("personID").asInt
                else -> 0
            }
            val rh = flattenFloatArray(obj.get("Rh"), expectedSize = 3)
            val th = flattenFloatArray(obj.get("Th"), expectedSize = 3)
            val rawPoses = flattenFloatArray(obj.get("poses"))
            val poses = when (rawPoses.size) {
                SmplParams.NUM_BODY_POSES, SmplParams.NUM_FULL_POSES -> rawPoses
                else -> FloatArray(SmplParams.NUM_BODY_POSES).also { dst ->
                    rawPoses.copyInto(dst, endIndex = minOf(rawPoses.size, dst.size))
                }
            }
            val shapes = flattenFloatArray(obj.get("shapes"), expectedSize = SmplParams.NUM_SHAPES)

            out.add(
                SmplParams(
                    id = id,
                    rh = rh,
                    th = th,
                    poses = poses,
                    shapes = shapes
                )
            )
        }
        return out
    }

    /**
     * Writes a triangle mesh in Wavefront `.obj` format with 1-based face vertex indices.
     *
     * @param file Destination `.obj` file.
     * @param vertices Flat vertex buffer `[x0, y0, z0, x1, y1, z1, ...]`.
     * @param faces Flat 0-based triangle index buffer `[i0, i1, i2, ...]`.
     */
    fun writeObjMesh(file: File, vertices: FloatArray, faces: IntArray) {
        require(vertices.size % 3 == 0) {
            "vertices length must be divisible by 3, got ${vertices.size}"
        }
        require(faces.size % 3 == 0) {
            "faces length must be divisible by 3, got ${faces.size}"
        }
        ensureParentDir(file)

        val numVertices = vertices.size / 3
        val numFaces = faces.size / 3

        BufferedWriter(FileWriter(file, Charsets.UTF_8)).use { writer ->
            writer.write("# EasyMocap Android Wavefront OBJ\n")
            writer.write("# Vertices: $numVertices, Faces: $numFaces\n")
            for (v in 0 until numVertices) {
                val base = v * 3
                writer.write(
                    String.format(
                        Locale.US,
                        "v %.6f %.6f %.6f\n",
                        vertices[base],
                        vertices[base + 1],
                        vertices[base + 2]
                    )
                )
            }
            for (f in 0 until numFaces) {
                val base = f * 3
                val i1 = faces[base] + 1
                val i2 = faces[base + 1] + 1
                val i3 = faces[base + 2] + 1
                writer.write("f $i1 $i2 $i3\n")
            }
        }
    }

    /**
     * Exports a temporal sequence of SMPL body parameters as a standard 24-joint Biovision
     * Hierarchy (`.bvh`) skeletal animation file compatible with Blender, Maya, and Unity.
     *
     * Hierarchy uses the canonical 24-joint SMPL tree rooted at `MidHip` with `Zrotation Xrotation Yrotation`
     * channels and rest-pose bone offsets from [SmplBodyModel].
     */
    fun writeBvhMotion(
        file: File,
        smplFrames: List<SmplParams>,
        model: SmplBodyModel,
        fps: Float = 30f
    ) {
        require(fps > 0f) { "fps must be positive, got $fps" }
        ensureParentDir(file)

        val jointNames = SkeletonConfig.getTopology(BodyType.SMPL).jointNames
        val parents = LbsKinematics.SMPL_PARENTS
        require(smplFrames.isNotEmpty())
        val shape = smplFrames.first().shapes
        require(smplFrames.all { it.shapes.contentEquals(shape) }) { "BVH requires a fixed body shape" }
        val restJoints = model.getRestJoints(shape)

        // Build adjacency list preserving SMPL joint index order
        val children = Array(LbsKinematics.NUM_SMPL_JOINTS) { mutableListOf<Int>() }
        for (j in 1 until LbsKinematics.NUM_SMPL_JOINTS) {
            val p = parents[j]
            if (p in 0 until LbsKinematics.NUM_SMPL_JOINTS) {
                children[p].add(j)
            }
        }

        val traversalOrder = ArrayList<Int>(LbsKinematics.NUM_SMPL_JOINTS)

        BufferedWriter(FileWriter(file, Charsets.UTF_8)).use { writer ->
            writer.write("HIERARCHY\n")

            fun writeJointNode(jointIdx: Int, depth: Int) {
                traversalOrder.add(jointIdx)
                val indent = "  ".repeat(depth)
                val innerIndent = "  ".repeat(depth + 1)

                if (jointIdx == 0) {
                    writer.write("${indent}ROOT ${jointNames[jointIdx]}\n")
                } else {
                    writer.write("${indent}JOINT ${jointNames[jointIdx]}\n")
                }
                writer.write("${indent}{\n")

                val offset = if (jointIdx == 0) {
                    Vec3.ZERO
                } else {
                    restJoints[jointIdx] - restJoints[parents[jointIdx]]
                }
                writer.write(
                    String.format(
                        Locale.US,
                        "${innerIndent}OFFSET %.6f %.6f %.6f\n",
                        offset.x,
                        offset.y,
                        offset.z
                    )
                )

                if (jointIdx == 0) {
                    writer.write(
                        "${innerIndent}CHANNELS 6 Xposition Yposition Zposition Zrotation Xrotation Yrotation\n"
                    )
                } else {
                    writer.write("${innerIndent}CHANNELS 3 Zrotation Xrotation Yrotation\n")
                }

                val jointChildren = children[jointIdx]
                if (jointChildren.isEmpty()) {
                    val endOffset = leafEndSiteOffset(jointIdx)
                    writer.write("${innerIndent}End Site\n")
                    writer.write("${innerIndent}{\n")
                    writer.write(
                        String.format(
                            Locale.US,
                            "${innerIndent}  OFFSET %.6f %.6f %.6f\n",
                            endOffset.x,
                            endOffset.y,
                            endOffset.z
                        )
                    )
                    writer.write("${innerIndent}}\n")
                } else {
                    for (childIdx in jointChildren) {
                        writeJointNode(childIdx, depth + 1)
                    }
                }

                writer.write("${indent}}\n")
            }

            writeJointNode(jointIdx = 0, depth = 0)

            val frameTime = 1.0 / fps.toDouble()
            writer.write("MOTION\n")
            writer.write("Frames: ${smplFrames.size}\n")
            writer.write(String.format(Locale.US, "Frame Time: %.6f\n", frameTime))

            val sb = StringBuilder(traversalOrder.size * 32)
            for (frame in smplFrames) {
                sb.setLength(0)
                val fullPoses = frame.fullPoses72()
                val rhMat = Rodrigues.rodrigues(Vec3(frame.rh[0], frame.rh[1], frame.rh[2]))

                val root = rhMat * restJoints[0] + Vec3(frame.th[0], frame.th[1], frame.th[2])
                sb.append(String.format(Locale.US, "%.6f %.6f %.6f", root.x, root.y, root.z))

                for (jointIdx in traversalOrder) {
                    val base = jointIdx * 3
                    val localAxisAngle = Vec3(
                        fullPoses[base],
                        fullPoses[base + 1],
                        fullPoses[base + 2]
                    )
                    val localMat = Rodrigues.rodrigues(localAxisAngle)
                    val rotMat = if (jointIdx == 0) rhMat * localMat else localMat
                    val (zDeg, xDeg, yDeg) = rotationMatrixToEulerZxyDegrees(rotMat)
                    sb.append(String.format(Locale.US, " %.6f %.6f %.6f", zDeg, xDeg, yDeg))
                }
                sb.append('\n')
                writer.write(sb.toString())
            }
        }
    }

    /**
     * Decomposes a 3x3 rotation matrix `R = Rz(z) * Rx(x) * Ry(y)` into intrinsic
     * Z-X-Y Euler angles in degrees `(zDeg, xDeg, yDeg)` for BVH `Zrotation Xrotation Yrotation`.
     */
    private fun rotationMatrixToEulerZxyDegrees(r: Mat3): Triple<Double, Double, Double> {
        val r21 = r[2, 1].toDouble().coerceIn(-1.0, 1.0)
        val xRad = asin(r21)
        val cosX = cos(xRad)

        val zRad: Double
        val yRad: Double
        if (abs(cosX) > 1e-6) {
            zRad = atan2(-r[0, 1].toDouble(), r[1, 1].toDouble())
            yRad = atan2(-r[2, 0].toDouble(), r[2, 2].toDouble())
        } else {
            // Gimbal lock fallback (cos(x) ~= 0)
            zRad = atan2(r[1, 0].toDouble(), r[0, 0].toDouble())
            yRad = 0.0
        }

        return Triple(zRad * RAD_TO_DEG, xRad * RAD_TO_DEG, yRad * RAD_TO_DEG)
    }

    private fun leafEndSiteOffset(jointIdx: Int): Vec3 = when (jointIdx) {
        15 -> Vec3(0f, 0.12f, 0f)      // head tip
        10, 11 -> Vec3(0f, 0f, 0.08f)  // LToeBase / RToeBase
        22 -> Vec3(0.08f, 0f, 0f)      // LHandIndex1
        23 -> Vec3(-0.08f, 0f, 0f)     // RHandIndex1
        else -> Vec3(0f, 0.05f, 0f)
    }

    private fun parseBbox(bboxElem: JsonElement?, keypoints: List<Keypoint2D>): FloatArray {
        if (bboxElem != null && bboxElem.isJsonArray) {
            val arr = bboxElem.asJsonArray
            val count = minOf(arr.size(), 5)
            if (count > 0) {
                return FloatArray(count) { i -> arr[i].asFloat }
            }
        }
        // Fallback: compute bounding box from valid keypoints (mirrors get_bbox_from_pose)
        val valid = keypoints.filter { it.confidence > 0f }
        if (valid.isEmpty()) return floatArrayOf(0f, 0f, 0f, 0f, 0f)
        val minX = valid.minOf { it.x }
        val minY = valid.minOf { it.y }
        val maxX = valid.maxOf { it.x }
        val maxY = valid.maxOf { it.y }
        return floatArrayOf(minX, minY, maxX, maxY, 1f)
    }

    private fun flattenFloatArray(elem: JsonElement?, expectedSize: Int = -1): FloatArray {
        val values = mutableListOf<Float>()
        fun collect(node: JsonElement?) {
            if (node == null || node.isJsonNull) return
            when {
                node.isJsonArray -> {
                    for (child in node.asJsonArray) collect(child)
                }
                node.isJsonPrimitive -> {
                    values.add(node.asFloat)
                }
            }
        }
        collect(elem)
        if (expectedSize > 0) {
            val out = FloatArray(expectedSize)
            val n = minOf(values.size, expectedSize)
            for (i in 0 until n) out[i] = values[i]
            return out
        }
        return values.toFloatArray()
    }

    private fun inferBodyType(jointCount: Int): BodyType = when (jointCount) {
        25 -> BodyType.BODY25
        15 -> BodyType.BODY15
        17 -> BodyType.COCO
        16 -> BodyType.MPII
        24 -> BodyType.SMPL
        33 -> BodyType.MEDIAPIPE33
        else -> BodyType.BODY25
    }

    private fun ensureParentDir(file: File) {
        val parent = file.parentFile
        if (parent != null && !parent.exists()) {
            parent.mkdirs()
        }
    }
}
