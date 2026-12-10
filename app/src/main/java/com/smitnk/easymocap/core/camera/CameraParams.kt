package com.smitnk.easymocap.core.camera

import com.smitnk.easymocap.core.math.Mat3
import com.smitnk.easymocap.core.math.Vec2
import com.smitnk.easymocap.core.math.Vec3
import kotlin.math.tan

/**
 * Pin-hole + OpenCV Brown-Conrady camera parameters matching EasyMocap's
 * `intri.yml` / `extri.yml` conventions (`easymocap/mytools/camera_utils.py`).
 *
 * Projection convention:
 *   X_cam = R * X_world + T
 *   P = K * [R | T]   (3x4)
 *   C = -R^T * T      (camera center in world coordinates)
 */
data class CameraParams(
    val name: String,
    val K: Mat3,
    val dist: FloatArray,
    val R: Mat3,
    val T: Vec3,
    val width: Int = 1920,
    val height: Int = 1080
) {
    /**
     * Computes the 3x4 projection matrix `P = K * [R | T]` in double precision.
     */
    fun projectionMatrix3x4(): Array<DoubleArray> {
        val k = K.data
        val r = R.data
        val tx = T.x.toDouble()
        val ty = T.y.toDouble()
        val tz = T.z.toDouble()

        val p = Array(3) { DoubleArray(4) }
        for (row in 0 until 3) {
            val k0 = k[row * 3].toDouble()
            val k1 = k[row * 3 + 1].toDouble()
            val k2 = k[row * 3 + 2].toDouble()

            p[row][0] = k0 * r[0] + k1 * r[3] + k2 * r[6]
            p[row][1] = k0 * r[1] + k1 * r[4] + k2 * r[7]
            p[row][2] = k0 * r[2] + k1 * r[5] + k2 * r[8]
            p[row][3] = k0 * tx + k1 * ty + k2 * tz
        }
        return p
    }

    /**
     * Computes the camera optical center in world coordinates: `C = -R^T * T`.
     */
    fun cameraCenter(): Vec3 {
        val r = R.data
        val tx = T.x.toDouble()
        val ty = T.y.toDouble()
        val tz = T.z.toDouble()

        val cx = -(r[0] * tx + r[3] * ty + r[6] * tz)
        val cy = -(r[1] * tx + r[4] * ty + r[7] * tz)
        val cz = -(r[2] * tx + r[5] * ty + r[8] * tz)
        return Vec3(cx.toFloat(), cy.toFloat(), cz.toFloat())
    }

    /**
     * Returns `(fx, fy)` from the intrinsic matrix `K`.
     */
    fun focalLength(): Pair<Float, Float> = Pair(K.data[0], K.data[4])

    /**
     * Returns principal point `(cx, cy)` from the intrinsic matrix `K`.
     */
    fun principalPoint(): Vec2 = Vec2(K.data[2], K.data[5])

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CameraParams) return false
        return name == other.name &&
            K.data.contentEquals(other.K.data) &&
            dist.contentEquals(other.dist) &&
            R.data.contentEquals(other.R.data) &&
            T == other.T &&
            width == other.width &&
            height == other.height
    }

    override fun hashCode(): Int {
        var result = name.hashCode()
        result = 31 * result + K.data.contentHashCode()
        result = 31 * result + dist.contentHashCode()
        result = 31 * result + R.data.contentHashCode()
        result = 31 * result + T.hashCode()
        result = 31 * result + width
        result = 31 * result + height
        return result
    }

    companion object {
        /**
         * Creates a default monocular camera centered at the world origin with
         * identity rotation, zero distortion, and focal length derived from `fovDeg`
         * across the image width.
         */
        fun defaultMonocular(
            width: Int = 1080,
            height: Int = 1920,
            fovDeg: Float = 60f
        ): CameraParams {
            val halfFovRad = Math.toRadians(fovDeg.toDouble() * 0.5)
            val focal = ((width * 0.5) / tan(halfFovRad)).toFloat()
            val cx = width * 0.5f
            val cy = height * 0.5f

            val k = Mat3(
                floatArrayOf(
                    focal, 0f, cx,
                    0f, focal, cy,
                    0f, 0f, 1f
                )
            )
            val r = Mat3(
                floatArrayOf(
                    1f, 0f, 0f,
                    0f, 1f, 0f,
                    0f, 0f, 1f
                )
            )
            return CameraParams(
                name = "0",
                K = k,
                dist = FloatArray(5),
                R = r,
                T = Vec3(0f, 0f, 0f),
                width = width,
                height = height
            )
        }
    }
}
