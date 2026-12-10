package com.smitnk.easymocap.core.smpl

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import com.smitnk.easymocap.core.math.Mat4
import com.smitnk.easymocap.core.math.Vec3
import java.io.InputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sqrt

/**
 * Lightweight, memory-safe binary glTF 2.0 (`.glb`) mesh loader for [SmplBodyModel]:
 * - Streams the 12-byte header, `JSON` chunk, and ONLY the binary byte span needed by mesh
 *   `POSITION` and `indices` bufferViews (skipping embedded 4K PNG/JPEG textures so 50+ MB
 *   character `.glb` files load without Android OOM).
 * - Applies the full glTF scene node hierarchy world transforms (`matrix` or `T * R * S`)
 *   so Mixamo, Blender, Hunyuan3D, and Meshy `.glb` exports preserve upright orientation.
 * - Automatically clusters/decimates ultra-high-poly meshes (> [MAX_REALTIME_TRIANGLES])
 *   so on-device 24-joint LBS skinning stays smooth at real-time frame rates.
 */
object GlbMeshLoader {

    const val MAX_REALTIME_TRIANGLES = 12_000
    private const val GLB_MAGIC = 0x46546C67 // "glTF"
    private const val CHUNK_JSON = 0x4E4F534A // "JSON"
    private const val CHUNK_BIN = 0x004E4942  // "BIN\0"

    data class LoadedMesh(
        val vertices: FloatArray,
        val faces: IntArray,
        val originalVertexCount: Int,
        val originalTriangleCount: Int
    )

    fun loadFromBytes(glbBytes: ByteArray): LoadedMesh {
        return loadFromStream(glbBytes.inputStream())
    }

    /**
     * Streams a `.glb` directly from [input] without buffering large embedded texture chunks.
     */
    fun loadFromStream(input: InputStream): LoadedMesh {
        val header = readExact(input, 12)
        val hdrBuf = ByteBuffer.wrap(header).order(ByteOrder.LITTLE_ENDIAN)
        val magic = hdrBuf.int
        val version = hdrBuf.int
        val totalLength = hdrBuf.int
        require(magic == GLB_MAGIC) { "Invalid GLB header magic (expected glTF)" }
        require(version == 2) { "Unsupported glTF version $version (expected 2)" }
        require(totalLength >= 20) { "Truncated GLB file ($totalLength bytes)" }

        var bytesRead = 12
        var jsonText: String? = null
        var root: JsonObject? = null
        var neededBinEnd = 0
        var binBytes: ByteArray? = null

        while (bytesRead + 8 <= totalLength) {
            val chunkHdr = readExact(input, 8)
            bytesRead += 8
            val cBuf = ByteBuffer.wrap(chunkHdr).order(ByteOrder.LITTLE_ENDIAN)
            val chunkLen = cBuf.int
            val chunkType = cBuf.int
            require(chunkLen >= 0 && bytesRead + chunkLen <= totalLength) {
                "Corrupt GLB chunk length $chunkLen"
            }

            when (chunkType) {
                CHUNK_JSON -> {
                    val jBytes = readExact(input, chunkLen)
                    bytesRead += chunkLen
                    jsonText = String(jBytes, Charsets.UTF_8).trimEnd('\u0000', ' ')
                    root = JsonParser.parseString(jsonText).asJsonObject
                    neededBinEnd = computeRequiredBinBytes(root!!)
                }
                CHUNK_BIN -> {
                    val toRead = if (neededBinEnd in 1..chunkLen) neededBinEnd else chunkLen
                    binBytes = readExact(input, toRead)
                    bytesRead += toRead
                    val remaining = chunkLen - toRead
                    if (remaining > 0) {
                        skipExact(input, remaining.toLong())
                        bytesRead += remaining
                    }
                }
                else -> {
                    skipExact(input, chunkLen.toLong())
                    bytesRead += chunkLen
                }
            }
        }

        val jsonRoot = requireNotNull(root) { "GLB missing JSON chunk" }
        val bin = requireNotNull(binBytes) { "GLB missing BIN chunk" }
        return extractMeshes(jsonRoot, bin)
    }

