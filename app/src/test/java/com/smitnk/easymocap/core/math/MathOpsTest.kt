package com.smitnk.easymocap.core.math

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class MathOpsTest {

    private val epsF = 1e-5f
    private val epsD = 1e-9

    @Test
    fun testVec2Operations() {
        val a = Vec2(3f, 4f)
        val b = Vec2(1f, -2f)
        assertEquals(Vec2(4f, 2f), a + b)
        assertEquals(Vec2(2f, 6f), a - b)
        assertEquals(Vec2(6f, 8f), a * 2f)
        assertEquals(Vec2(1.5f, 2f), a / 2f)
        assertEquals(-5f, a.dot(b), epsF)
        assertEquals(5f, a.norm(), epsF)
        assertEquals(1f, a.normalized().norm(), epsF)
    }

    @Test
    fun testVec3Operations() {
        val a = Vec3(1f, 2f, 3f)
        val b = Vec3(4f, -5f, 6f)

        assertEquals(Vec3(5f, -3f, 9f), a + b)
        assertEquals(Vec3(-3f, 7f, -3f), a - b)
        assertEquals(Vec3(2f, 4f, 6f), a * 2f)
        assertEquals(Vec3(2f, 4f, 6f), 2f * a)
        assertEquals(Vec3(0.5f, 1f, 1.5f), a / 2f)
        assertEquals(12f, a.dot(b), epsF)

        val cross = a.cross(b)
        assertEquals(27f, cross.x, epsF)
        assertEquals(6f, cross.y, epsF)
        assertEquals(-13f, cross.z, epsF)
        assertEquals(0f, cross.dot(a), epsF)
        assertEquals(0f, cross.dot(b), epsF)

        val norm = Vec3(3f, 4f, 12f).norm()
        assertEquals(13f, norm, epsF)

        val unit = Vec3(3f, 4f, 12f).normalized()
        assertEquals(1f, unit.norm(), epsF)
        assertEquals(3f / 13f, unit.x, epsF)
        assertEquals(Vec3.ZERO, Vec3.ZERO.normalized())
    }

    @Test
    fun testMat3MultiplyDeterminantAndInverse() {
        val m = Mat3.of(
            3f, 0f, 2f,
            2f, 0f, -2f,
            0f, 1f, 1f
        )
        assertEquals(10f, m.det(), epsF)

        val inv = m.inverse()
        val prod = m * inv
        val id = Mat3.identity()
        for (r in 0 until 3) {
            for (c in 0 until 3) {
                assertEquals(id[r, c], prod[r, c], epsF)
            }
        }

        val v = Vec3(1f, -2f, 3f)
        val mv = m * v
        val recovered = inv * mv
        assertEquals(v.x, recovered.x, epsF)
        assertEquals(v.y, recovered.y, epsF)
        assertEquals(v.z, recovered.z, epsF)

        val mt = m.transpose()
        assertEquals(m[1, 2], mt[2, 1], epsF)
        assertEquals(m[0, 2], mt[2, 0], epsF)
    }

    @Test(expected = ArithmeticException::class)
    fun testMat3SingularInverseThrows() {
        val singular = Mat3.of(
            1f, 2f, 3f,
            2f, 4f, 6f,
            0f, 1f, 1f
        )
        singular.inverse()
    }

    @Test
    fun testMat4FromRtTransformAndOpenGlColumnMajor() {
        val r = Rodrigues.rodrigues(Vec3(0f, 0f, (PI / 2.0).toFloat()))
        val t = Vec3(10f, 20f, 30f)
        val mat4 = Mat4.fromRt(r, t)

        // Transform point (1, 0, 0): rotated 90 deg around Z -> (0, 1, 0), then + (10, 20, 30)
        val p = mat4.transformPoint(Vec3(1f, 0f, 0f))
        assertEquals(10f, p.x, epsF)
        assertEquals(21f, p.y, epsF)
        assertEquals(30f, p.z, epsF)

        // OpenGL ES column-major layout: translation occupies indices 12, 13, 14
        val gl = mat4.toColumnMajorFloatArray()
        assertEquals(16, gl.size)
        assertEquals(10f, gl[12], epsF)
        assertEquals(20f, gl[13], epsF)
        assertEquals(30f, gl[14], epsF)
        assertEquals(1f, gl[15], epsF)
        // Row 1, Col 0 -> column-major index 0*4 + 1 = 1 (sin(90) = 1)
        assertEquals(mat4[1, 0], gl[1], epsF)
        // Row 0, Col 1 -> column-major index 1*4 + 0 = 4 (-sin(90) = -1)
        assertEquals(mat4[0, 1], gl[4], epsF)

        // Composition with identity
        val composed = mat4 * Mat4.identity()
        assertArrayEquals(mat4.data, composed.data, epsF)
    }

    @Test
    fun testDenseDoubleHelpers() {
        val a = arrayOf(
            doubleArrayOf(1.0, 2.0, 3.0),
            doubleArrayOf(4.0, 5.0, 6.0)
        )
        val at = transpose(a)
        assertEquals(3, at.size)
        assertEquals(2, at[0].size)
        assertEquals(4.0, at[0][1], epsD)
        assertEquals(3.0, at[2][0], epsD)

        val prod = matMul(a, at)
        assertEquals(2, prod.size)
        assertEquals(2, prod[0].size)
        assertEquals(14.0, prod[0][0], epsD)
        assertEquals(32.0, prod[0][1], epsD)
        assertEquals(32.0, prod[1][0], epsD)
        assertEquals(77.0, prod[1][1], epsD)

        // Linear system:
        //  2x +  y -  z =  8
        // -3x -  y + 2z = -11
        // -2x +  y + 2z = -3
        // Solution: x = 2, y = 3, z = -1
        val sys = arrayOf(
            doubleArrayOf(2.0, 1.0, -1.0),
            doubleArrayOf(-3.0, -1.0, 2.0),
            doubleArrayOf(-2.0, 1.0, 2.0)
        )
        val rhs = doubleArrayOf(8.0, -11.0, -3.0)
        val sol = solveLinearSystem(sys, rhs)
        assertEquals(2.0, sol[0], epsD)
        assertEquals(3.0, sol[1], epsD)
        assertEquals(-1.0, sol[2], epsD)
    }

    @Test
    fun testRodriguesZeroRotation() {
        val r = Rodrigues.rodrigues(Vec3.ZERO)
        val id = Mat3.identity()
        for (i in 0 until 9) {
            assertEquals(id.data[i], r.data[i], epsF)
        }
        val back = Rodrigues.rotationMatrixToVec(r)
        assertEquals(0f, back.norm(), epsF)
    }

    @Test
    fun testRodrigues90DegAndArbitraryAxisRoundTrip() {
        val testVectors = listOf(
            Vec3((PI / 2.0).toFloat(), 0f, 0f),
            Vec3(0f, (PI / 2.0).toFloat(), 0f),
            Vec3(0f, 0f, (PI / 2.0).toFloat()),
            Vec3(0.3f, -0.7f, 1.1f),
            Vec3(-1.2f, 0.8f, -0.4f),
            Vec3(1e-5f, -2e-5f, 1.5e-5f)
        )

        for (vec in testVectors) {
            val r = Rodrigues.rodrigues(vec)
            // Verify orthogonality: R^T * R == I and det(R) == +1
            val rtr = r.transpose() * r
            val id = Mat3.identity()
            for (i in 0 until 9) {
                assertEquals(id.data[i], rtr.data[i], 1e-4f)
            }
            assertEquals(1f, r.det(), 1e-4f)

            val recovered = Rodrigues.rotationMatrixToVec(r)
            assertEquals(vec.x, recovered.x, 1e-4f)
            assertEquals(vec.y, recovered.y, 1e-4f)
            assertEquals(vec.z, recovered.z, 1e-4f)
        }
    }

    @Test
    fun testRodriguesPiSingularityRoundTrip() {
        val axis = Vec3(1f, 2f, -2f).normalized()
        val vec = axis * PI.toFloat()
        val r = Rodrigues.rodrigues(vec)
        val recovered = Rodrigues.rotationMatrixToVec(r)
        val rRecovered = Rodrigues.rodrigues(recovered)

        // At theta = pi, +axis*pi and -axis*pi represent the exact same rotation matrix
        for (i in 0 until 9) {
            assertEquals(r.data[i], rRecovered.data[i], 1e-4f)
        }
        assertEquals(PI.toFloat(), recovered.norm(), 1e-4f)
    }

    @Test
    fun testSvdReconstructionAndOrthogonality() {
        val a = arrayOf(
            doubleArrayOf(3.0, 1.0, 1.0),
            doubleArrayOf(-1.0, 3.0, 1.0),
            doubleArrayOf(2.0, -2.0, 4.0),
            doubleArrayOf(0.5, 1.5, -1.0)
        )
        val svd = SvdSolver.svd(a)
        assertEquals(4, svd.u.size)
        assertEquals(3, svd.u[0].size)
        assertEquals(3, svd.s.size)
        assertEquals(3, svd.vt.size)
        assertEquals(3, svd.vt[0].size)

        // Singular values descending and non-negative
        assertTrue(svd.s[0] >= svd.s[1] && svd.s[1] >= svd.s[2] && svd.s[2] >= 0.0)

        // Reconstruct U * diag(s) * Vt == A
        val sMat = Array(3) { i -> DoubleArray(3) { j -> if (i == j) svd.s[i] else 0.0 } }
        val recon = matMul(matMul(svd.u, sMat), svd.vt)
        for (i in a.indices) {
            for (j in a[0].indices) {
                assertEquals(a[i][j], recon[i][j], 1e-8)
            }
        }
    }

    @Test
    fun testSvdSolveHomogeneousDltTriangulation() {
        // Known 3D ground-truth point X = (0.4, -0.3, 2.5, 1.0)
        val xTrue = doubleArrayOf(0.4, -0.3, 2.5, 1.0)

        // Two pinhole cameras with K = [800, 0, 320; 0, 800, 240; 0, 0, 1]
        // Cam 0: R = I, t = (0, 0, 0)
        val p0 = arrayOf(
            doubleArrayOf(800.0, 0.0, 320.0, 0.0),
            doubleArrayOf(0.0, 800.0, 240.0, 0.0),
            doubleArrayOf(0.0, 0.0, 1.0, 0.0)
        )
        // Cam 1: rotated around Y by -20 deg, translated by (+1.0, 0.1, 0.2)
        val angle = -20.0 * PI / 180.0
        val ca = cos(angle)
        val sa = sin(angle)
        val k = arrayOf(
            doubleArrayOf(800.0, 0.0, 320.0),
            doubleArrayOf(0.0, 800.0, 240.0),
            doubleArrayOf(0.0, 0.0, 1.0)
        )
        val rt1 = arrayOf(
            doubleArrayOf(ca, 0.0, sa, 1.0),
            doubleArrayOf(0.0, 1.0, 0.0, 0.1),
            doubleArrayOf(-sa, 0.0, ca, 0.2)
        )
        val p1 = matMul(k, rt1)

        fun project(p: Array<DoubleArray>, x: DoubleArray): Pair<Double, Double> {
            val u = p[0][0] * x[0] + p[0][1] * x[1] + p[0][2] * x[2] + p[0][3] * x[3]
            val v = p[1][0] * x[0] + p[1][1] * x[1] + p[1][2] * x[2] + p[1][3] * x[3]
            val w = p[2][0] * x[0] + p[2][1] * x[1] + p[2][2] * x[2] + p[2][3] * x[3]
            return Pair(u / w, v / w)
        }

        val (u0, v0) = project(p0, xTrue)
        val (u1, v1) = project(p1, xTrue)

        // Build rank-3 (4x4) DLT matrix A matching EasyMocap triangulator.batch_triangulate:
        // Au = u * P[2] - P[0], Av = v * P[2] - P[1]
        val dltA = arrayOf(
            DoubleArray(4) { j -> u0 * p0[2][j] - p0[0][j] },
            DoubleArray(4) { j -> v0 * p0[2][j] - p0[1][j] },
            DoubleArray(4) { j -> u1 * p1[2][j] - p1[0][j] },
            DoubleArray(4) { j -> v1 * p1[2][j] - p1[1][j] }
        )

        val xHomog = SvdSolver.solveHomogeneous(dltA)
        assertEquals(4, xHomog.size)

        // Normalize homogeneous coordinate (matching X = X / X[3] in triangulator.py)
        val xEst = xHomog[0] / xHomog[3]
        val yEst = xHomog[1] / xHomog[3]
        val zEst = xHomog[2] / xHomog[3]

        assertEquals(xTrue[0], xEst, 1e-7)
        assertEquals(xTrue[1], yEst, 1e-7)
        assertEquals(xTrue[2], zEst, 1e-7)

        // Verify residual ||A * xHomog|| is near zero and ||xHomog|| == 1
        var normSq = 0.0
        for (v in xHomog) normSq += v * v
        assertEquals(1.0, sqrt(normSq), 1e-12)

        for (row in dltA) {
            var res = 0.0
            for (j in 0 until 4) res += row[j] * xHomog[j]
            assertTrue("Expected zero DLT residual, got $res", abs(res) < 1e-7)
        }
    }
}
