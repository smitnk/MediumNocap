package com.smitnk.easymocap.core.math

import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Singular Value Decomposition result: A = U * diag(s) * Vt.
 *
 * - Singular values [s] are non-negative and sorted in descending order.
 * - For m >= n: [u] is (m x n), [s] has length n, [vt] is (n x n).
 * - For m < n:  [u] is (m x m), [s] has length m, [vt] is (n x n) with nullspace rows appended.
 */
data class SvdResult(
    val u: Array<DoubleArray>,
    val s: DoubleArray,
    val vt: Array<DoubleArray>
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SvdResult) return false
        if (!u.contentDeepEquals(other.u)) return false
        if (!s.contentEquals(other.s)) return false
        if (!vt.contentDeepEquals(other.vt)) return false
        return true
    }

    override fun hashCode(): Int {
        var result = u.contentDeepHashCode()
        result = 31 * result + s.contentHashCode()
        result = 31 * result + vt.contentDeepHashCode()
        return result
    }
}

/**
 * One-sided Jacobi SVD solver used for DLT triangulation (matching np.linalg.svd in triangulator.py)
 * and general dense least-squares / nullspace problems.
 */
object SvdSolver {

    private const val MAX_SWEEPS = 100
    private const val TOLERANCE = 1e-15

    /**
     * Computes the Singular Value Decomposition of dense matrix [a] (m x n).
     */
    fun svd(a: Array<DoubleArray>): SvdResult {
        require(a.isNotEmpty() && a[0].isNotEmpty()) { "Input matrix must be non-empty" }
        val m = a.size
        val n = a[0].size
        for (i in 1 until m) {
            require(a[i].size == n) { "Ragged matrix at row $i: expected $n columns, got ${a[i].size}" }
        }

        return if (m >= n) {
            svdTallOrSquare(a, m, n)
        } else {
            // Compute SVD of A^T (n x m, tall) -> A^T = U_t * diag(s) * Vt_t
            // Then A = (Vt_t)^T * diag(s) * (U_t)^T.
            val at = transpose(a)
            val resT = svdTallOrSquare(at, n, m)
            // U = (Vt_t)^T is (m x m)
            val u = transpose(resT.vt)
            // Expand U_t (n x m) to a full (n x n) orthonormal basis for V so Vt is (n x n)
            val vFull = completeOrthonormalColumns(resT.u, n, m)
            val vt = transpose(vFull)
            SvdResult(u = u, s = resT.s, vt = vt)
        }
    }

    /**
     * Solves the homogeneous linear system A * x = 0 in the least-squares sense (||x|| = 1),
     * returning the right singular vector corresponding to the smallest singular value
     * (the last row of Vt), matching EasyMocap's `u, s, v = np.linalg.svd(A); X = v[-1]`.
     */
    fun solveHomogeneous(a: Array<DoubleArray>): DoubleArray {
        val result = svd(a)
        return result.vt[result.vt.size - 1].copyOf()
    }

