package com.smitnk.easymocap.render

import com.smitnk.easymocap.core.math.Mat4
import com.smitnk.easymocap.core.math.Vec3
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.tan

/**
 * Spherical orbit camera for the OpenGL ES 3.0 3D EasyMocap viewport.
 *
 * Uses a right-handed Y-up coordinate system matching OpenGL conventions.
 * Pure Kotlin math (no Android framework dependency) so it can be unit-tested on the JVM.
 */
class OrbitCamera(
    var target: Vec3 = Vec3(0f, 0.9f, 0f),
    var distance: Float = 3.2f,
    var yawDeg: Float = 20f,
    var pitchDeg: Float = 15f,
    var fovDeg: Float = 45f
) {
    private var homeTarget = target

    fun centerOn(point: Vec3) {
        homeTarget = point
        target = point
    }

    /**
     * Orbits the camera around [target] by [deltaYawDeg] and [deltaPitchDeg],
     * clamping pitch to [-85, 85] degrees to prevent gimbal flip.
     */
    fun orbit(deltaYawDeg: Float, deltaPitchDeg: Float) {
        if (deltaYawDeg.isFinite()) {
            yawDeg += deltaYawDeg
        }
        if (deltaPitchDeg.isFinite()) {
            pitchDeg = (pitchDeg + deltaPitchDeg).coerceIn(MIN_PITCH_DEG, MAX_PITCH_DEG)
        }
    }

    /**
     * Scales the orbit distance by [scaleFactor], clamping to [0.6, 15.0] meters.
     * Values `< 1f` zoom in; values `> 1f` zoom out.
     */
    fun zoom(scaleFactor: Float) {
        if (!scaleFactor.isFinite() || scaleFactor <= 0f) return
        distance = (distance * scaleFactor).coerceIn(MIN_DISTANCE, MAX_DISTANCE)
    }

    /**
     * Pans [target] in the camera's local right/up plane proportionally to [distance].
     */
    fun pan(dx: Float, dy: Float) {
        if (!dx.isFinite() || !dy.isFinite()) return
        val eye = eyePosition()
        val forward = (target - eye).normalized()
        val right = forward.cross(WORLD_UP).normalized()
        val up = right.cross(forward).normalized()
        val scale = distance * PAN_SENSITIVITY
        target = target - right * (dx * scale) + up * (dy * scale)
    }

    /** Resets to a standard front-facing view of the subject. */
    fun resetFront() {
        target = homeTarget
        distance = DEFAULT_DISTANCE
        yawDeg = 0f
        pitchDeg = 10f
    }

    /** Resets to a right-side profile view of the subject. */
    fun resetSide() {
        target = homeTarget
        distance = DEFAULT_DISTANCE
        yawDeg = 90f
        pitchDeg = 10f
    }

    /** Resets to a high top-down overview of the scene. */
    fun resetTop() {
        target = homeTarget
        distance = 4.2f
        yawDeg = 0f
        pitchDeg = 80f
    }

    /**
     * Computes the camera eye position in world coordinates from spherical coordinates
     * `(distance, yawDeg, pitchDeg)` around [target].
     */
    fun eyePosition(): Vec3 {
        val clampedPitch = pitchDeg.coerceIn(MIN_PITCH_DEG, MAX_PITCH_DEG)
        val yawRad = Math.toRadians(yawDeg.toDouble())
        val pitchRad = Math.toRadians(clampedPitch.toDouble())

        val cosPitch = cos(pitchRad)
        val sinPitch = sin(pitchRad)
        val sinYaw = sin(yawRad)
        val cosYaw = cos(yawRad)

        val x = target.x + (distance * cosPitch * sinYaw).toFloat()
        val y = target.y + (distance * sinPitch).toFloat()
        val z = target.z + (distance * cosPitch * cosYaw).toFloat()
        return Vec3(x, y, z)
    }

    /**
     * Builds the right-handed OpenGL look-at view matrix in row-major [Mat4] form.
     */
    fun viewMat4(): Mat4 {
        val eye = eyePosition()
        val f = (target - eye).normalized()
        val s = f.cross(WORLD_UP).normalized()
        val u = s.cross(f)

        return Mat4(
            floatArrayOf(
                s.x, s.y, s.z, -s.dot(eye),
                u.x, u.y, u.z, -u.dot(eye),
                -f.x, -f.y, -f.z, f.dot(eye),
                0f, 0f, 0f, 1f
            )
        )
    }

    /**
     * Builds the right-handed OpenGL perspective projection matrix in row-major [Mat4] form.
     */
    fun projectionMat4(aspect: Float, near: Float = 0.05f, far: Float = 50f): Mat4 {
        val safeAspect = if (aspect.isFinite() && aspect > 1e-4f) aspect else 1f
        val safeNear = if (near.isFinite()) near.coerceAtLeast(1e-4f) else 0.05f
        val safeFar = if (far.isFinite()) far.coerceAtLeast(safeNear + 1e-3f) else 50f
        val safeFov = if (fovDeg.isFinite()) fovDeg.coerceIn(10f, 120f) else 45f

        val halfFovRad = Math.toRadians(safeFov.toDouble() * 0.5)
        val f = (1.0 / tan(halfFovRad)).toFloat()
        val rangeInv = 1.0f / (safeNear - safeFar)

        return Mat4(
            floatArrayOf(
                f / safeAspect, 0f, 0f, 0f,
                0f, f, 0f, 0f,
                0f, 0f, (safeFar + safeNear) * rangeInv, 2f * safeFar * safeNear * rangeInv,
                0f, 0f, -1f, 0f
            )
        )
    }

    /**
     * Returns the 16-float column-major OpenGL right-handed view matrix.
     */
    fun viewMatrixColumnMajor(): FloatArray = viewMat4().toColumnMajorFloatArray()

    /**
     * Returns the 16-float column-major OpenGL right-handed perspective projection matrix.
     */
    fun projectionMatrixColumnMajor(
        aspect: Float,
        near: Float = 0.05f,
        far: Float = 50f
    ): FloatArray = projectionMat4(aspect, near, far).toColumnMajorFloatArray()

    /**
     * Returns the 16-float column-major combined `P * V` matrix for world-space vertices.
     */
    fun mvpMatrixColumnMajor(aspect: Float): FloatArray {
        val pv = projectionMat4(aspect) * viewMat4()
        return pv.toColumnMajorFloatArray()
    }

    companion object {
        const val MIN_PITCH_DEG = -85f
        const val MAX_PITCH_DEG = 85f
        const val MIN_DISTANCE = 0.6f
        const val MAX_DISTANCE = 15f
        private const val PAN_SENSITIVITY = 0.0025f
        private const val DEFAULT_DISTANCE = 3.2f
        private val WORLD_UP = Vec3(0f, 1f, 0f)
    }
}
