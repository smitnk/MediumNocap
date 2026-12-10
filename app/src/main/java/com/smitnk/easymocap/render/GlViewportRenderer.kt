package com.smitnk.easymocap.render

import android.opengl.GLES30
import android.opengl.GLSurfaceView
import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.math.Vec3
import com.smitnk.easymocap.core.stickfigure.StickFigure3DData
import com.smitnk.easymocap.core.visualize.TriangleMesh
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.FloatBuffer
import java.nio.IntBuffer
import javax.microedition.khronos.egl.EGLConfig
import javax.microedition.khronos.opengles.GL10
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * Visualization mode for the 3D EasyMocap OpenGL ES viewport.
 */
enum class RenderMode {
    STICK_FIGURE_3D,
    SKEL_MODEL_3D,
    SMPL_MESH,
    CHARACTER_PREVIEW,
    COMBINED
}

/**
 * OpenGL ES 3.0 3D viewport renderer for EasyMocap Android (equivalent to `apps/vis3d/vis_smpl.py`
 * and `o3dwrapper.py`).
 *
 * Renders the floor grid + world axes, calibrated camera frustums, 3D Stick Figure
 * (bones, camera-facing head ring, and joint markers), `SkelModel` 3D ellipsoid skeleton,
 * and SMPL body mesh.
 */
class GlViewportRenderer : GLSurfaceView.Renderer {

    val orbitCamera = OrbitCamera()

    @Volatile
    var renderMode: RenderMode = RenderMode.COMBINED

    @Volatile
    var stickFigure3D: StickFigure3DData? = null

    @Volatile
    var skelMesh: TriangleMesh? = null

    @Volatile
    var smplMesh: TriangleMesh? = null

    @Volatile
    var cameras: List<CameraParams> = emptyList()

    @Volatile
    var showFloorGrid: Boolean = true

    @Volatile
    var showCameraFrustums: Boolean = true

    @Volatile
    var backgroundRgb: FloatArray = floatArrayOf(0.08f, 0.09f, 0.12f)

    private var viewportWidth: Int = 1
    private var viewportHeight: Int = 1

    private var litProgram: ShaderProgram? = null
    private var unlitProgram: ShaderProgram? = null

    // Lit shader uniform locations
    private var litMvpLoc: Int = -1
    private var litUseVertexColorLoc: Int = -1
    private var litBaseColorLoc: Int = -1
    private var litLightDirLoc: Int = -1
    private var litCameraPosLoc: Int = -1
    private var litAlphaLoc: Int = -1

    // Unlit shader uniform locations
    private var unlitMvpLoc: Int = -1
    private var unlitPointSizeLoc: Int = -1
    private var unlitRoundPointsLoc: Int = -1
    private var unlitAlphaLoc: Int = -1

    // Cached static floor grid + RGB world axes geometry
    private var floorPosBuffer: FloatBuffer? = null
    private var floorColorBuffer: FloatBuffer? = null
    private var floorVertexCount: Int = 0

    // Reusable dynamic native buffers to minimize per-frame GC churn
    private val posScratch = ReusableFloatBuffer()
    private val normScratch = ReusableFloatBuffer()
    private val colorScratch = ReusableFloatBuffer()
    private val indexScratch = ReusableIntBuffer()

    override fun onSurfaceCreated(gl: GL10?, config: EGLConfig?) {
        GLES30.glEnable(GLES30.GL_DEPTH_TEST)
        GLES30.glDepthFunc(GLES30.GL_LEQUAL)
        GLES30.glEnable(GLES30.GL_BLEND)
        GLES30.glBlendFunc(GLES30.GL_SRC_ALPHA, GLES30.GL_ONE_MINUS_SRC_ALPHA)

        litProgram?.release()
        unlitProgram?.release()

        val lit = ShaderProgram.createLitMeshProgram()
        litProgram = lit
        litMvpLoc = lit.uniformLocation("uMvp")
        litUseVertexColorLoc = lit.uniformLocation("uUseVertexColor")
        litBaseColorLoc = lit.uniformLocation("uBaseColor")
        litLightDirLoc = lit.uniformLocation("uLightDir")
        litCameraPosLoc = lit.uniformLocation("uCameraPos")
        litAlphaLoc = lit.uniformLocation("uAlpha")

        val unlit = ShaderProgram.createUnlitColorProgram()
        unlitProgram = unlit
        unlitMvpLoc = unlit.uniformLocation("uMvp")
        unlitPointSizeLoc = unlit.uniformLocation("uPointSize")
        unlitRoundPointsLoc = unlit.uniformLocation("uRoundPoints")
        unlitAlphaLoc = unlit.uniformLocation("uAlpha")

        buildFloorGridBuffers()
    }