    /**
     * Scans only `meshes[].primitives[]` `POSITION` and `indices` accessors to find the highest
     * byte offset needed in the BIN chunk, skipping trailing embedded PNG/JPEG textures.
     */
    private fun computeRequiredBinBytes(root: JsonObject): Int {
        val meshes = root.getAsJsonArray("meshes") ?: return 0
        val accessors = root.getAsJsonArray("accessors") ?: return 0
        val bufferViews = root.getAsJsonArray("bufferViews") ?: return 0
        var maxEnd = 0

        fun markAccessor(accIdx: Int) {
            if (accIdx !in 0 until accessors.size()) return
            val acc = accessors[accIdx].asJsonObject
            val bvIdx = acc.get("bufferView")?.asInt ?: return
            if (bvIdx !in 0 until bufferViews.size()) return
            val bv = bufferViews[bvIdx].asJsonObject
            val bvOff = bv.get("byteOffset")?.asInt ?: 0
            val bvLen = bv.get("byteLength")?.asInt ?: 0
            if (bvOff + bvLen > maxEnd) maxEnd = bvOff + bvLen
        }

        for (m in meshes) {
            val prims = m.asJsonObject.getAsJsonArray("primitives") ?: continue
            for (p in prims) {
                val prim = p.asJsonObject
                val attrs = prim.getAsJsonObject("attributes")
                if (attrs != null && attrs.has("POSITION")) {
                    markAccessor(attrs.get("POSITION").asInt)
                }
                if (prim.has("indices")) {
                    markAccessor(prim.get("indices").asInt)
                }
            }
        }
        return maxEnd
    }