    private fun svdTallOrSquare(a: Array<DoubleArray>, m: Int, n: Int): SvdResult {
        // Working copy B = A (m x n) and V = I_n (n x n)
        val b = Array(m) { i -> a[i].copyOf() }
        val v = Array(n) { i -> DoubleArray(n).also { it[i] = 1.0 } }

        for (sweep in 0 until MAX_SWEEPS) {
            var converged = true
            for (p in 0 until n - 1) {
                for (q in p + 1 until n) {
                    var alpha = 0.0
                    var beta = 0.0
                    var gamma = 0.0
                    for (i in 0 until m) {
                        val bp = b[i][p]
                        val bq = b[i][q]
                        alpha += bp * bp
                        beta += bq * bq
                        gamma += bp * bq
                    }

                    val threshold = TOLERANCE * sqrt(alpha * beta)
                    if (abs(gamma) <= threshold) continue

                    converged = false
                    val zeta = (beta - alpha) / (2.0 * gamma)
                    val signZeta = if (zeta >= 0.0) 1.0 else -1.0
                    val t = signZeta / (abs(zeta) + sqrt(1.0 + zeta * zeta))
                    val c = 1.0 / sqrt(1.0 + t * t)
                    val s = c * t

                    // Rotate columns p and q of B
                    for (i in 0 until m) {
                        val bp = b[i][p]
                        val bq = b[i][q]
                        b[i][p] = c * bp - s * bq
                        b[i][q] = s * bp + c * bq
                    }

                    // Accumulate rotation into columns p and q of V
                    for (i in 0 until n) {
                        val vp = v[i][p]
                        val vq = v[i][q]
                        v[i][p] = c * vp - s * vq
                        v[i][q] = s * vp + c * vq
                    }
                }
            }
            if (converged) break
        }

        // Compute column norms of B as singular values
        val rawSigma = DoubleArray(n)
        for (j in 0 until n) {
            var sumSq = 0.0
            for (i in 0 until m) {
                val bij = b[i][j]
                sumSq += bij * bij
            }
            rawSigma[j] = sqrt(sumSq)
        }

        // Sort singular values in descending order
        val order = (0 until n).sortedByDescending { rawSigma[it] }

        val sSorted = DoubleArray(n)
        val u = Array(m) { DoubleArray(n) }
        val vt = Array(n) { DoubleArray(n) }
        val zeroCols = mutableListOf<Int>()

        for (k in 0 until n) {
            val origCol = order[k]
            val sigma = rawSigma[origCol]
            sSorted[k] = sigma

            // Row k of Vt is column origCol of V
            for (i in 0 until n) {
                vt[k][i] = v[i][origCol]
            }

            if (sigma > 1e-14) {
                val invSigma = 1.0 / sigma
                for (i in 0 until m) {
                    u[i][k] = b[i][origCol] * invSigma
                }
            } else {
                zeroCols.add(k)
            }
        }

        // Fill any rank-deficient columns of U with orthonormal basis vectors
        if (zeroCols.isNotEmpty()) {
            val validCount = n - zeroCols.size
            val completed = completeOrthonormalColumns(u, m, validCount)
            for (k in zeroCols) {
                for (i in 0 until m) {
                    u[i][k] = completed[i][k]
                }
            }
        }

        return SvdResult(u = u, s = sSorted, vt = vt)
    }

    /**
     * Given an (rows x filledCols) matrix with orthonormal columns in columns 0 until filledCols,
     * completes it to an (rows x targetCols) orthonormal matrix using Modified Gram-Schmidt.
     */
    private fun completeOrthonormalColumns(
        basis: Array<DoubleArray>,
        rows: Int,
        filledCols: Int
    ): Array<DoubleArray> {
        val targetCols = rows
        val out = Array(rows) { r ->
            DoubleArray(targetCols) { c ->
                if (c < filledCols && c < basis[r].size) basis[r][c] else 0.0
            }
        }

        var nextCol = filledCols
        var eIdx = 0
        while (nextCol < targetCols && eIdx < rows) {
            val candidate = DoubleArray(rows)
            candidate[eIdx] = 1.0
            eIdx++

            // Two passes of Modified Gram-Schmidt for numerical orthogonality
            repeat(2) {
                for (c in 0 until nextCol) {
                    var dot = 0.0
                    for (r in 0 until rows) dot += out[r][c] * candidate[r]
                    for (r in 0 until rows) candidate[r] -= dot * out[r][c]
                }
            }

            var normSq = 0.0
            for (r in 0 until rows) normSq += candidate[r] * candidate[r]
            val norm = sqrt(normSq)
            if (norm > 1e-7) {
                val invNorm = 1.0 / norm
                for (r in 0 until rows) out[r][nextCol] = candidate[r] * invNorm
                nextCol++
            }
        }

        return out
    }
}
