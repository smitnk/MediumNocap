package com.smitnk.easymocap.core.math

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * 2D vector with single-precision components.
 */
data class Vec2(val x: Float, val y: Float) {
    operator fun plus(other: Vec2): Vec2 = Vec2(x + other.x, y + other.y)
    operator fun minus(other: Vec2): Vec2 = Vec2(x - other.x, y - other.y)
    operator fun times(scalar: Float): Vec2 = Vec2(x * scalar, y * scalar)
    operator fun div(scalar: Float): Vec2 = Vec2(x / scalar, y / scalar)
    operator fun unaryMinus(): Vec2 = Vec2(-x, -y)

    fun dot(other: Vec2): Float = x * other.x + y * other.y
    fun norm(): Float = sqrt((x * x + y * y).toDouble()).toFloat()

    fun normalized(): Vec2 {
        val n = norm()
        return if (n > 1e-12f) this / n else ZERO
    }

    companion object {
        val ZERO = Vec2(0f, 0f)
    }
}

/**
 * 3D vector with single-precision components and standard linear algebra operations.
 */
data class Vec3(val x: Float, val y: Float, val z: Float) {
    operator fun plus(other: Vec3): Vec3 = Vec3(x + other.x, y + other.y, z + other.z)
    operator fun minus(other: Vec3): Vec3 = Vec3(x - other.x, y - other.y, z - other.z)
    operator fun times(scalar: Float): Vec3 = Vec3(x * scalar, y * scalar, z * scalar)
    operator fun div(scalar: Float): Vec3 = Vec3(x / scalar, y / scalar, z / scalar)
    operator fun unaryMinus(): Vec3 = Vec3(-x, -y, -z)

    fun dot(other: Vec3): Float = x * other.x + y * other.y + z * other.z

    fun cross(other: Vec3): Vec3 = Vec3(
        y * other.z - z * other.y,
        z * other.x - x * other.z,
        x * other.y - y * other.x
    )

    fun norm(): Float = sqrt((x * x + y * y + z * z).toDouble()).toFloat()

    fun normalized(): Vec3 {
        val n = norm()
        return if (n > 1e-12f) this / n else ZERO
    }

    fun toFloatArray(): FloatArray = floatArrayOf(x, y, z)

    companion object {
        val ZERO = Vec3(0f, 0f, 0f)
    }
}

operator fun Float.times(v: Vec3): Vec3 = v * this

/**
 * Row-major 3x3 single-precision matrix (length 9), matching EasyMocap's NumPy/PyTorch layout.
 */
class Mat3(val data: FloatArray) {
    init {
        require(data.size == 9) { "Mat3 requires a FloatArray of length 9, got ${data.size}" }
    }

    operator fun get(r: Int, c: Int): Float = data[r * 3 + c]

    operator fun set(r: Int, c: Int, value: Float) {
        data[r * 3 + c] = value
    }

    fun transpose(): Mat3 = Mat3(
        floatArrayOf(
            data[0], data[3], data[6],
            data[1], data[4], data[7],
            data[2], data[5], data[8]
        )
    )

    operator fun plus(other: Mat3): Mat3 {
        val out = FloatArray(9)
        for (i in 0 until 9) out[i] = data[i] + other.data[i]
        return Mat3(out)
    }

    operator fun minus(other: Mat3): Mat3 {
        val out = FloatArray(9)
        for (i in 0 until 9) out[i] = data[i] - other.data[i]
        return Mat3(out)
    }

    operator fun times(scalar: Float): Mat3 {
        val out = FloatArray(9)
        for (i in 0 until 9) out[i] = data[i] * scalar
        return Mat3(out)
    }

    operator fun times(other: Mat3): Mat3 {
        val out = FloatArray(9)
        val a = data
        val b = other.data
        for (r in 0 until 3) {
            val r3 = r * 3
            val a0 = a[r3].toDouble()
            val a1 = a[r3 + 1].toDouble()
            val a2 = a[r3 + 2].toDouble()
            for (c in 0 until 3) {
                out[r3 + c] = (a0 * b[c] + a1 * b[3 + c] + a2 * b[6 + c]).toFloat()
            }
        }
        return Mat3(out)
    }

    operator fun times(v: Vec3): Vec3 = Vec3(
        (data[0].toDouble() * v.x + data[1].toDouble() * v.y + data[2].toDouble() * v.z).toFloat(),
        (data[3].toDouble() * v.x + data[4].toDouble() * v.y + data[5].toDouble() * v.z).toFloat(),
        (data[6].toDouble() * v.x + data[7].toDouble() * v.y + data[8].toDouble() * v.z).toFloat()
    )