    private fun extractMeshes(root: JsonObject, bin: ByteArray): LoadedMesh {
        val meshes = root.getAsJsonArray("meshes")
        val accessors = root.getAsJsonArray("accessors")
        val bufferViews = root.getAsJsonArray("bufferViews")
        require(meshes != null && accessors != null && bufferViews != null && meshes.size() > 0) {
            "GLB contains no meshes"
        }

        // Compute world transform per mesh instance from scene node hierarchy
        val meshInstances = collectMeshInstances(root)
        val instancesToProcess = if (meshInstances.isNotEmpty()) {
            meshInstances
        } else {
            (0 until meshes.size()).map { it to Mat4.identity() }
        }

        // First pass: count exact total vertices and triangle indices (zero boxing)
        var totalVerts = 0
        var totalIndices = 0
        for ((meshIdx, _) in instancesToProcess) {
            if (meshIdx !in 0 until meshes.size()) continue
            val prims = meshes[meshIdx].asJsonObject.getAsJsonArray("primitives") ?: continue
            for (pElem in prims) {
                val prim = pElem.asJsonObject
                val mode = prim.get("mode")?.asInt ?: 4
                if (mode != 4) continue
                val attrs = prim.getAsJsonObject("attributes") ?: continue
                if (!attrs.has("POSITION")) continue
                val posAcc = accessors[attrs.get("POSITION").asInt].asJsonObject
                val vCnt = posAcc.get("count").asInt
                totalVerts += vCnt
                totalIndices += if (prim.has("indices")) {
                    val idxAcc = accessors[prim.get("indices").asInt].asJsonObject
                    (idxAcc.get("count").asInt / 3) * 3
                } else {
                    (vCnt / 3) * 3
                }
            }
        }

        require(totalVerts >= 3 && totalIndices >= 3) {
            "GLB must contain at least 3 vertices and 1 triangle face"
        }

        val verts = FloatArray(totalVerts * 3)
        val faces = IntArray(totalIndices)
        val binBuf = ByteBuffer.wrap(bin).order(ByteOrder.LITTLE_ENDIAN)

        var vCursor = 0
        var fCursor = 0
        for ((meshIdx, worldMat) in instancesToProcess) {
            if (meshIdx !in 0 until meshes.size()) continue
            val prims = meshes[meshIdx].asJsonObject.getAsJsonArray("primitives") ?: continue
            for (pElem in prims) {
                val prim = pElem.asJsonObject
                val mode = prim.get("mode")?.asInt ?: 4
                if (mode != 4) continue
                val attrs = prim.getAsJsonObject("attributes") ?: continue
                if (!attrs.has("POSITION")) continue

                val posAcc = accessors[attrs.get("POSITION").asInt].asJsonObject
                val posView = bufferViews[posAcc.get("bufferView").asInt].asJsonObject
                val posCount = posAcc.get("count").asInt
                val posOffset = (posView.get("byteOffset")?.asInt ?: 0) + (posAcc.get("byteOffset")?.asInt ?: 0)
                val posStride = posView.get("byteStride")?.asInt ?: 12

                val baseVertIdx = vCursor
                for (v in 0 until posCount) {
                    val off = posOffset + v * posStride
                    if (off + 12 > bin.size) break
                    val lx = binBuf.getFloat(off)
                    val ly = binBuf.getFloat(off + 4)
                    val lz = binBuf.getFloat(off + 8)
                    val wp = worldMat.transformPoint(Vec3(lx, ly, lz))
                    val dst = vCursor * 3
                    verts[dst] = wp.x
                    verts[dst + 1] = wp.y
                    verts[dst + 2] = wp.z
                    vCursor++
                }
                val actualAdded = vCursor - baseVertIdx

                if (prim.has("indices")) {
                    val idxAcc = accessors[prim.get("indices").asInt].asJsonObject
                    val idxView = bufferViews[idxAcc.get("bufferView").asInt].asJsonObject
                    val idxCount = idxAcc.get("count").asInt
                    val compType = idxAcc.get("componentType").asInt
                    val idxOffset = (idxView.get("byteOffset")?.asInt ?: 0) + (idxAcc.get("byteOffset")?.asInt ?: 0)
                    val elemSize = when (compType) {
                        5121 -> 1
                        5123 -> 2
                        5125 -> 4
                        else -> continue
                    }
                    val idxStride = idxView.get("byteStride")?.asInt ?: elemSize
                    var k = 0
                    while (k + 2 < idxCount && fCursor + 2 < faces.size) {
                        val o0 = idxOffset + k * idxStride
                        val o1 = idxOffset + (k + 1) * idxStride
                        val o2 = idxOffset + (k + 2) * idxStride
                        if (o2 + elemSize > bin.size) break
                        val i0 = readIndex(binBuf, o0, compType)
                        val i1 = readIndex(binBuf, o1, compType)
                        val i2 = readIndex(binBuf, o2, compType)
                        if (i0 in 0 until actualAdded && i1 in 0 until actualAdded && i2 in 0 until actualAdded) {
                            faces[fCursor++] = baseVertIdx + i0
                            faces[fCursor++] = baseVertIdx + i1
                            faces[fCursor++] = baseVertIdx + i2
                        }
                        k += 3
                    }
                } else {
                    var v = 0
                    while (v + 2 < actualAdded && fCursor + 2 < faces.size) {
                        faces[fCursor++] = baseVertIdx + v
                        faces[fCursor++] = baseVertIdx + v + 1
                        faces[fCursor++] = baseVertIdx + v + 2
                        v += 3
                    }
                }
            }
        }

        val finalVerts = if (vCursor * 3 == verts.size) verts else verts.copyOf(vCursor * 3)
        val finalFaces = if (fCursor == faces.size) faces else faces.copyOf(fCursor)
        val origVerts = vCursor
        val origTris = fCursor / 3

        if (origTris <= MAX_REALTIME_TRIANGLES) {
            return LoadedMesh(finalVerts, finalFaces, origVerts, origTris)
        }

        // Spatial vertex-clustering decimation for smooth real-time Android LBS skinning
        val (decVerts, decFaces) = decimateSpatialGrid(finalVerts, finalFaces, MAX_REALTIME_TRIANGLES)
        return LoadedMesh(decVerts, decFaces, origVerts, origTris)
    }

