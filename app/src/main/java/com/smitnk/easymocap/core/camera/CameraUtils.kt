package com.smitnk.easymocap.core.camera

import com.smitnk.easymocap.core.math.Mat3
import com.smitnk.easymocap.core.math.Rodrigues
import com.smitnk.easymocap.core.math.Vec2
import com.smitnk.easymocap.core.math.Vec3
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Camera projection, Brown-Conrady distortion/undistortion, epipolar geometry,
 * mirror virtual camera math (`1v1p_mirror`), and EasyMocap OpenCV YAML I/O
 * ported from `easymocap/mytools/camera_utils.py` and `easymocap/dataset/mirror.py`.
 */
object CameraUtils {

    private const val EPS = 1e-12

    /**
     * Projects a 3D world point into 2D pixel coordinates using OpenCV pinhole +
     * Brown-Conrady radial/tangential distortion.
     */
    fun projectPoint(
        cam: CameraParams,
        worldPt: Vec3,
        applyDistortion: Boolean = true
    ): Vec2 {
        val r = cam.R.data
        val wx = worldPt.x.toDouble()
        val wy = worldPt.y.toDouble()
        val wz = worldPt.z.toDouble()

        val xc = r[0] * wx + r[1] * wy + r[2] * wz + cam.T.x
        val yc = r[3] * wx + r[4] * wy + r[5] * wz + cam.T.y
        val zc = r[6] * wx + r[7] * wy + r[8] * wz + cam.T.z

        val invZ = if (abs(zc) < EPS) 1.0 / EPS else 1.0 / zc
        val x = xc * invZ
        val y = yc * invZ

        val xd: Double
        val yd: Double
        if (applyDistortion && cam.dist.isNotEmpty()) {
            val k1 = cam.dist.getOrElse(0) { 0f }.toDouble()
            val k2 = cam.dist.getOrElse(1) { 0f }.toDouble()
            val p1 = cam.dist.getOrElse(2) { 0f }.toDouble()
            val p2 = cam.dist.getOrElse(3) { 0f }.toDouble()
            val k3 = cam.dist.getOrElse(4) { 0f }.toDouble()

            val r2 = x * x + y * y
            val r4 = r2 * r2
            val r6 = r4 * r2
            val radialNum = 1.0 + k1 * r2 + k2 * r4 + k3 * r6
            val radialDen = if (cam.dist.size >= 8) {
                val k4 = cam.dist[5].toDouble()
                val k5 = cam.dist[6].toDouble()
                val k6 = cam.dist[7].toDouble()
                1.0 + k4 * r2 + k5 * r4 + k6 * r6
            } else {
                1.0
            }
            val radial = if (abs(radialDen) < EPS) radialNum else radialNum / radialDen

            xd = x * radial + 2.0 * p1 * x * y + p2 * (r2 + 2.0 * x * x)
            yd = y * radial + p1 * (r2 + 2.0 * y * y) + 2.0 * p2 * x * y
        } else {
            xd = x
            yd = y
        }

        val k = cam.K.data
        val u = k[0] * xd + k[1] * yd + k[2]
        val v = k[4] * yd + k[5]
        return Vec2(u.toFloat(), v.toFloat())
    }

    /**
     * Projects a list of 3D world points into 2D pixel coordinates.
     */
    fun projectPoints(
        cam: CameraParams,
        worldPts: List<Vec3>,
        applyDistortion: Boolean = true
    ): List<Vec2> = worldPts.map { projectPoint(cam, it, applyDistortion) }