    override fun onSurfaceChanged(gl: GL10?, width: Int, height: Int) {
        viewportWidth = width.coerceAtLeast(1)
        viewportHeight = height.coerceAtLeast(1)
        GLES30.glViewport(0, 0, viewportWidth, viewportHeight)
    }

    override fun onDrawFrame(gl: GL10?) {
        val bg = backgroundRgb
        val bgR = bg.getOrElse(0) { 0.08f }
        val bgG = bg.getOrElse(1) { 0.09f }
        val bgB = bg.getOrElse(2) { 0.12f }
        GLES30.glClearColor(bgR, bgG, bgB, 1.0f)
        GLES30.glClear(GLES30.GL_COLOR_BUFFER_BIT or GLES30.GL_DEPTH_BUFFER_BIT)

        val lit = litProgram ?: return
        val unlit = unlitProgram ?: return

        val aspect = viewportWidth.toFloat() / viewportHeight.toFloat()
        val mvp = orbitCamera.mvpMatrixColumnMajor(aspect)
        val eye = orbitCamera.eyePosition()

        val mode = renderMode
        val currentStick = stickFigure3D
        val currentSkel = skelMesh
        val currentSmpl = smplMesh
        val currentCameras = cameras

        // 1. Floor grid & world origin axes
        if (showFloorGrid) {
            drawFloorGrid(unlit, mvp)
        }

        // 2. Calibrated camera frustums
        if (showCameraFrustums && currentCameras.isNotEmpty()) {
            drawCameraFrustums(unlit, mvp, currentCameras)
        }

        // 3. Opaque SkelModel 3D ellipsoid skeleton mesh
        val drawSkel = (mode == RenderMode.SKEL_MODEL_3D || mode == RenderMode.COMBINED) && currentSkel != null
        if (drawSkel) {
            drawTriangleMesh(
                program = lit,
                mvp = mvp,
                cameraPos = eye,
                mesh = currentSkel!!,
                defaultColor = SKEL_DEFAULT_COLOR,
                alpha = 1.0f
            )
        }

        // 4. 3D Stick Figure (thick lines + head ring + circular joint markers)
        val drawStick = (mode == RenderMode.STICK_FIGURE_3D || mode == RenderMode.COMBINED) && currentStick != null
        if (drawStick) {
            drawStickFigure(unlit, mvp, eye, currentStick!!)
        }

        // 5. SMPL body mesh (semi-transparent in COMBINED mode when overlaid with skeleton/stick)
        val drawSmpl = (mode == RenderMode.SMPL_MESH || mode == RenderMode.CHARACTER_PREVIEW || mode == RenderMode.COMBINED) && currentSmpl != null
        if (drawSmpl) {
            val overlayPresent = mode == RenderMode.COMBINED && (drawSkel || drawStick)
            val smplAlpha = if (overlayPresent) 0.55f else 1.0f
            if (overlayPresent) {
                GLES30.glDepthMask(false)
            }
            drawTriangleMesh(
                program = lit,
                mvp = mvp,
                cameraPos = eye,
                mesh = currentSmpl!!,
                defaultColor = SMPL_DEFAULT_COLOR,
                alpha = smplAlpha
            )
            if (overlayPresent) {
                GLES30.glDepthMask(true)
            }
        }
    }

    /** Releases GL shader resources; call on the GL thread when tearing down the surface. */
    fun release() {
        litProgram?.release()
        unlitProgram?.release()
        litProgram = null
        unlitProgram = null
    }

