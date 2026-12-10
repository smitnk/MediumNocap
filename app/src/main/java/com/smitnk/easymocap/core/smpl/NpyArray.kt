package com.smitnk.easymocap.core.smpl

import java.io.DataInputStream
import java.io.InputStream
import java.nio.ByteOrder

/** Minimal NumPy array reader for numeric model data. Never evaluates Python or deserializes pickle. */
internal class NpyArray private constructor(
    private val name: String,
    private val input: DataInputStream,
    val shape: IntArray,
    private val fortranOrder: Boolean,
    private val descriptor: String
) {
    fun floats(
        columns: Int = 1,
        keepColumns: Int = columns,
        transpose: Boolean = false
    ): FloatArray {
        val type = dtype()
        require(type.kind == 'f' && type.width in listOf(4, 8)) {
            "$name must contain float32 or float64 values"
        }

        val count = shape.reduce(Int::times)
        val rows = count / columns
        val result = FloatArray(rows * keepColumns)
        forEachIndex(count) { index ->
            val value = if (type.width == 4) {
                Float.fromBits(readBits(type).toInt())
            } else {
                Double.fromBits(readBits(type)).toFloat()
            }
            require(value.isFinite()) { "$name contains a non-finite float" }
            when {
                transpose -> result[index % columns * rows + index / columns] = value
                keepColumns == columns -> result[index] = value
                index % columns < keepColumns ->
                    result[index / columns * keepColumns + index % columns] = value
            }
        }
        return result
    }

    fun integers(): LongArray {
        val type = dtype()
        require(type.kind == 'i' || type.kind == 'u') { "$name must contain integer values" }
        val count = shape.reduce(Int::times)
        val result = LongArray(count)
        forEachIndex(count) { index ->
            val bits = readBits(type)
            result[index] = when {
                type.kind == 'u' && type.width == 1 -> bits and 0xff
                type.kind == 'u' && type.width == 2 -> bits and 0xffff
                type.kind == 'u' && type.width == 4 -> bits and 0xffffffff
                else -> bits
            }
        }
        return result
    }

    private inline fun forEachIndex(count: Int, visit: (Int) -> Unit) {
        if (!fortranOrder || shape.size < 2) {
            repeat(count, visit)
            return
        }
        // File order advances the first dimension fastest. The runtime uses row-major arrays.
        val coordinates = IntArray(shape.size)
        val strides = IntArray(shape.size) { 1 }
        for (axis in shape.lastIndex - 1 downTo 0) {
            strides[axis] = strides[axis + 1] * shape[axis + 1]
        }
        var index = 0
        repeat(count) {
            visit(index)
            for (axis in shape.indices) {
                coordinates[axis]++
                index += strides[axis]
                if (coordinates[axis] < shape[axis]) break
                coordinates[axis] = 0
                index -= strides[axis] * shape[axis]
            }
        }
    }

    private fun dtype(): Dtype {
        val match = numericType.matchEntire(descriptor)
        require(match != null) { "$name has unsupported numeric dtype $descriptor" }
        val (order, kind, width) = match.destructured
        require(order != "|" || width == "1") { "$name has invalid byte order for dtype $descriptor" }
        val littleEndian = order == "<" || (order == "=" && ByteOrder.nativeOrder() == ByteOrder.LITTLE_ENDIAN)
        return Dtype(kind.single(), width.toInt(), littleEndian)
    }

    private fun readBits(type: Dtype): Long = when (type.width) {
        1 -> input.readByte().toLong()
        2 -> input.readShort().let { if (type.littleEndian) java.lang.Short.reverseBytes(it) else it }.toLong()
        4 -> input.readInt().let { if (type.littleEndian) Integer.reverseBytes(it) else it }.toLong()
        8 -> input.readLong().let { if (type.littleEndian) java.lang.Long.reverseBytes(it) else it }
        else -> error("Unsupported NPY scalar width")
    }

    private data class Dtype(val kind: Char, val width: Int, val littleEndian: Boolean)

    companion object {
        private const val MAX_HEADER_BYTES = 16 * 1024
        private val magic = byteArrayOf(0x93.toByte(), 'N'.code.toByte(), 'U'.code.toByte(), 'M'.code.toByte(),
            'P'.code.toByte(), 'Y'.code.toByte())
        private val descriptorField = Regex("""['"]descr['"]\s*:\s*['"]([^'"]+)['"]""")
        private val fortranField = Regex("""['"]fortran_order['"]\s*:\s*(True|False)\b""")
        private val shapeField = Regex("""['"]shape['"]\s*:\s*\(([\d,\s]*)\)""")
        private val numericType = Regex("""([<>=|])([fiu])([1248])""")

        fun readHeader(stream: InputStream, name: String): NpyArray {
            val input = DataInputStream(stream)
            val signature = ByteArray(magic.size)
            input.readFully(signature)
            require(signature.contentEquals(magic)) { "$name has an invalid NumPy array signature" }
            val major = input.readUnsignedByte()
            val minor = input.readUnsignedByte()
            require(major in 1..3 && minor == 0) { "$name uses unsupported NPY version $major.$minor" }
            val length = if (major == 1) {
                java.lang.Short.reverseBytes(input.readShort()).toInt() and 0xffff
            } else {
                Integer.reverseBytes(input.readInt())
            }
            require(length in 1..MAX_HEADER_BYTES) { "$name has an invalid NPY header size" }
            val bytes = ByteArray(length)
            input.readFully(bytes)
            val charset = if (major == 3) Charsets.UTF_8 else Charsets.ISO_8859_1
            val header = bytes.toString(charset).trim()
            require(header.startsWith("{") && header.endsWith("}")) { "$name has an invalid NPY header" }
            val descriptor = descriptorField.findAll(header).singleOrNull()?.groupValues?.get(1)
            val order = fortranField.findAll(header).singleOrNull()?.groupValues?.get(1)
            val dimensions = shapeField.findAll(header).singleOrNull()?.groupValues?.get(1)
            require(descriptor != null && order != null && dimensions != null) {
                "$name has an unsupported NPY header. Export ordinary dense arrays."
            }
            require(!descriptor.trimStart('<', '>', '=', '|').startsWith('O')) {
                "$name contains a pickled object array. Export a dense numeric SMPL NPZ, including a dense J_regressor."
            }
            val shape = dimensions.trim().trimEnd(',').split(',').let { parts ->
                if (parts.size == 1 && parts[0].isBlank()) {
                    IntArray(0)
                } else {
                    IntArray(parts.size) { index ->
                        parts[index].trim().toIntOrNull()
                            ?: throw IllegalArgumentException("$name has an invalid NPY dimension")
                    }
                }
            }
            return NpyArray(name, input, shape, order == "True", descriptor)
        }
    }
}