    /**
     * Undistorts a 2D pixel coordinate back into undistorted pixel space (`P = K`),
     * matching `Undistort.points` (`cv2.undistortPoints(..., P=K)`).
     */
    fun undistortPoint(
        cam: CameraParams,
        pixel: Vec2,
        iterations: Int = 5
    ): Vec2 {
        val k = cam.K.data
        val fx = k[0].toDouble()
        val skew = k[1].toDouble()
        val cx = k[2].toDouble()
        val fy = k[4].toDouble()
        val cy = k[5].toDouble()

        val y0 = (pixel.y.toDouble() - cy) / fy
        val x0 = (pixel.x.toDouble() - cx - skew * y0) / fx

        if (cam.dist.isEmpty() || cam.dist.all { it == 0f }) {
            return pixel
        }

        val k1 = cam.dist.getOrElse(0) { 0f }.toDouble()
        val k2 = cam.dist.getOrElse(1) { 0f }.toDouble()
        val p1 = cam.dist.getOrElse(2) { 0f }.toDouble()
        val p2 = cam.dist.getOrElse(3) { 0f }.toDouble()
        val k3 = cam.dist.getOrElse(4) { 0f }.toDouble()
        val hasRational = cam.dist.size >= 8
        val k4 = if (hasRational) cam.dist[5].toDouble() else 0.0
        val k5 = if (hasRational) cam.dist[6].toDouble() else 0.0
        val k6 = if (hasRational) cam.dist[7].toDouble() else 0.0

        var x = x0
        var y = y0
        val iters = iterations.coerceAtLeast(1)
        for (i in 0 until iters) {
            val r2 = x * x + y * y
            val r4 = r2 * r2
            val r6 = r4 * r2
            val radialNum = 1.0 + k1 * r2 + k2 * r4 + k3 * r6
            val radialDen = if (hasRational) 1.0 + k4 * r2 + k5 * r4 + k6 * r6 else 1.0
            val icdist = if (abs(radialNum) < EPS) 1.0 else radialDen / radialNum

            val deltaX = 2.0 * p1 * x * y + p2 * (r2 + 2.0 * x * x)
            val deltaY = p1 * (r2 + 2.0 * y * y) + 2.0 * p2 * x * y
            x = (x0 - deltaX) * icdist
            y = (y0 - deltaY) * icdist
        }

        val u = fx * x + skew * y + cx
        val v = fy * y + cy
        return Vec2(u.toFloat(), v.toFloat())
    }

    /**
     * Computes the 3x3 fundamental matrix `F` between `camA` and `camB` such that
     * `x_b^T * F * x_a == 0` for any 3D point projected to `x_a` in `camA` and `x_b` in `camB`.
     *
     * Derived from `F = K_b^{-T} * [t_ba]_x * R_ba * K_a^{-1}`, where
     * `R_ba = R_b * R_a^T` and `t_ba = T_b - R_ba * T_a`.
     */
    fun fundamentalMatrix(camA: CameraParams, camB: CameraParams): Array<DoubleArray> {
        val rA = toDouble3x3(camA.R)
        val rB = toDouble3x3(camB.R)
        val rAT = transpose3x3(rA)
        val rBA = mul3x3(rB, rAT)

        val tA = doubleArrayOf(camA.T.x.toDouble(), camA.T.y.toDouble(), camA.T.z.toDouble())
        val tB = doubleArrayOf(camB.T.x.toDouble(), camB.T.y.toDouble(), camB.T.z.toDouble())
        val rBAtA = mul3x3Vec(rBA, tA)
        val tBA = doubleArrayOf(
            tB[0] - rBAtA[0],
            tB[1] - rBAtA[1],
            tB[2] - rBAtA[2]
        )

        val skewT = arrayOf(
            doubleArrayOf(0.0, -tBA[2], tBA[1]),
            doubleArrayOf(tBA[2], 0.0, -tBA[0]),
            doubleArrayOf(-tBA[1], tBA[0], 0.0)
        )
        val essential = mul3x3(skewT, rBA)

        val invKA = invert3x3(toDouble3x3(camA.K))
        val invKB = invert3x3(toDouble3x3(camB.K))
        val invKBT = transpose3x3(invKB)

        return mul3x3(mul3x3(invKBT, essential), invKA)
    }

    /**
     * Computes the symmetric point-to-epipolar-line distance (in pixels) between
     * `ptA` in camera A and `ptB` in camera B using `x_b^T * fMat * x_a = 0`.
     */
    fun epipolarDistance(
        fMat: Array<DoubleArray>,
        ptA: Vec2,
        ptB: Vec2
    ): Double {
        val xa = doubleArrayOf(ptA.x.toDouble(), ptA.y.toDouble(), 1.0)
        val xb = doubleArrayOf(ptB.x.toDouble(), ptB.y.toDouble(), 1.0)

        // Epiline in B corresponding to ptA: l_b = F * x_a
        val lb = mul3x3Vec(fMat, xa)
        // Epiline in A corresponding to ptB: l_a = F^T * x_b
        val la = mul3x3Vec(transpose3x3(fMat), xb)

        val algebraic = abs(xb[0] * lb[0] + xb[1] * lb[1] + xb[2] * lb[2])
        val normB = hypot(lb[0], lb[1])
        val normA = hypot(la[0], la[1])

        val distB = if (normB > EPS) algebraic / normB else 0.0
        val distA = if (normA > EPS) algebraic / normA else 0.0
        return 0.5 * (distA + distB)
    }

