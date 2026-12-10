package com.smitnk.easymocap.core.smpl

import java.io.BufferedInputStream
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.util.zip.ZipInputStream
import kotlin.math.abs

/** Reads the dense numeric arrays required to run 24-joint SMPL. */
internal object SmplNpzLoader {
    private const val MAX_VERTICES = 10_000
    private const val MAX_FACES = 25_000
    private const val MAX_SHAPE_BETAS = 300
    private const val MAX_ENTRIES = 64
    private const val MAX_ARCHIVE_BYTES = 129 * 1024 * 1024
    private const val MAX_UNCOMPRESSED_BYTES = 128 * 1024 * 1024
    private const val JOINT_COUNT = DenseSmplModel.JOINT_COUNT
    private const val SHAPE_COUNT = DenseSmplModel.SHAPE_COUNT
    private const val POSE_FEATURE_COUNT = DenseSmplModel.POSE_FEATURE_COUNT
    private val requiredKeys = setOf(
        "v_template", "shapedirs", "posedirs", "J_regressor", "weights", "f", "kintree_table"
    )

    /** Consumes and closes [input]. */
    fun load(input: InputStream): DenseSmplModel {
        val fields = ModelFields()
        val seen = mutableSetOf<String>()
        val discard = ByteArray(8192)
        val boundedArchive = LimitedInputStream(input, MAX_ARCHIVE_BYTES, "SMPL NPZ archive")
        try {
            ZipInputStream(BufferedInputStream(boundedArchive)).use { zip ->
                val contents = LimitedInputStream(zip, MAX_UNCOMPRESSED_BYTES, "Uncompressed SMPL NPZ data")
                while (true) {
                    val entry = zip.nextEntry ?: break
                    require(seen.add(entry.name)) { "Duplicate NPZ entry: ${entry.name}" }
                    require(seen.size <= MAX_ENTRIES) { "SMPL NPZ contains too many entries" }
                    require(entry.size <= MAX_UNCOMPRESSED_BYTES) { "NPZ entry is too large: ${entry.name}" }
                    val key = entry.name.removeSuffix(".npy")
                    if (entry.name.endsWith(".npy")) {
                        val entryInput = BufferedInputStream(contents, 32 * 1024)
                        val array = NpyArray.readHeader(entryInput, key)
                        if (key in requiredKeys) {
                            fields.read(key, array)
                            require(entryInput.read() == -1) { "$key contains data beyond its declared shape" }
                        } else {
                            while (entryInput.read(discard) != -1) {
                                // Apply the same decompression limit to optional arrays.
                            }
                        }
                    } else {
                        while (contents.read(discard) != -1) {
                            // Skip non-array entries without extracting archive paths.
                        }
                    }
                }
            }
        } catch (error: IOException) {
            throw IllegalArgumentException("Cannot read SMPL NPZ: ${error.message ?: "incomplete or invalid data"}", error)
        }
        val missing = requiredKeys.filter { "$it.npy" !in seen }
        require(missing.isEmpty()) {
            "Expected a dense SMPL NPZ archive. Missing arrays: ${missing.joinToString()}"
        }
        return fields.build()
    }

    private class ModelFields {
        private lateinit var template: VertexArray
        private lateinit var shapeDirections: VertexArray
        private lateinit var poseDirections: VertexArray
        private lateinit var jointRegressor: VertexArray
        private lateinit var weights: VertexArray
        private lateinit var faces: IntArray
        private lateinit var parents: IntArray

        fun read(key: String, array: NpyArray) {
            val dims = array.shape
            when (key) {
                "v_template" -> {
                    require(dims.size == 2 && dims[1] == 3) { "v_template must have shape [V, 3]" }
                    template = VertexArray(vertices(key, dims[0]), array.floats())
                }
                "shapedirs" -> {
                    val betaCount = dims.lastOrNull()
                    require(betaCount != null && betaCount in SHAPE_COUNT..MAX_SHAPE_BETAS) {
                        "shapedirs must provide $SHAPE_COUNT to $MAX_SHAPE_BETAS shape coefficients"
                    }
                    val count = coordinateLayout(key, dims, betaCount)
                    shapeDirections = VertexArray(count, array.floats(columns = betaCount, keepColumns = SHAPE_COUNT))
                }
                "posedirs" -> {
                    val transposed = dims.size == 2 && dims[0] == POSE_FEATURE_COUNT && dims[1] != POSE_FEATURE_COUNT
                    val count = if (transposed) {
                        verticesFromCoordinates(key, dims[1])
                    } else {
                        coordinateLayout(key, dims, POSE_FEATURE_COUNT)
                    }
                    poseDirections = VertexArray(count, array.floats(
                        columns = if (transposed) count * 3 else POSE_FEATURE_COUNT,
                        transpose = transposed
                    ))
                }
                "J_regressor" -> {
                    require(dims.size == 2 && dims[0] == JOINT_COUNT) {
                        "J_regressor must be a dense [$JOINT_COUNT, V] array"
                    }
                    jointRegressor = VertexArray(vertices(key, dims[1]), array.floats())
                }
                "weights" -> {
                    require(dims.size == 2 && dims[1] == JOINT_COUNT) {
                        "weights must have shape [V, $JOINT_COUNT]"
                    }
                    weights = VertexArray(vertices(key, dims[0]), array.floats())
                }
                "f" -> {
                    require(dims.size == 2 && dims[0] in 1..MAX_FACES && dims[1] == 3) {
                        "f must have shape [F, 3] with 1 to $MAX_FACES triangles"
                    }
                    val indices = array.integers()
                    faces = IntArray(indices.size) { index ->
                        val value = indices[index]
                        require(value in 0 until MAX_VERTICES.toLong()) { "Invalid face index $value" }
                        value.toInt()
                    }
                }
                "kintree_table" -> {
                    require(dims.size == 2 && dims[0] == 2 && dims[1] == JOINT_COUNT) {
                        "kintree_table must have shape [2, $JOINT_COUNT]"
                    }
                    parents = parseParents(array.integers())
                }
            }
        }