    fun det(): Float {
        val a00 = data[0].toDouble()
        val a01 = data[1].toDouble()
        val a02 = data[2].toDouble()
        val a10 = data[3].toDouble()
        val a11 = data[4].toDouble()
        val a12 = data[5].toDouble()
        val a20 = data[6].toDouble()
        val a21 = data[7].toDouble()
        val a22 = data[8].toDouble()
        val d = a00 * (a11 * a22 - a12 * a21) -
            a01 * (a10 * a22 - a12 * a20) +
            a02 * (a10 * a21 - a11 * a20)
        return d.toFloat()
    }

    fun inverse(): Mat3 {
        val a00 = data[0].toDouble()
        val a01 = data[1].toDouble()
        val a02 = data[2].toDouble()
        val a10 = data[3].toDouble()
        val a11 = data[4].toDouble()
        val a12 = data[5].toDouble()
        val a20 = data[6].toDouble()
        val a21 = data[7].toDouble()
        val a22 = data[8].toDouble()

        val c00 = a11 * a22 - a12 * a21
        val c01 = -(a10 * a22 - a12 * a20)
        val c02 = a10 * a21 - a11 * a20

        val det = a00 * c00 + a01 * c01 + a02 * c02
        if (abs(det) < 1e-12) {
            throw ArithmeticException("Mat3 is singular (det=$det) and cannot be inverted")
        }

        val invDet = 1.0 / det
        val c10 = -(a01 * a22 - a02 * a21)
        val c11 = a00 * a22 - a02 * a20
        val c12 = -(a00 * a21 - a01 * a20)

        val c20 = a01 * a12 - a02 * a11
        val c21 = -(a00 * a12 - a02 * a10)
        val c22 = a00 * a11 - a01 * a10

        return Mat3(
            floatArrayOf(
                (c00 * invDet).toFloat(), (c10 * invDet).toFloat(), (c20 * invDet).toFloat(),
                (c01 * invDet).toFloat(), (c11 * invDet).toFloat(), (c21 * invDet).toFloat(),
                (c02 * invDet).toFloat(), (c12 * invDet).toFloat(), (c22 * invDet).toFloat()
            )
        )
    }

    fun copy(): Mat3 = Mat3(data.copyOf())

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Mat3) return false
        return data.contentEquals(other.data)
    }

    override fun hashCode(): Int = data.contentHashCode()

    override fun toString(): String =
        "Mat3([${data[0]}, ${data[1]}, ${data[2]}; ${data[3]}, ${data[4]}, ${data[5]}; ${data[6]}, ${data[7]}, ${data[8]}])"

    companion object {
        fun identity(): Mat3 = Mat3(
            floatArrayOf(
                1f, 0f, 0f,
                0f, 1f, 0f,
                0f, 0f, 1f
            )
        )

        fun zeros(): Mat3 = Mat3(FloatArray(9))

        fun of(
            m00: Float, m01: Float, m02: Float,
            m10: Float, m11: Float, m12: Float,
            m20: Float, m21: Float, m22: Float
        ): Mat3 = Mat3(floatArrayOf(m00, m01, m02, m10, m11, m12, m20, m21, m22))
    }
}

/**
 * Row-major 4x4 single-precision matrix (length 16), matching EasyMocap's lbs.transform_mat layout,
 * with OpenGL ES column-major conversion.
 */
class Mat4(val data: FloatArray) {
    init {
        require(data.size == 16) { "Mat4 requires a FloatArray of length 16, got ${data.size}" }
    }

    operator fun get(r: Int, c: Int): Float = data[r * 4 + c]

    operator fun set(r: Int, c: Int, value: Float) {
        data[r * 4 + c] = value
    }

    operator fun times(other: Mat4): Mat4 {
        val out = FloatArray(16)
        val a = data
        val b = other.data
        for (r in 0 until 4) {
            val r4 = r * 4
            val a0 = a[r4].toDouble()
            val a1 = a[r4 + 1].toDouble()
            val a2 = a[r4 + 2].toDouble()
            val a3 = a[r4 + 3].toDouble()
            for (c in 0 until 4) {
                out[r4 + c] = (
                    a0 * b[c] +
                        a1 * b[4 + c] +
                        a2 * b[8 + c] +
                        a3 * b[12 + c]
                    ).toFloat()
            }
        }
        return Mat4(out)
    }