    /**
     * Constructs the virtual mirrored camera for EasyMocap's `1v1p_mirror` pipeline.
     *
     * Mirror plane equation: `n^T * X + mirrorOffset = 0`, where `n` is the unit
     * mirror normal (`mirrorNormal / ||mirrorNormal||`).
     *
     * Reflection transform `M = [H | -2*d*n; 0 | 1]` with Householder matrix
     * `H = I - 2 * n * n^T`. The virtual projection matrix is `P_mirror = P * M`,
     * yielding `R_mirror = R * H` and `T_mirror = T - 2 * d * (R * n)`.
     */
    fun mirrorCamera(
        cam: CameraParams,
        mirrorNormal: Vec3,
        mirrorOffset: Float
    ): CameraParams {
        val nx0 = mirrorNormal.x.toDouble()
        val ny0 = mirrorNormal.y.toDouble()
        val nz0 = mirrorNormal.z.toDouble()
        val norm = sqrt(nx0 * nx0 + ny0 * ny0 + nz0 * nz0)
        require(norm > EPS) { "mirrorNormal must be non-zero" }

        val nx = nx0 / norm
        val ny = ny0 / norm
        val nz = nz0 / norm
        val d = mirrorOffset.toDouble()

        val h = arrayOf(
            doubleArrayOf(1.0 - 2.0 * nx * nx, -2.0 * nx * ny, -2.0 * nx * nz),
            doubleArrayOf(-2.0 * ny * nx, 1.0 - 2.0 * ny * ny, -2.0 * ny * nz),
            doubleArrayOf(-2.0 * nz * nx, -2.0 * nz * ny, 1.0 - 2.0 * nz * nz)
        )

        val r = toDouble3x3(cam.R)
        val rMirror = mul3x3(r, h)
        val rn = mul3x3Vec(r, doubleArrayOf(nx, ny, nz))

        val tMirror = Vec3(
            (cam.T.x.toDouble() - 2.0 * d * rn[0]).toFloat(),
            (cam.T.y.toDouble() - 2.0 * d * rn[1]).toFloat(),
            (cam.T.z.toDouble() - 2.0 * d * rn[2]).toFloat()
        )

        return cam.copy(
            name = "${cam.name}_mirror",
            R = fromDouble3x3(rMirror),
            T = tMirror
        )
    }

    /**
     * Serializes a list of cameras into EasyMocap's OpenCV FileStorage YAML pair
     * `(intri.yml, extri.yml)` matching `write_camera` in `camera_utils.py`.
     */
    fun serializeToEasyMocapYaml(cameras: List<CameraParams>): Pair<String, String> {
        val intri = StringBuilder()
        val extri = StringBuilder()

        intri.append("%YAML:1.0\r\n---\r\n")
        extri.append("%YAML:1.0\r\n---\r\n")

        val names = cameras.map { it.name.substringBefore('.') }
        appendYamlList(intri, "names", names)
        appendYamlList(extri, "names", names)

        for (i in cameras.indices) {
            val cam = cameras[i]
            val key = names[i]

            appendOpenCvMatrix(intri, "K_$key", 3, 3, cam.K.data.map { it.toDouble() })
            val distValues = if (cam.dist.isEmpty()) List(5) { 0.0 } else cam.dist.map { it.toDouble() }
            appendOpenCvMatrix(intri, "dist_$key", 1, distValues.size, distValues)
            intri.append("H_$key: ${cam.height}\r\n")
            intri.append("W_$key: ${cam.width}\r\n")

            val rvec = rotationMatrixToRodrigues(cam.R)
            appendOpenCvMatrix(extri, "R_$key", 3, 1, rvec.toList())
            appendOpenCvMatrix(extri, "Rot_$key", 3, 3, cam.R.data.map { it.toDouble() })
            appendOpenCvMatrix(
                extri,
                "T_$key",
                3,
                1,
                listOf(cam.T.x.toDouble(), cam.T.y.toDouble(), cam.T.z.toDouble())
            )
        }

        return Pair(intri.toString(), extri.toString())
    }