        fun build(): DenseSmplModel {
            val count = template.vertexCount
            for ((key, array) in listOf(
                "shapedirs" to shapeDirections, "posedirs" to poseDirections,
                "J_regressor" to jointRegressor, "weights" to weights
            )) {
                require(array.vertexCount == count) {
                    "$key has ${array.vertexCount} vertices, but v_template has $count"
                }
            }
            require(faces.all { it < count }) { "A face index is outside v_template" }
            for (index in faces.indices step 3) {
                val a = faces[index]
                val b = faces[index + 1]
                val c = faces[index + 2]
                require(a != b && a != c && b != c) { "Face ${index / 3} has repeated vertex indices" }
            }
            validateWeights(weights.values)
            for (joint in 0 until JOINT_COUNT) {
                val rowStart = joint * count
                require((rowStart until rowStart + count).any { jointRegressor.values[it] != 0f }) {
                    "J_regressor row $joint is empty"
                }
            }
            return DenseSmplModel(
                template.values, shapeDirections.values, poseDirections.values,
                jointRegressor.values, weights.values, faces, parents
            )
        }
    }

    private fun parseParents(table: LongArray): IntArray {
        val jointIndices = mutableMapOf<Long, Int>()
        for (joint in 0 until JOINT_COUNT) {
            val id = table[JOINT_COUNT + joint]
            require(id in 0..Int.MAX_VALUE.toLong() && jointIndices.put(id, joint) == null) {
                "kintree_table joint IDs must be unique nonnegative integers"
            }
        }
        val rootParent = table[0]
        require(rootParent == -1L || rootParent == 0xffffffffL || rootParent == table[JOINT_COUNT]) {
            "kintree_table has an invalid root parent"
        }
        val parents = IntArray(JOINT_COUNT) { joint ->
            if (joint == 0) {
                -1
            } else {
                val parent = jointIndices[table[joint]]
                require(parent != null && parent < joint) {
                    "kintree_table parent for joint $joint must precede its child"
                }
                parent
            }
        }
        require(parents.contentEquals(LbsKinematics.SMPL_PARENTS)) { "Expected the standard 24-joint SMPL hierarchy" }
        return parents
    }

    private fun validateWeights(weights: FloatArray) {
        for (offset in weights.indices step JOINT_COUNT) {
            var sum = 0.0
            for (joint in 0 until JOINT_COUNT) {
                val value = weights[offset + joint]
                require(value in 0f..1f) { "Skinning weight at vertex ${offset / JOINT_COUNT} is outside [0, 1]" }
                sum += value
            }
            require(abs(sum - 1.0) <= 1e-4) {
                "Skinning weights at vertex ${offset / JOINT_COUNT} must sum to 1"
            }
        }
    }

    private fun coordinateLayout(key: String, dims: IntArray, coefficients: Int): Int =
        when {
            dims.size == 3 && dims[1] == 3 && dims[2] == coefficients -> vertices(key, dims[0])
            dims.size == 2 && dims[1] == coefficients -> verticesFromCoordinates(key, dims[0])
            else -> throw IllegalArgumentException("$key must have shape [V, 3, $coefficients] or [V * 3, $coefficients]")
        }

    private fun verticesFromCoordinates(key: String, coordinates: Int): Int {
        require(coordinates % 3 == 0) { "$key vertex coordinate dimension must be divisible by 3" }
        return vertices(key, coordinates / 3)
    }

    private fun vertices(key: String, count: Int): Int {
        require(count in 3..MAX_VERTICES) { "$key vertex count must be between 3 and $MAX_VERTICES" }
        return count
    }

    private data class VertexArray(val vertexCount: Int, val values: FloatArray)

    private class LimitedInputStream(
        input: InputStream,
        private var remaining: Int,
        private val description: String
    ) : FilterInputStream(input) {
        override fun read(): Int {
            val value = super.read()
            if (value != -1) consume(1)
            return value
        }

        override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
            val count = super.read(buffer, offset, minOf(length, remaining + 1))
            if (count > 0) consume(count)
            return count
        }

        private fun consume(count: Int) {
            require(count <= remaining) { "$description exceeds the size limit" }
            remaining -= count
        }
    }
}