    fun transformPoint(v: Vec3): Vec3 {
        val x = data[0].toDouble() * v.x + data[1].toDouble() * v.y + data[2].toDouble() * v.z + data[3].toDouble()
        val y = data[4].toDouble() * v.x + data[5].toDouble() * v.y + data[6].toDouble() * v.z + data[7].toDouble()
        val z = data[8].toDouble() * v.x + data[9].toDouble() * v.y + data[10].toDouble() * v.z + data[11].toDouble()
        val w = data[12].toDouble() * v.x + data[13].toDouble() * v.y + data[14].toDouble() * v.z + data[15].toDouble()
        return if (abs(w - 1.0) > 1e-12 && abs(w) > 1e-12) {
            Vec3((x / w).toFloat(), (y / w).toFloat(), (z / w).toFloat())
        } else {
            Vec3(x.toFloat(), y.toFloat(), z.toFloat())
        }
    }

    /**
     * Converts this row-major 4x4 matrix into a 16-element column-major FloatArray for OpenGL ES.
     */
    fun toColumnMajorFloatArray(): FloatArray {
        val out = FloatArray(16)
        for (r in 0 until 4) {
            for (c in 0 until 4) {
                out[c * 4 + r] = data[r * 4 + c]
            }
        }
        return out
    }

    fun transpose(): Mat4 = Mat4(toColumnMajorFloatArray())

    fun copy(): Mat4 = Mat4(data.copyOf())

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Mat4) return false
        return data.contentEquals(other.data)
    }

    override fun hashCode(): Int = data.contentHashCode()

    override fun toString(): String =
        "Mat4(${data.contentToString()})"

    companion object {
        fun identity(): Mat4 = Mat4(
            floatArrayOf(
                1f, 0f, 0f, 0f,
                0f, 1f, 0f, 0f,
                0f, 0f, 1f, 0f,
                0f, 0f, 0f, 1f
            )
        )

        fun zeros(): Mat4 = Mat4(FloatArray(16))

        /**
         * Builds a rigid 4x4 homogeneous transform [R | t; 0 | 1], matching lbs.transform_mat(R, t).
         */
        fun fromRt(r: Mat3, t: Vec3): Mat4 {
            val d = r.data
            return Mat4(
                floatArrayOf(
                    d[0], d[1], d[2], t.x,
                    d[3], d[4], d[5], t.y,
                    d[6], d[7], d[8], t.z,
                    0f, 0f, 0f, 1f
                )
            )
        }
    }
}

/**
 * Dense double-precision matrix multiplication for 2D arrays: (m x k) * (k x n) -> (m x n).
 */