    private fun drawFloorGrid(unlit: ShaderProgram, mvp: FloatArray) {
        val posBuf = floorPosBuffer ?: return
        val colBuf = floorColorBuffer ?: return
        if (floorVertexCount <= 0) return

        unlit.use()
        GLES30.glUniformMatrix4fv(unlitMvpLoc, 1, false, mvp, 0)
        GLES30.glUniform1f(unlitPointSizeLoc, 1.0f)
        GLES30.glUniform1i(unlitRoundPointsLoc, 0)
        GLES30.glUniform1f(unlitAlphaLoc, 1.0f)
        GLES30.glLineWidth(1.5f)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, posBuf)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 0, colBuf)

        GLES30.glDrawArrays(GLES30.GL_LINES, 0, floorVertexCount)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun drawCameraFrustums(
        unlit: ShaderProgram,
        mvp: FloatArray,
        cams: List<CameraParams>
    ) {
        // 8 line segments = 16 vertices per camera
        val totalVerts = cams.size * 16
        val positions = FloatArray(totalVerts * 3)
        val colors = FloatArray(totalVerts * 3)

        var pIdx = 0
        var cIdx = 0
        fun putSegment(a: Vec3, b: Vec3, r: Float, g: Float, bl: Float) {
            positions[pIdx++] = a.x; positions[pIdx++] = a.y; positions[pIdx++] = a.z
            positions[pIdx++] = b.x; positions[pIdx++] = b.y; positions[pIdx++] = b.z
            colors[cIdx++] = r; colors[cIdx++] = g; colors[cIdx++] = bl
            colors[cIdx++] = r; colors[cIdx++] = g; colors[cIdx++] = bl
        }

        val depth = FRUSTUM_DEPTH_METERS
        for (cam in cams) {
            val center = cam.cameraCenter()
            val (fxRaw, fyRaw) = cam.focalLength()
            val pp = cam.principalPoint()
            val w = cam.width.coerceAtLeast(1).toFloat()
            val h = cam.height.coerceAtLeast(1).toFloat()
            val fx = if (abs(fxRaw) > 1e-3f) fxRaw else w
            val fy = if (abs(fyRaw) > 1e-3f) fyRaw else h
            val rMat = cam.R.data

            fun unprojectCorner(u: Float, v: Float): Vec3 {
                val xc = ((u - pp.x) / fx) * depth
                val yc = ((v - pp.y) / fy) * depth
                val zc = depth
                // X_world = C + R^T * X_cam
                val wx = center.x + rMat[0] * xc + rMat[3] * yc + rMat[6] * zc
                val wy = center.y + rMat[1] * xc + rMat[4] * yc + rMat[7] * zc
                val wz = center.z + rMat[2] * xc + rMat[5] * yc + rMat[8] * zc
                return Vec3(wx, wy, wz)
            }

            val tl = unprojectCorner(0f, 0f)
            val tr = unprojectCorner(w, 0f)
            val br = unprojectCorner(w, h)
            val bl = unprojectCorner(0f, h)

            // 4 rays from optical center to image plane corners
            putSegment(center, tl, 0.25f, 0.85f, 1.0f)
            putSegment(center, tr, 0.25f, 0.85f, 1.0f)
            putSegment(center, br, 0.25f, 0.85f, 1.0f)
            putSegment(center, bl, 0.25f, 0.85f, 1.0f)

            // 4 edges of the image plane rectangle (top edge highlighted in amber)
            putSegment(tl, tr, 1.0f, 0.78f, 0.25f)
            putSegment(tr, br, 0.25f, 0.85f, 1.0f)
            putSegment(br, bl, 0.25f, 0.85f, 1.0f)
            putSegment(bl, tl, 0.25f, 0.85f, 1.0f)
        }

        val posBuf = posScratch.put(positions, pIdx)
        val colBuf = colorScratch.put(colors, cIdx)

        unlit.use()
        GLES30.glUniformMatrix4fv(unlitMvpLoc, 1, false, mvp, 0)
        GLES30.glUniform1f(unlitPointSizeLoc, 1.0f)
        GLES30.glUniform1i(unlitRoundPointsLoc, 0)
        GLES30.glUniform1f(unlitAlphaLoc, 0.9f)
        GLES30.glLineWidth(2.0f)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, posBuf)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 0, colBuf)

        GLES30.glDrawArrays(GLES30.GL_LINES, 0, totalVerts)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
    }

    private fun drawStickFigure(
        unlit: ShaderProgram,
        mvp: FloatArray,
        eye: Vec3,
        data: StickFigure3DData
    ) {
        unlit.use()
        GLES30.glUniformMatrix4fv(unlitMvpLoc, 1, false, mvp, 0)
        GLES30.glUniform1f(unlitAlphaLoc, 1.0f)

        // 1. Thick bone line segments
        val lineVertCount = min(data.lineVertices.size / 3, data.lineColors.size / 3)
        if (lineVertCount >= 2) {
            val posBuf = posScratch.put(data.lineVertices, lineVertCount * 3)
            val colBuf = colorScratch.put(data.lineColors, lineVertCount * 3)

            GLES30.glUniform1f(unlitPointSizeLoc, 1.0f)
            GLES30.glUniform1i(unlitRoundPointsLoc, 0)
            GLES30.glLineWidth(6.0f)

            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, posBuf)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 0, colBuf)

            GLES30.glDrawArrays(GLES30.GL_LINES, 0, lineVertCount)

            GLES30.glDisableVertexAttribArray(0)
            GLES30.glDisableVertexAttribArray(1)
        }

        // 2. 3D circle ring for head (billboarded toward the camera so it reads cleanly from all angles)
        val headCenter = data.headCenter
        if (headCenter != null && data.headRadius > 1e-4f) {
            val segments = HEAD_RING_SEGMENTS
            val ringPos = FloatArray(segments * 3)
            val ringCol = FloatArray(segments * 3)

            val viewDir = (eye - headCenter).normalized()
            val refUp = if (abs(viewDir.y) > 0.98f) Vec3(1f, 0f, 0f) else Vec3(0f, 1f, 0f)
            val axisU = refUp.cross(viewDir).normalized()
            val axisV = viewDir.cross(axisU).normalized()

            val r = data.headRadius
            for (i in 0 until segments) {
                val theta = (2.0 * PI * i) / segments
                val c = cos(theta).toFloat() * r
                val s = sin(theta).toFloat() * r
                val pt = headCenter + axisU * c + axisV * s
                val idx = i * 3
                ringPos[idx] = pt.x
                ringPos[idx + 1] = pt.y
                ringPos[idx + 2] = pt.z
                ringCol[idx] = HEAD_RING_COLOR[0]
                ringCol[idx + 1] = HEAD_RING_COLOR[1]
                ringCol[idx + 2] = HEAD_RING_COLOR[2]
            }

            val posBuf = posScratch.put(ringPos, ringPos.size)
            val colBuf = colorScratch.put(ringCol, ringCol.size)

            GLES30.glUniform1f(unlitPointSizeLoc, 1.0f)
            GLES30.glUniform1i(unlitRoundPointsLoc, 0)
            GLES30.glLineWidth(5.0f)

            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, posBuf)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 0, colBuf)

            GLES30.glDrawArrays(GLES30.GL_LINE_LOOP, 0, segments)

            GLES30.glDisableVertexAttribArray(0)
            GLES30.glDisableVertexAttribArray(1)
        }

        // 3. Round joint markers
        val jointCount = data.jointCenters.size / 3
        if (jointCount > 0) {
            val jointColors = FloatArray(jointCount * 3)
            for (i in 0 until jointCount) {
                val idx = i * 3
                jointColors[idx] = JOINT_POINT_COLOR[0]
                jointColors[idx + 1] = JOINT_POINT_COLOR[1]
                jointColors[idx + 2] = JOINT_POINT_COLOR[2]
            }

            val posBuf = posScratch.put(data.jointCenters, jointCount * 3)
            val colBuf = colorScratch.put(jointColors, jointColors.size)

            GLES30.glUniform1f(unlitPointSizeLoc, 14.0f)
            GLES30.glUniform1i(unlitRoundPointsLoc, 1)

            GLES30.glEnableVertexAttribArray(0)
            GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, posBuf)
            GLES30.glEnableVertexAttribArray(1)
            GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 0, colBuf)

            GLES30.glDrawArrays(GLES30.GL_POINTS, 0, jointCount)

            GLES30.glDisableVertexAttribArray(0)
            GLES30.glDisableVertexAttribArray(1)
        }
    }

    private fun drawTriangleMesh(
        program: ShaderProgram,
        mvp: FloatArray,
        cameraPos: Vec3,
        mesh: TriangleMesh,
        defaultColor: FloatArray,
        alpha: Float
    ) {
        if (mesh.vertices.size < 9 || mesh.faces.size < 3) return
        val vertFloatCount = mesh.vertices.size
        val hasNormals = mesh.normals.size == vertFloatCount
        val meshColors = mesh.colors
        val hasColors = meshColors != null && meshColors.size == vertFloatCount

        val posBuf = posScratch.put(mesh.vertices, vertFloatCount)
        val normBuf = if (hasNormals) {
            normScratch.put(mesh.normals, vertFloatCount)
        } else {
            val fallbackNormals = FloatArray(vertFloatCount)
            for (i in 1 until vertFloatCount step 3) {
                fallbackNormals[i] = 1f
            }
            normScratch.put(fallbackNormals, vertFloatCount)
        }
        val idxBuf = indexScratch.put(mesh.faces, mesh.faces.size)

        program.use()
        GLES30.glUniformMatrix4fv(litMvpLoc, 1, false, mvp, 0)
        GLES30.glUniform1i(litUseVertexColorLoc, if (hasColors) 1 else 0)
        GLES30.glUniform3f(litBaseColorLoc, defaultColor[0], defaultColor[1], defaultColor[2])
        GLES30.glUniform3f(litLightDirLoc, 0.5f, 0.85f, 0.6f)
        GLES30.glUniform3f(litCameraPosLoc, cameraPos.x, cameraPos.y, cameraPos.z)
        GLES30.glUniform1f(litAlphaLoc, alpha)

        GLES30.glEnableVertexAttribArray(0)
        GLES30.glVertexAttribPointer(0, 3, GLES30.GL_FLOAT, false, 0, posBuf)
        GLES30.glEnableVertexAttribArray(1)
        GLES30.glVertexAttribPointer(1, 3, GLES30.GL_FLOAT, false, 0, normBuf)

        if (hasColors) {
            val colBuf = colorScratch.put(meshColors!!, vertFloatCount)
            GLES30.glEnableVertexAttribArray(2)
            GLES30.glVertexAttribPointer(2, 3, GLES30.GL_FLOAT, false, 0, colBuf)
        } else {
            GLES30.glDisableVertexAttribArray(2)
            GLES30.glVertexAttrib3f(2, defaultColor[0], defaultColor[1], defaultColor[2])
        }

        GLES30.glDrawElements(GLES30.GL_TRIANGLES, mesh.faces.size, GLES30.GL_UNSIGNED_INT, idxBuf)

        GLES30.glDisableVertexAttribArray(0)
        GLES30.glDisableVertexAttribArray(1)
        if (hasColors) {
            GLES30.glDisableVertexAttribArray(2)
        }
    }

    private fun buildFloorGridBuffers() {
        val halfExtent = 5
        val stepsPerMeter = 2 // 0.5m spacing
        val minStep = -halfExtent * stepsPerMeter
        val maxStep = halfExtent * stepsPerMeter
        val lineCountPerAxis = maxStep - minStep + 1
        // Grid lines along X and Z + 3 RGB world origin axes
        val totalSegments = lineCountPerAxis * 2 + 3
        val totalVerts = totalSegments * 2

        val positions = FloatArray(totalVerts * 3)
        val colors = FloatArray(totalVerts * 3)
        var pIdx = 0
        var cIdx = 0

        fun addLine(
            x0: Float, y0: Float, z0: Float,
            x1: Float, y1: Float, z1: Float,
            r: Float, g: Float, b: Float
        ) {
            positions[pIdx++] = x0; positions[pIdx++] = y0; positions[pIdx++] = z0
            positions[pIdx++] = x1; positions[pIdx++] = y1; positions[pIdx++] = z1
            colors[cIdx++] = r; colors[cIdx++] = g; colors[cIdx++] = b
            colors[cIdx++] = r; colors[cIdx++] = g; colors[cIdx++] = b
        }

        val extent = halfExtent.toFloat()
        for (s in minStep..maxStep) {
            val coord = s.toFloat() / stepsPerMeter
            val isMajor = (s % stepsPerMeter == 0)
            val shade = if (s == 0) 0.42f else if (isMajor) 0.28f else 0.18f
            // Line parallel to Z
            addLine(coord, 0f, -extent, coord, 0f, extent, shade, shade, shade + 0.02f)
            // Line parallel to X
            addLine(-extent, 0f, coord, extent, 0f, coord, shade, shade, shade + 0.02f)
        }

        // World origin RGB axes (0.5m)
        val axisLen = 0.5f
        addLine(0f, 0.002f, 0f, axisLen, 0.002f, 0f, 0.95f, 0.25f, 0.25f) // +X red
        addLine(0f, 0.002f, 0f, 0f, axisLen, 0f, 0.25f, 0.95f, 0.35f)     // +Y green
        addLine(0f, 0.002f, 0f, 0f, 0.002f, axisLen, 0.30f, 0.55f, 1.0f)  // +Z blue

        floorPosBuffer = ByteBuffer.allocateDirect(positions.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(positions); position(0) }

        floorColorBuffer = ByteBuffer.allocateDirect(colors.size * 4)
            .order(ByteOrder.nativeOrder())
            .asFloatBuffer()
            .apply { put(colors); position(0) }

        floorVertexCount = totalVerts
    }

    private class ReusableFloatBuffer {
        private var buffer: FloatBuffer? = null
        private var capacityFloats: Int = 0

        fun put(data: FloatArray, count: Int): FloatBuffer {
            val existing = buffer
            val buf: FloatBuffer = if (existing == null || capacityFloats < count) {
                val alloc = count.coerceAtLeast(64)
                val fresh = ByteBuffer.allocateDirect(alloc * 4)
                    .order(ByteOrder.nativeOrder())
                    .asFloatBuffer()
                buffer = fresh
                capacityFloats = alloc
                fresh
            } else {
                existing
            }
            buf.clear()
            buf.put(data, 0, count)
            buf.position(0)
            return buf
        }
    }

    private class ReusableIntBuffer {
        private var buffer: IntBuffer? = null
        private var capacityInts: Int = 0

        fun put(data: IntArray, count: Int): IntBuffer {
            val existing = buffer
            val buf: IntBuffer = if (existing == null || capacityInts < count) {
                val alloc = count.coerceAtLeast(64)
                val fresh = ByteBuffer.allocateDirect(alloc * 4)
                    .order(ByteOrder.nativeOrder())
                    .asIntBuffer()
                buffer = fresh
                capacityInts = alloc
                fresh
            } else {
                existing
            }
            buf.clear()
            buf.put(data, 0, count)
            buf.position(0)
            return buf
        }
    }

    companion object {
        private const val FRUSTUM_DEPTH_METERS = 0.25f
        private const val HEAD_RING_SEGMENTS = 32
        private val HEAD_RING_COLOR = floatArrayOf(1.0f, 0.92f, 0.35f)
        private val JOINT_POINT_COLOR = floatArrayOf(1.0f, 1.0f, 1.0f)
        private val SKEL_DEFAULT_COLOR = floatArrayOf(0.35f, 0.72f, 0.95f)
        private val SMPL_DEFAULT_COLOR = floatArrayOf(0.78f, 0.66f, 0.60f)
    }
}