    private fun readIndex(buf: ByteBuffer, offset: Int, compType: Int): Int = when (compType) {
        5121 -> buf.get(offset).toInt() and 0xFF
        5123 -> buf.getShort(offset).toInt() and 0xFFFF
        else -> buf.getInt(offset)
    }

    private fun collectMeshInstances(root: JsonObject): List<Pair<Int, Mat4>> {
        val nodes = root.getAsJsonArray("nodes") ?: return emptyList()
        val scenes = root.getAsJsonArray("scenes")
        val sceneIdx = root.get("scene")?.asInt ?: 0
        val rootNodeIds: List<Int> = if (scenes != null && sceneIdx in 0 until scenes.size()) {
            val sNodes = scenes[sceneIdx].asJsonObject.getAsJsonArray("nodes")
            sNodes?.map { it.asInt } ?: emptyList()
        } else {
            emptyList()
        }
        if (rootNodeIds.isEmpty()) return emptyList()

        val result = ArrayList<Pair<Int, Mat4>>()
        fun traverse(nodeId: Int, parentMat: Mat4) {
            if (nodeId !in 0 until nodes.size()) return
            val node = nodes[nodeId].asJsonObject
            val local = parseNodeTransform(node)
            val world = parentMat * local
            if (node.has("mesh")) {
                result.add(node.get("mesh").asInt to world)
            }
            val children = node.getAsJsonArray("children") ?: return
            for (child in children) {
                traverse(child.asInt, world)
            }
        }

        for (rid in rootNodeIds) {
            traverse(rid, Mat4.identity())
        }
        return result
    }

    private fun parseNodeTransform(node: JsonObject): Mat4 {
        if (node.has("matrix")) {
            val m = node.getAsJsonArray("matrix")
            if (m != null && m.size() == 16) {
                // glTF matrix is column-major; Mat4 stores row-major
                val rm = FloatArray(16)
                for (r in 0 until 4) {
                    for (c in 0 until 4) {
                        rm[r * 4 + c] = m[c * 4 + r].asFloat
                    }
                }
                return Mat4(rm)
            }
        }
        val t = parseVec3(node.getAsJsonArray("translation"), 0f, 0f, 0f)
        val s = parseVec3(node.getAsJsonArray("scale"), 1f, 1f, 1f)
        val qArr = node.getAsJsonArray("rotation")
        val qx = qArr?.get(0)?.asFloat ?: 0f
        val qy = qArr?.get(1)?.asFloat ?: 0f
        val qz = qArr?.get(2)?.asFloat ?: 0f
        val qw = qArr?.get(3)?.asFloat ?: 1f

        val len = sqrt(qx * qx + qy * qy + qz * qz + qw * qw).coerceAtLeast(1e-6f)
        val x = qx / len; val y = qy / len; val z = qz / len; val w = qw / len

        val r00 = 1f - 2f * (y * y + z * z)
        val r01 = 2f * (x * y - z * w)
        val r02 = 2f * (x * z + y * w)
        val r10 = 2f * (x * y + z * w)
        val r11 = 1f - 2f * (x * x + z * z)
        val r12 = 2f * (y * z - x * w)
        val r20 = 2f * (x * z - y * w)
        val r21 = 2f * (y * z + x * w)
        val r22 = 1f - 2f * (x * x + y * y)

        return Mat4(
            floatArrayOf(
                r00 * s.x, r01 * s.y, r02 * s.z, t.x,
                r10 * s.x, r11 * s.y, r12 * s.z, t.y,
                r20 * s.x, r21 * s.y, r22 * s.z, t.z,
                0f, 0f, 0f, 1f
            )
        )
    }

    private fun parseVec3(arr: JsonArray?, dx: Float, dy: Float, dz: Float): Vec3 {
        if (arr == null || arr.size() < 3) return Vec3(dx, dy, dz)
        return Vec3(arr[0].asFloat, arr[1].asFloat, arr[2].asFloat)
    }