    /**
     * Parses EasyMocap's OpenCV FileStorage `intri.yml` and `extri.yml` strings
     * into a list of [CameraParams].
     */
    fun parseEasyMocapYaml(intriYaml: String, extriYaml: String): List<CameraParams> {
        val intriNodes = parseOpenCvYaml(intriYaml)
        val extriNodes = parseOpenCvYaml(extriYaml)

        val names = (intriNodes["names"] as? YamlNode.StrList)?.values
            ?: (extriNodes["names"] as? YamlNode.StrList)?.values
            ?: emptyList()

        return names.map { name ->
            val kMat = (intriNodes["K_$name"] as? YamlNode.Matrix)
                ?: throw IllegalArgumentException("Missing K_$name in intri.yml")
            require(kMat.data.size >= 9) { "Invalid K_$name matrix size: ${kMat.data.size}" }
            val k = Mat3(FloatArray(9) { kMat.data[it].toFloat() })

            val distMat = (intriNodes["dist_$name"] as? YamlNode.Matrix)
                ?: (intriNodes["D_$name"] as? YamlNode.Matrix)
            val dist = if (distMat != null && distMat.data.isNotEmpty()) {
                FloatArray(distMat.data.size) { distMat.data[it].toFloat() }
            } else {
                FloatArray(5)
            }

            val height = (intriNodes["H_$name"] as? YamlNode.Scalar)?.value?.toDoubleOrNull()?.toInt()
                ?.takeIf { it > 0 } ?: 1080
            val width = (intriNodes["W_$name"] as? YamlNode.Scalar)?.value?.toDoubleOrNull()?.toInt()
                ?.takeIf { it > 0 } ?: 1920

            val rvecMat = extriNodes["R_$name"] as? YamlNode.Matrix
            val rotMat = extriNodes["Rot_$name"] as? YamlNode.Matrix
            val r: Mat3 = when {
                rvecMat != null && rvecMat.data.size >= 3 -> {
                    Rodrigues.rodrigues(
                        Vec3(
                            rvecMat.data[0].toFloat(),
                            rvecMat.data[1].toFloat(),
                            rvecMat.data[2].toFloat()
                        )
                    )
                }
                rotMat != null && rotMat.data.size >= 9 -> {
                    Mat3(FloatArray(9) { rotMat.data[it].toFloat() })
                }
                else -> throw IllegalArgumentException("Missing R_$name / Rot_$name in extri.yml")
            }

            val tMat = (extriNodes["T_$name"] as? YamlNode.Matrix)
                ?: throw IllegalArgumentException("Missing T_$name in extri.yml")
            require(tMat.data.size >= 3) { "Invalid T_$name vector size: ${tMat.data.size}" }
            val t = Vec3(tMat.data[0].toFloat(), tMat.data[1].toFloat(), tMat.data[2].toFloat())

            CameraParams(
                name = name,
                K = k,
                dist = dist,
                R = r,
                T = t,
                width = width,
                height = height
            )
        }
    }

    // ---- Internal linear algebra helpers ----

    private fun toDouble3x3(m: Mat3): Array<DoubleArray> {
        val d = m.data
        return arrayOf(
            doubleArrayOf(d[0].toDouble(), d[1].toDouble(), d[2].toDouble()),
            doubleArrayOf(d[3].toDouble(), d[4].toDouble(), d[5].toDouble()),
            doubleArrayOf(d[6].toDouble(), d[7].toDouble(), d[8].toDouble())
        )
    }

    private fun fromDouble3x3(m: Array<DoubleArray>): Mat3 = Mat3(
        floatArrayOf(
            m[0][0].toFloat(), m[0][1].toFloat(), m[0][2].toFloat(),
            m[1][0].toFloat(), m[1][1].toFloat(), m[1][2].toFloat(),
            m[2][0].toFloat(), m[2][1].toFloat(), m[2][2].toFloat()
        )
    )

    private fun transpose3x3(m: Array<DoubleArray>): Array<DoubleArray> = arrayOf(
        doubleArrayOf(m[0][0], m[1][0], m[2][0]),
        doubleArrayOf(m[0][1], m[1][1], m[2][1]),
        doubleArrayOf(m[0][2], m[1][2], m[2][2])
    )

