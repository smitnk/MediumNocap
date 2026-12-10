package com.smitnk.easymocap.core.math

import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Exact Rodrigues axis-angle <-> 3x3 rotation matrix conversions,
 * matching OpenCV's cv2.Rodrigues (used in camera_utils.py) and SMPL lbs.batch_rodrigues.
 */
object Rodrigues {

    /**
     * Converts an axis-angle rotation vector [rotVec] (direction = axis, magnitude = angle in radians)
     * into a 3x3 rotation matrix:
     * R = I + sin(theta) * K + (1 - cos(theta)) * K^2
     */
    fun rodrigues(rotVec: Vec3): Mat3 {
        val rx = rotVec.x.toDouble()
        val ry = rotVec.y.toDouble()
        val rz = rotVec.z.toDouble()
        val thetaSq = rx * rx + ry * ry + rz * rz

        if (thetaSq < 1e-16) {
            // Second-order Taylor expansion around theta = 0:
            // sin(theta)/theta ~= 1 - theta^2/6, (1 - cos(theta))/theta^2 ~= 1/2 - theta^2/24
            val a = 1.0 - thetaSq / 6.0
            val b = 0.5 - thetaSq / 24.0
            val xx = rx * rx
            val yy = ry * ry
            val zz = rz * rz
            val xy = rx * ry
            val xz = rx * rz
            val yz = ry * rz
            return Mat3(
                floatArrayOf(
                    (1.0 - b * (yy + zz)).toFloat(), (b * xy - a * rz).toFloat(), (b * xz + a * ry).toFloat(),
                    (b * xy + a * rz).toFloat(), (1.0 - b * (xx + zz)).toFloat(), (b * yz - a * rx).toFloat(),
                    (b * xz - a * ry).toFloat(), (b * yz + a * rx).toFloat(), (1.0 - b * (xx + yy)).toFloat()
                )
            )
        }

        val theta = sqrt(thetaSq)
        val invTheta = 1.0 / theta
        val kx = rx * invTheta
        val ky = ry * invTheta
        val kz = rz * invTheta

        val c = cos(theta)
        val s = sin(theta)
        val oneMinusC = 1.0 - c

        // K = [0, -kz, ky; kz, 0, -kx; -ky, kx, 0]
        // K^2 = [-(ky^2+kz^2), kx*ky, kx*kz; kx*ky, -(kx^2+kz^2), ky*kz; kx*kz, ky*kz, -(kx^2+ky^2)]
        val r00 = c + oneMinusC * kx * kx
        val r01 = oneMinusC * kx * ky - s * kz
        val r02 = oneMinusC * kx * kz + s * ky

        val r10 = oneMinusC * ky * kx + s * kz
        val r11 = c + oneMinusC * ky * ky
        val r12 = oneMinusC * ky * kz - s * kx

        val r20 = oneMinusC * kz * kx - s * ky
        val r21 = oneMinusC * kz * ky + s * kx
        val r22 = c + oneMinusC * kz * kz

        return Mat3(
            floatArrayOf(
                r00.toFloat(), r01.toFloat(), r02.toFloat(),
                r10.toFloat(), r11.toFloat(), r12.toFloat(),
                r20.toFloat(), r21.toFloat(), r22.toFloat()
            )
        )
    }

    /**
     * Converts a 3x3 rotation matrix [rotMat] back into an axis-angle rotation vector
     * with angle in [0, pi], matching cv2.Rodrigues inverse.
     */
    fun rotationMatrixToVec(rotMat: Mat3): Vec3 {
        val r00 = rotMat[0, 0].toDouble()
        val r01 = rotMat[0, 1].toDouble()
        val r02 = rotMat[0, 2].toDouble()
        val r10 = rotMat[1, 0].toDouble()
        val r11 = rotMat[1, 1].toDouble()
        val r12 = rotMat[1, 2].toDouble()
        val r20 = rotMat[2, 0].toDouble()
        val r21 = rotMat[2, 1].toDouble()
        val r22 = rotMat[2, 2].toDouble()

        val rx = r21 - r12
        val ry = r02 - r20
        val rz = r10 - r01

        val s = 0.5 * sqrt(rx * rx + ry * ry + rz * rz)
        val c = ((r00 + r11 + r22 - 1.0) * 0.5).coerceIn(-1.0, 1.0)
        val theta = atan2(s, c)

        // Near-zero rotation: use first-order skew-symmetric approximation
        if (theta < 1e-7) {
            if (s < 1e-12) return Vec3.ZERO
            val scale = 0.5 * (1.0 + (theta * theta) / 6.0)
            return Vec3(
                (rx * scale).toFloat(),
                (ry * scale).toFloat(),
                (rz * scale).toFloat()
            )
        }

        // Well-conditioned general case (away from theta = pi)
        if (s > 1e-5) {
            val scale = theta / (2.0 * s)
            return Vec3(
                (rx * scale).toFloat(),
                (ry * scale).toFloat(),
                (rz * scale).toFloat()
            )
        }

        // Singularity near theta = pi (sin(theta) ~= 0, cos(theta) ~= -1):
        // Extract unit axis from symmetric matrix (R + I) = 2 * k * k^T
        var kx: Double
        var ky: Double
        var kz: Double
        if (r00 >= r11 && r00 >= r22) {
            kx = sqrt(max(0.0, (r00 + 1.0) * 0.5))
            if (kx > 1e-12) {
                ky = (r01 + r10) / (4.0 * kx)
                kz = (r02 + r20) / (4.0 * kx)
            } else {
                kx = 1.0; ky = 0.0; kz = 0.0
            }
        } else if (r11 >= r22) {
            ky = sqrt(max(0.0, (r11 + 1.0) * 0.5))
            if (ky > 1e-12) {
                kx = (r01 + r10) / (4.0 * ky)
                kz = (r12 + r21) / (4.0 * ky)
            } else {
                kx = 0.0; ky = 1.0; kz = 0.0
            }
        } else {
            kz = sqrt(max(0.0, (r22 + 1.0) * 0.5))
            if (kz > 1e-12) {
                kx = (r02 + r20) / (4.0 * kz)
                ky = (r12 + r21) / (4.0 * kz)
            } else {
                kx = 0.0; ky = 0.0; kz = 1.0
            }
        }

        val norm = sqrt(kx * kx + ky * ky + kz * kz)
        if (norm > 1e-12) {
            kx /= norm
            ky /= norm
            kz /= norm
        }

        // Align axis sign with skew-symmetric part if non-negligible
        if (s > 1e-12 && (kx * rx + ky * ry + kz * rz) < 0.0) {
            kx = -kx
            ky = -ky
            kz = -kz
        }

        val angle = if (theta > 0.0) theta else PI
        return Vec3(
            (kx * angle).toFloat(),
            (ky * angle).toFloat(),
            (kz * angle).toFloat()
        )
    }
}