    /**
     * Fast spatial grid vertex-clustering decimation preserving overall silhouette while capping
     * triangle count near [targetMaxTris] so mobile LBS skinning stays smooth.
     */
    private fun decimateSpatialGrid(
        verts: FloatArray,
        faces: IntArray,
        targetMaxTris: Int
    ): Pair<FloatArray, IntArray> {
        val numVerts = verts.size / 3
        var minX = Float.POSITIVE_INFINITY; var maxX = Float.NEGATIVE_INFINITY
        var minY = Float.POSITIVE_INFINITY; var maxY = Float.NEGATIVE_INFINITY
        var minZ = Float.POSITIVE_INFINITY; var maxZ = Float.NEGATIVE_INFINITY
        for (v in 0 until numVerts) {
            val x = verts[v * 3]; val y = verts[v * 3 + 1]; val z = verts[v * 3 + 2]
            if (x < minX) minX = x; if (x > maxX) maxX = x
            if (y < minY) minY = y; if (y > maxY) maxY = y
            if (z < minZ) minZ = z; if (z > maxZ) maxZ = z
        }
        val span = max(1e-4f, max(maxX - minX, max(maxY - minY, maxZ - minZ)))
        val gridRes = max(24, min(96, sqrt(targetMaxTris.toDouble()).toInt()))
        val invCell = gridRes / span

        val cellToNewIdx = HashMap<Long, Int>(targetMaxTris)
        val oldToNew = IntArray(numVerts)
        val sumX = ArrayList<Double>()
        val sumY = ArrayList<Double>()
        val sumZ = ArrayList<Double>()
        val counts = ArrayList<Int>()

        for (v in 0 until numVerts) {
            val x = verts[v * 3]; val y = verts[v * 3 + 1]; val z = verts[v * 3 + 2]
            val gx = floor((x - minX) * invCell).toLong().coerceIn(0L, 1023L)
            val gy = floor((y - minY) * invCell).toLong().coerceIn(0L, 1023L)
            val gz = floor((z - minZ) * invCell).toLong().coerceIn(0L, 1023L)
            val key = (gx shl 20) or (gy shl 10) or gz
            val idx = cellToNewIdx.getOrPut(key) {
                sumX.add(0.0); sumY.add(0.0); sumZ.add(0.0); counts.add(0)
                sumX.size - 1
            }
            oldToNew[v] = idx
            sumX[idx] = sumX[idx] + x
            sumY[idx] = sumY[idx] + y
            sumZ[idx] = sumZ[idx] + z
            counts[idx] = counts[idx] + 1
        }

        val newVertCount = sumX.size
        val outVerts = FloatArray(newVertCount * 3)
        for (i in 0 until newVertCount) {
            val inv = 1.0 / max(1, counts[i])
            outVerts[i * 3] = (sumX[i] * inv).toFloat()
            outVerts[i * 3 + 1] = (sumY[i] * inv).toFloat()
            outVerts[i * 3 + 2] = (sumZ[i] * inv).toFloat()
        }

        val outFacesList = IntArray(faces.size)
        var fOut = 0
        var i = 0
        while (i + 2 < faces.size) {
            val a = oldToNew[faces[i]]
            val b = oldToNew[faces[i + 1]]
            val c = oldToNew[faces[i + 2]]
            if (a != b && b != c && a != c) {
                outFacesList[fOut++] = a
                outFacesList[fOut++] = b
                outFacesList[fOut++] = c
            }
            i += 3
        }
        return Pair(outVerts, outFacesList.copyOf(fOut))
    }

    private fun readExact(input: InputStream, count: Int): ByteArray {
        val out = ByteArray(count)
        var offset = 0
        while (offset < count) {
            val n = input.read(out, offset, count - offset)
            require(n > 0) { "Unexpected EOF while reading GLB ($offset / $count bytes)" }
            offset += n
        }
        return out
    }

    private fun skipExact(input: InputStream, count: Long) {
        var remaining = count
        while (remaining > 0L) {
            val skipped = input.skip(remaining)
            if (skipped > 0L) {
                remaining -= skipped
            } else {
                val b = input.read()
                if (b < 0) break
                remaining -= 1L
            }
        }
    }
}