fun matMul(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> {
    require(a.isNotEmpty() && b.isNotEmpty()) { "Matrices must be non-empty" }
    val m = a.size
    val k = a[0].size
    val bRows = b.size
    val n = b[0].size
    require(k == bRows) { "Incompatible dimensions for matMul: (${m}x$k) and (${bRows}x$n)" }

    val result = Array(m) { DoubleArray(n) }
    for (i in 0 until m) {
        val aRow = a[i]
        val resRow = result[i]
        for (p in 0 until k) {
            val aip = aRow[p]
            if (aip == 0.0) continue
            val bRow = b[p]
            for (j in 0 until n) {
                resRow[j] += aip * bRow[j]
            }
        }
    }
    return result
}

/**
 * Dense row-major flat DoubleArray matrix multiplication: (aRows x aCols) * (aCols x bCols) -> (aRows x bCols).
 */
fun matMul(
    a: DoubleArray,
    aRows: Int,
    aCols: Int,
    b: DoubleArray,
    bCols: Int
): DoubleArray {
    require(a.size == aRows * aCols) { "a.size (${a.size}) != aRows*aCols (${aRows * aCols})" }
    require(b.size == aCols * bCols) { "b.size (${b.size}) != aCols*bCols (${aCols * bCols})" }

    val out = DoubleArray(aRows * bCols)
    for (i in 0 until aRows) {
        val aRowOffset = i * aCols
        val outRowOffset = i * bCols
        for (p in 0 until aCols) {
            val aip = a[aRowOffset + p]
            if (aip == 0.0) continue
            val bRowOffset = p * bCols
            for (j in 0 until bCols) {
                out[outRowOffset + j] += aip * b[bRowOffset + j]
            }
        }
    }
    return out
}

/**
 * Transpose of a 2D double matrix: (m x n) -> (n x m).
 */
fun transpose(a: Array<DoubleArray>): Array<DoubleArray> {
    if (a.isEmpty()) return emptyArray()
    val m = a.size
    val n = a[0].size
    val out = Array(n) { DoubleArray(m) }
    for (i in 0 until m) {
        for (j in 0 until n) {
            out[j][i] = a[i][j]
        }
    }
    return out
}

/**
 * Transpose of a row-major flat DoubleArray matrix: (rows x cols) -> (cols x rows).
 */
fun transpose(a: DoubleArray, rows: Int, cols: Int): DoubleArray {
    require(a.size == rows * cols) { "a.size (${a.size}) != rows*cols (${rows * cols})" }
    val out = DoubleArray(rows * cols)
    for (r in 0 until rows) {
        val rCols = r * cols
        for (c in 0 until cols) {
            out[c * rows + r] = a[rCols + c]
        }
    }
    return out
}

/**
 * Solves the square linear system A * x = b using Gaussian elimination with partial pivoting.
 * Does not mutate inputs.
 */
fun solveLinearSystem(a: Array<DoubleArray>, b: DoubleArray): DoubleArray {
    val n = b.size
    require(a.size == n) { "Matrix A row count (${a.size}) must match b.size ($n)" }
    for (i in 0 until n) {
        require(a[i].size == n) { "Matrix A must be square (${n}x$n), row $i has size ${a[i].size}" }
    }
    if (n == 0) return DoubleArray(0)

    val mat = Array(n) { i -> a[i].copyOf() }
    val rhs = b.copyOf()

    for (col in 0 until n) {
        var pivotRow = col
        var maxAbs = abs(mat[col][col])
        for (row in col + 1 until n) {
            val v = abs(mat[row][col])
            if (v > maxAbs) {
                maxAbs = v
                pivotRow = row
            }
        }
        if (maxAbs < 1e-14) {
            throw ArithmeticException("Linear system is singular or nearly singular at column $col")
        }

        if (pivotRow != col) {
            val tmpRow = mat[col]
            mat[col] = mat[pivotRow]
            mat[pivotRow] = tmpRow
            val tmpRhs = rhs[col]
            rhs[col] = rhs[pivotRow]
            rhs[pivotRow] = tmpRhs
        }

        val pivot = mat[col][col]
        for (row in col + 1 until n) {
            val factor = mat[row][col] / pivot
            if (factor == 0.0) continue
            mat[row][col] = 0.0
            for (k in col + 1 until n) {
                mat[row][k] -= factor * mat[col][k]
            }
            rhs[row] -= factor * rhs[col]
        }
    }

    val x = DoubleArray(n)
    for (i in n - 1 downTo 0) {
        var sum = rhs[i]
        for (j in i + 1 until n) {
            sum -= mat[i][j] * x[j]
        }
        x[i] = sum / mat[i][i]
    }
    return x
}

/**
 * Solves the square linear system A * x = b where A is a row-major flat DoubleArray of size n*n.
 */
fun solveLinearSystem(a: DoubleArray, b: DoubleArray, n: Int): DoubleArray {
    require(a.size == n * n) { "a.size (${a.size}) != n*n (${n * n})" }
    require(b.size == n) { "b.size (${b.size}) != n ($n)" }
    val matrix = Array(n) { r -> DoubleArray(n) { c -> a[r * n + c] } }
    return solveLinearSystem(matrix, b)
}

/**
 * Convenience namespace mirroring the top-level dense matrix helper functions.
 */
object MatrixOps {
    fun matMul(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> =
        com.smitnk.easymocap.core.math.matMul(a, b)

    fun matMul(a: DoubleArray, aRows: Int, aCols: Int, b: DoubleArray, bCols: Int): DoubleArray =
        com.smitnk.easymocap.core.math.matMul(a, aRows, aCols, b, bCols)

    fun transpose(a: Array<DoubleArray>): Array<DoubleArray> =
        com.smitnk.easymocap.core.math.transpose(a)

    fun transpose(a: DoubleArray, rows: Int, cols: Int): DoubleArray =
        com.smitnk.easymocap.core.math.transpose(a, rows, cols)

    fun solveLinearSystem(a: Array<DoubleArray>, b: DoubleArray): DoubleArray =
        com.smitnk.easymocap.core.math.solveLinearSystem(a, b)

    fun solveLinearSystem(a: DoubleArray, b: DoubleArray, n: Int): DoubleArray =
        com.smitnk.easymocap.core.math.solveLinearSystem(a, b, n)
}