    private fun mul3x3(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> {
        val out = Array(3) { DoubleArray(3) }
        for (i in 0 until 3) {
            for (j in 0 until 3) {
                out[i][j] = a[i][0] * b[0][j] + a[i][1] * b[1][j] + a[i][2] * b[2][j]
            }
        }
        return out
    }

    private fun mul3x3Vec(a: Array<DoubleArray>, v: DoubleArray): DoubleArray = doubleArrayOf(
        a[0][0] * v[0] + a[0][1] * v[1] + a[0][2] * v[2],
        a[1][0] * v[0] + a[1][1] * v[1] + a[1][2] * v[2],
        a[2][0] * v[0] + a[2][1] * v[1] + a[2][2] * v[2]
    )

    private fun invert3x3(m: Array<DoubleArray>): Array<DoubleArray> {
        val c00 = m[1][1] * m[2][2] - m[1][2] * m[2][1]
        val c01 = -(m[1][0] * m[2][2] - m[1][2] * m[2][0])
        val c02 = m[1][0] * m[2][1] - m[1][1] * m[2][0]

        val c10 = -(m[0][1] * m[2][2] - m[0][2] * m[2][1])
        val c11 = m[0][0] * m[2][2] - m[0][2] * m[2][0]
        val c12 = -(m[0][0] * m[2][1] - m[0][1] * m[2][0])

        val c20 = m[0][1] * m[1][2] - m[0][2] * m[1][1]
        val c21 = -(m[0][0] * m[1][2] - m[0][2] * m[1][0])
        val c22 = m[0][0] * m[1][1] - m[0][1] * m[1][0]

        val det = m[0][0] * c00 + m[0][1] * c01 + m[0][2] * c02
        require(abs(det) > EPS) { "Singular 3x3 matrix cannot be inverted" }
        val invDet = 1.0 / det

        return arrayOf(
            doubleArrayOf(c00 * invDet, c10 * invDet, c20 * invDet),
            doubleArrayOf(c01 * invDet, c11 * invDet, c21 * invDet),
            doubleArrayOf(c02 * invDet, c12 * invDet, c22 * invDet)
        )
    }

    /**
     * Converts a 3x3 rotation matrix `R` into a 3-element Rodrigues axis-angle vector.
     */
    private fun rotationMatrixToRodrigues(rMat: Mat3): DoubleArray {
        val r = rMat.data
        val r00 = r[0].toDouble(); val r01 = r[1].toDouble(); val r02 = r[2].toDouble()
        val r10 = r[3].toDouble(); val r11 = r[4].toDouble(); val r12 = r[5].toDouble()
        val r20 = r[6].toDouble(); val r21 = r[7].toDouble(); val r22 = r[8].toDouble()

        val trace = r00 + r11 + r22
        val cosTheta = ((trace - 1.0) * 0.5).coerceIn(-1.0, 1.0)
        val theta = acos(cosTheta)

        if (theta < 1e-7) {
            return doubleArrayOf(
                0.5 * (r21 - r12),
                0.5 * (r02 - r20),
                0.5 * (r10 - r01)
            )
        }

        if (PI - theta < 1e-5) {
            val xx = ((r00 + 1.0) * 0.5).coerceAtLeast(0.0)
            val yy = ((r11 + 1.0) * 0.5).coerceAtLeast(0.0)
            val zz = ((r22 + 1.0) * 0.5).coerceAtLeast(0.0)
            var x = sqrt(xx)
            var y = sqrt(yy)
            var z = sqrt(zz)
            if (x >= y && x >= z) {
                if (r01 + r10 < 0.0) y = -y
                if (r02 + r20 < 0.0) z = -z
            } else if (y >= x && y >= z) {
                if (r01 + r10 < 0.0) x = -x
                if (r12 + r21 < 0.0) z = -z
            } else {
                if (r02 + r20 < 0.0) x = -x
                if (r12 + r21 < 0.0) y = -y
            }
            val len = sqrt(x * x + y * y + z * z)
            val scale = if (len > EPS) theta / len else 0.0
            return doubleArrayOf(x * scale, y * scale, z * scale)
        }

        val scale = theta / (2.0 * sin(theta))
        return doubleArrayOf(
            (r21 - r12) * scale,
            (r02 - r20) * scale,
            (r10 - r01) * scale
        )
    }

    // ---- OpenCV FileStorage YAML serialization & parsing ----

    private fun appendYamlList(sb: StringBuilder, key: String, values: List<String>) {
        sb.append("$key:\r\n")
        for (v in values) {
            sb.append("  - \"$v\"\r\n")
        }
    }

    private fun appendOpenCvMatrix(
        sb: StringBuilder,
        key: String,
        rows: Int,
        cols: Int,
        values: List<Double>
    ) {
        sb.append("$key: !!opencv-matrix\r\n")
        sb.append("  rows: $rows\r\n")
        sb.append("  cols: $cols\r\n")
        sb.append("  dt: d\r\n")
        sb.append("  data: [")
        for (i in values.indices) {
            if (i > 0) sb.append(", ")
            sb.append(String.format(Locale.US, "%.6f", values[i]))
        }
        sb.append("]\r\n")
    }

    private sealed class YamlNode {
        data class Scalar(val value: String) : YamlNode()
        data class StrList(val values: List<String>) : YamlNode()
        data class Matrix(val rows: Int, val cols: Int, val data: DoubleArray) : YamlNode()
    }

    private fun parseOpenCvYaml(yaml: String): Map<String, YamlNode> {
        val result = LinkedHashMap<String, YamlNode>()
        val lines = yaml.replace("\r\n", "\n").replace("\r", "\n").split("\n")
        var idx = 0

        while (idx < lines.size) {
            val raw = lines[idx]
            val trimmed = raw.trim()
            if (trimmed.isEmpty() || trimmed.startsWith("%") || trimmed == "---" || trimmed.startsWith("#")) {
                idx++
                continue
            }

            // Top-level key (no leading indentation)
            val colonIdx = raw.indexOf(':')
            if (colonIdx <= 0 || raw[0].isWhitespace()) {
                idx++
                continue
            }

            val key = raw.substring(0, colonIdx).trim()
            val rest = raw.substring(colonIdx + 1).trim()
            idx++

            when {
                rest.startsWith("!!opencv-matrix") -> {
                    var rows = 0
                    var cols = 0
                    val dataValues = ArrayList<Double>()

                    while (idx < lines.size) {
                        val subRaw = lines[idx]
                        val subTrim = subRaw.trim()
                        if (subTrim.isEmpty() || subTrim.startsWith("#")) {
                            idx++
                            continue
                        }
                        if (!subRaw[0].isWhitespace()) {
                            break
                        }
                        when {
                            subTrim.startsWith("rows:") -> {
                                rows = subTrim.substringAfter("rows:").trim().toIntOrNull() ?: 0
                                idx++
                            }
                            subTrim.startsWith("cols:") -> {
                                cols = subTrim.substringAfter("cols:").trim().toIntOrNull() ?: 0
                                idx++
                            }
                            subTrim.startsWith("data:") -> {
                                val buf = StringBuilder(subTrim.substringAfter("data:").trim())
                                idx++
                                while (!buf.contains("]") && idx < lines.size) {
                                    buf.append(' ').append(lines[idx].trim())
                                    idx++
                                }
                                val inner = buf.toString()
                                    .substringAfter("[", "")
                                    .substringBefore("]", "")
                                if (inner.isNotBlank()) {
                                    for (tok in inner.split(",")) {
                                        val v = tok.trim().toDoubleOrNull()
                                        if (v != null) dataValues.add(v)
                                    }
                                }
                            }
                            else -> idx++
                        }
                    }
                    result[key] = YamlNode.Matrix(rows, cols, dataValues.toDoubleArray())
                }

                rest.startsWith("[") -> {
                    val buf = StringBuilder(rest)
                    while (!buf.contains("]") && idx < lines.size) {
                        buf.append(' ').append(lines[idx].trim())
                        idx++
                    }
                    val inner = buf.toString().substringAfter("[").substringBefore("]")
                    val items = inner.split(",")
                        .map { unquote(it.trim()) }
                        .filter { it.isNotEmpty() && it != "none" }
                    result[key] = YamlNode.StrList(items)
                }

                rest.isEmpty() -> {
                    val items = ArrayList<String>()
                    while (idx < lines.size) {
                        val subRaw = lines[idx]
                        val subTrim = subRaw.trim()
                        if (subTrim.isEmpty() || subTrim.startsWith("#")) {
                            idx++
                            continue
                        }
                        if (!subRaw[0].isWhitespace() && !subTrim.startsWith("-")) {
                            break
                        }
                        if (subTrim.startsWith("-")) {
                            val item = unquote(subTrim.removePrefix("-").trim())
                            if (item.isNotEmpty() && item != "none") {
                                items.add(item)
                            }
                            idx++
                        } else {
                            break
                        }
                    }
                    result[key] = YamlNode.StrList(items)
                }

                else -> {
                    result[key] = YamlNode.Scalar(unquote(rest))
                }
            }
        }
        return result
    }

    private fun unquote(s: String): String {
        if (s.length >= 2 && ((s.startsWith("\"") && s.endsWith("\"")) || (s.startsWith("'") && s.endsWith("'")))) {
            return s.substring(1, s.length - 1)
        }
        return s
    }
}
