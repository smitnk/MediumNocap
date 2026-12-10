package com.smitnk.easymocap.core.stickfigure

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.dataset.SkeletonConfig
import com.smitnk.easymocap.core.math.Vec2
import kotlin.math.max
import kotlin.math.min

/**
 * A single 2D stick-figure limb segment in pixel coordinates.
 */
data class StickSegment2D(
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val color: Int
)

/**
 * A 2D stick-figure head circle in pixel coordinates.
 */
data class StickHead2D(
    val cx: Float,
    val cy: Float,
    val radius: Float,
    val color: Int
)

/**
 * Pure-JVM 2D stick-figure geometry ready for Canvas rendering or unit testing.
 */
data class StickFigure2DGeometry(
    val segments: List<StickSegment2D>,
    val head: StickHead2D?,
    val joints: List<Pair<Vec2, Int>>
)

/**
 * Dedicated 2D Stick Figure geometry builder and Android Canvas renderer integrated with
 * EasyMocap's [SkeletonConfig] topologies (`BODY25`, `BODY15`, `COCO`, `MPII`, `SMPL`, `SMPLH`, `MEDIAPIPE33`).
 */
object StickFigureRenderer2D {

    private data class BoneDef(val from: Int, val to: Int, val side: LimbSide)

    private const val HEAD_TO_NECK_RADIUS_RATIO = 0.50f
    private const val TORSO_HEAD_RADIUS_RATIO = 0.24f
    private const val SHOULDER_HEAD_RADIUS_RATIO = 0.40f
    private const val TORSO_HEAD_OFFSET_RATIO = 0.46f
    private const val EPS = 1e-4f

    /**
     * Builds clean 2D stick-figure geometry (limbs, proportional head circle, and joint dots)
     * from [person] using [style]. Pure JVM — does not touch Android framework classes.
     */
    fun buildGeometry(
        person: PersonKeypoints2D,
        style: StickFigureStyle = StickFigureStyle()
    ): StickFigure2DGeometry {
        val kps = person.keypoints
        if (kps.isEmpty()) {
            return StickFigure2DGeometry(emptyList(), null, emptyList())
        }

        val minConf = style.minConfidence
        val topology = SkeletonConfig.getTopology(person.bodyType)

        fun validPoint(index: Int): Vec2? {
            if (index !in kps.indices) return null
            val kp = kps[index]
            if (kp.confidence < minConf) return null
            if (!kp.x.isFinite() || !kp.y.isFinite()) return null
            return Vec2(kp.x, kp.y)
        }

        fun midpoint(i: Int, j: Int): Vec2? {
            val a = validPoint(i) ?: return null
            val b = validPoint(j) ?: return null
            return Vec2((a.x + b.x) * 0.5f, (a.y + b.y) * 0.5f)
        }

        val segments = mutableListOf<StickSegment2D>()
        val joints = mutableListOf<Pair<Vec2, Int>>()
        val seenJoints = HashSet<Int>()

        fun addSegment(a: Vec2?, b: Vec2?, side: LimbSide) {
            if (a == null || b == null) return
            segments.add(StickSegment2D(a.x, a.y, b.x, b.y, resolveLimbColor(side, style)))
        }

        fun addJointIndex(idx: Int) {
            if (seenJoints.add(idx)) {
                val p = validPoint(idx) ?: return
                joints.add(p to style.theme.jointColor)
            }
        }

        fun addJointPoint(p: Vec2?) {
            if (p != null) {
                joints.add(p to style.theme.jointColor)
            }
        }

        val neckPos: Vec2?
        val midHipPos: Vec2?
        val lShoulderPos: Vec2?
        val rShoulderPos: Vec2?
        val headPos: Vec2? = validPoint(topology.headJointIndex)

        when (person.bodyType) {
            BodyType.BODY25, BodyType.BODY15 -> {
                neckPos = validPoint(1)
                midHipPos = validPoint(8)
                lShoulderPos = validPoint(5)
                rShoulderPos = validPoint(2)

                val bones = mutableListOf(
                    BoneDef(1, 8, LimbSide.CENTER),
                    BoneDef(1, 2, LimbSide.RIGHT),
                    BoneDef(2, 3, LimbSide.RIGHT),
                    BoneDef(3, 4, LimbSide.RIGHT),
                    BoneDef(1, 5, LimbSide.LEFT),
                    BoneDef(5, 6, LimbSide.LEFT),
                    BoneDef(6, 7, LimbSide.LEFT),
                    BoneDef(8, 9, LimbSide.RIGHT),
                    BoneDef(9, 10, LimbSide.RIGHT),
                    BoneDef(10, 11, LimbSide.RIGHT),
                    BoneDef(8, 12, LimbSide.LEFT),
                    BoneDef(12, 13, LimbSide.LEFT),
                    BoneDef(13, 14, LimbSide.LEFT)
                )
                if (person.bodyType == BodyType.BODY25) {
                    bones.add(BoneDef(11, 22, LimbSide.RIGHT))
                    bones.add(BoneDef(14, 19, LimbSide.LEFT))
                }
                for (b in bones) {
                    addSegment(validPoint(b.from), validPoint(b.to), b.side)
                    addJointIndex(b.from)
                    addJointIndex(b.to)
                }
            }

            BodyType.COCO -> {
                lShoulderPos = validPoint(5)
                rShoulderPos = validPoint(6)
                neckPos = midpoint(5, 6)
                midHipPos = midpoint(11, 12)

                if (neckPos != null && midHipPos != null) {
                    addSegment(neckPos, midHipPos, LimbSide.CENTER)
                    addJointPoint(neckPos)
                    addJointPoint(midHipPos)
                } else {
                    addSegment(validPoint(5), validPoint(11), LimbSide.LEFT)
                    addSegment(validPoint(6), validPoint(12), LimbSide.RIGHT)
                }

                if (neckPos != null) {
                    addSegment(neckPos, lShoulderPos, LimbSide.LEFT)
                    addSegment(neckPos, rShoulderPos, LimbSide.RIGHT)
                } else {
                    addSegment(lShoulderPos, rShoulderPos, LimbSide.CENTER)
                }

                if (midHipPos != null) {
                    addSegment(midHipPos, validPoint(11), LimbSide.LEFT)
                    addSegment(midHipPos, validPoint(12), LimbSide.RIGHT)
                } else {
                    addSegment(validPoint(11), validPoint(12), LimbSide.CENTER)
                }

                val limbBones = listOf(
                    BoneDef(5, 7, LimbSide.LEFT),
                    BoneDef(7, 9, LimbSide.LEFT),
                    BoneDef(6, 8, LimbSide.RIGHT),
                    BoneDef(8, 10, LimbSide.RIGHT),
                    BoneDef(11, 13, LimbSide.LEFT),
                    BoneDef(13, 15, LimbSide.LEFT),
                    BoneDef(12, 14, LimbSide.RIGHT),
                    BoneDef(14, 16, LimbSide.RIGHT)
                )
                for (b in limbBones) {
                    addSegment(validPoint(b.from), validPoint(b.to), b.side)
                    addJointIndex(b.from)
                    addJointIndex(b.to)
                }
            }

            BodyType.MEDIAPIPE33 -> {
                lShoulderPos = validPoint(11)
                rShoulderPos = validPoint(12)
                neckPos = midpoint(11, 12)
                midHipPos = midpoint(23, 24)

                if (neckPos != null && midHipPos != null) {
                    addSegment(neckPos, midHipPos, LimbSide.CENTER)
                    addJointPoint(neckPos)
                    addJointPoint(midHipPos)
                } else {
                    addSegment(validPoint(11), validPoint(23), LimbSide.LEFT)
                    addSegment(validPoint(12), validPoint(24), LimbSide.RIGHT)
                }

                if (neckPos != null) {
                    addSegment(neckPos, lShoulderPos, LimbSide.LEFT)
                    addSegment(neckPos, rShoulderPos, LimbSide.RIGHT)
                } else {
                    addSegment(lShoulderPos, rShoulderPos, LimbSide.CENTER)
                }

                if (midHipPos != null) {
                    addSegment(midHipPos, validPoint(23), LimbSide.LEFT)
                    addSegment(midHipPos, validPoint(24), LimbSide.RIGHT)
                } else {
                    addSegment(validPoint(23), validPoint(24), LimbSide.CENTER)
                }

                val limbBones = listOf(
                    BoneDef(11, 13, LimbSide.LEFT),
                    BoneDef(13, 15, LimbSide.LEFT),
                    BoneDef(12, 14, LimbSide.RIGHT),
                    BoneDef(14, 16, LimbSide.RIGHT),
                    BoneDef(23, 25, LimbSide.LEFT),
                    BoneDef(25, 27, LimbSide.LEFT),
                    BoneDef(27, 31, LimbSide.LEFT),
                    BoneDef(24, 26, LimbSide.RIGHT),
                    BoneDef(26, 28, LimbSide.RIGHT),
                    BoneDef(28, 32, LimbSide.RIGHT)
                )
                for (b in limbBones) {
                    addSegment(validPoint(b.from), validPoint(b.to), b.side)
                    addJointIndex(b.from)
                    addJointIndex(b.to)
                }
            }

            BodyType.SMPL, BodyType.SMPLH -> {
                neckPos = validPoint(12)
                midHipPos = validPoint(0)
                lShoulderPos = validPoint(16) ?: validPoint(13)
                rShoulderPos = validPoint(17) ?: validPoint(14)

                val bones = listOf(
                    BoneDef(0, 3, LimbSide.CENTER),
                    BoneDef(3, 6, LimbSide.CENTER),
                    BoneDef(6, 9, LimbSide.CENTER),
                    BoneDef(9, 12, LimbSide.CENTER),
                    BoneDef(9, 13, LimbSide.LEFT),
                    BoneDef(13, 16, LimbSide.LEFT),
                    BoneDef(16, 18, LimbSide.LEFT),
                    BoneDef(18, 20, LimbSide.LEFT),
                    BoneDef(9, 14, LimbSide.RIGHT),
                    BoneDef(14, 17, LimbSide.RIGHT),
                    BoneDef(17, 19, LimbSide.RIGHT),
                    BoneDef(19, 21, LimbSide.RIGHT),
                    BoneDef(0, 1, LimbSide.LEFT),
                    BoneDef(1, 4, LimbSide.LEFT),
                    BoneDef(4, 7, LimbSide.LEFT),
                    BoneDef(7, 10, LimbSide.LEFT),
                    BoneDef(0, 2, LimbSide.RIGHT),
                    BoneDef(2, 5, LimbSide.RIGHT),
                    BoneDef(5, 8, LimbSide.RIGHT),
                    BoneDef(8, 11, LimbSide.RIGHT)
                )
                for (b in bones) {
                    addSegment(validPoint(b.from), validPoint(b.to), b.side)
                    addJointIndex(b.from)
                    addJointIndex(b.to)
                }
            }

            BodyType.MPII -> {
                neckPos = validPoint(8)
                midHipPos = validPoint(6)
                lShoulderPos = validPoint(13)
                rShoulderPos = validPoint(12)

                val bones = listOf(
                    BoneDef(6, 7, LimbSide.CENTER),
                    BoneDef(7, 8, LimbSide.CENTER),
                    BoneDef(7, 13, LimbSide.LEFT),
                    BoneDef(13, 14, LimbSide.LEFT),
                    BoneDef(14, 15, LimbSide.LEFT),
                    BoneDef(7, 12, LimbSide.RIGHT),
                    BoneDef(12, 11, LimbSide.RIGHT),
                    BoneDef(11, 10, LimbSide.RIGHT),
                    BoneDef(6, 3, LimbSide.LEFT),
                    BoneDef(3, 4, LimbSide.LEFT),
                    BoneDef(4, 5, LimbSide.LEFT),
                    BoneDef(6, 2, LimbSide.RIGHT),
                    BoneDef(2, 1, LimbSide.RIGHT),
                    BoneDef(1, 0, LimbSide.RIGHT)
                )
                for (b in bones) {
                    addSegment(validPoint(b.from), validPoint(b.to), b.side)
                    addJointIndex(b.from)
                    addJointIndex(b.to)
                }
            }
        }

        // Compute proportional head circle from neck-to-head distance with torso-length fallback.
        val torsoLen = if (neckPos != null && midHipPos != null) (neckPos - midHipPos).norm() else 0f
        val shoulderWidth = if (lShoulderPos != null && rShoulderPos != null) {
            (lShoulderPos - rShoulderPos).norm()
        } else {
            0f
        }

        val head: StickHead2D? = if (style.drawHeadCircle) {
            computeHead2D(
                bodyType = person.bodyType,
                headPos = headPos,
                neckPos = neckPos,
                midHipPos = midHipPos,
                torsoLen = torsoLen,
                shoulderWidth = shoulderWidth,
                style = style
            )
        } else {
            null
        }

        // Add clean neck stem stopping at the head circle perimeter when drawing a head circle.
        if (neckPos != null) {
            if (head != null) {
                val headCenter = Vec2(head.cx, head.cy)
                val delta = headCenter - neckPos
                val dist = delta.norm()
                if (dist > head.radius + EPS) {
                    val dir = delta / dist
                    val neckEnd = headCenter - dir * head.radius
                    addSegment(neckPos, neckEnd, LimbSide.CENTER)
                }
            } else if (headPos != null) {
                addSegment(neckPos, headPos, LimbSide.CENTER)
            }
        }

        return StickFigure2DGeometry(
            segments = segments,
            head = head,
            joints = if (style.drawJointDots) joints else emptyList()
        )
    }

    private fun computeHead2D(
        bodyType: BodyType,
        headPos: Vec2?,
        neckPos: Vec2?,
        midHipPos: Vec2?,
        torsoLen: Float,
        shoulderWidth: Float,
        style: StickFigureStyle
    ): StickHead2D? {
        val scale = style.headRadiusScale.coerceAtLeast(0.1f)
        val center: Vec2
        val baseRadius: Float

        when {
            headPos != null && neckPos != null -> {
                val neckToHead = (headPos - neckPos).norm()
                // MPII index 9 is headTop, so center sits midway between neck and headTop.
                center = if (bodyType == BodyType.MPII) {
                    Vec2((neckPos.x + headPos.x) * 0.5f, (neckPos.y + headPos.y) * 0.5f)
                } else {
                    headPos
                }
                baseRadius = when {
                    neckToHead > EPS && (torsoLen <= EPS || neckToHead >= torsoLen * 0.15f) ->
                        neckToHead * HEAD_TO_NECK_RADIUS_RATIO
                    torsoLen > EPS -> torsoLen * TORSO_HEAD_RADIUS_RATIO
                    shoulderWidth > EPS -> shoulderWidth * SHOULDER_HEAD_RADIUS_RATIO
                    else -> 0f
                }
            }

            neckPos != null && midHipPos != null && torsoLen > EPS -> {
                val upDir = (neckPos - midHipPos) / torsoLen
                center = neckPos + upDir * (torsoLen * TORSO_HEAD_OFFSET_RATIO)
                baseRadius = torsoLen * TORSO_HEAD_RADIUS_RATIO
            }

            headPos != null && shoulderWidth > EPS -> {
                center = headPos
                baseRadius = shoulderWidth * SHOULDER_HEAD_RADIUS_RATIO
            }

            else -> return null
        }

        val radius = baseRadius * scale
        if (radius <= EPS || !radius.isFinite()) return null
        return StickHead2D(
            cx = center.x,
            cy = center.y,
            radius = radius,
            color = style.theme.headColor
        )
    }

    /**
     * Renders [persons] (and optional [historyFrames] onion-skin ghost trails) onto [canvas].
     */
    fun drawOnCanvas(
        canvas: Canvas,
        persons: List<PersonKeypoints2D>,
        style: StickFigureStyle,
        historyFrames: List<List<PersonKeypoints2D>> = emptyList(),
        clearBackground: Boolean = true
    ) {
        if (clearBackground) {
            val bgAlpha = (style.theme.backgroundColor ushr 24) and 0xFF
            if (bgAlpha > 0) {
                canvas.drawColor(style.theme.backgroundColor)
            }
        }

        // Draw onion-skin ghost frames from oldest to most recent.
        if (style.onionSkinFrames > 0 && historyFrames.isNotEmpty()) {
            val count = min(style.onionSkinFrames, historyFrames.size)
            val startIdx = historyFrames.size - count
            for (i in 0 until count) {
                val framePersons = historyFrames[startIdx + i]
                val fraction = (i + 1).toFloat() / (count + 1).toFloat()
                val alphaFactor = 0.12f + 0.38f * fraction
                for (person in framePersons) {
                    val geom = buildGeometry(person, style)
                    drawGeometry(canvas, geom, style, alphaFactor = alphaFactor, drawShadow = false)
                }
            }
        }

        // Draw active frame at full opacity.
        for (person in persons) {
            val geom = buildGeometry(person, style)
            drawGeometry(canvas, geom, style, alphaFactor = 1f, drawShadow = style.drawShadow)
        }
    }

    /**
     * Allocates an `ARGB_8888` [Bitmap] of size [width] x [height] and renders the stick figures onto it.
     */
    fun renderToBitmap(
        width: Int,
        height: Int,
        persons: List<PersonKeypoints2D>,
        style: StickFigureStyle,
        historyFrames: List<List<PersonKeypoints2D>> = emptyList()
    ): Bitmap {
        require(width > 0 && height > 0) { "Bitmap dimensions must be positive, got ${width}x$height" }
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bitmap)
        drawOnCanvas(canvas, persons, style, historyFrames, clearBackground = true)
        return bitmap
    }

    private fun drawGeometry(
        canvas: Canvas,
        geometry: StickFigure2DGeometry,
        style: StickFigureStyle,
        alphaFactor: Float,
        drawShadow: Boolean
    ) {
        val strokeWidth = max(1f, style.strokeWidthPx)

        val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.STROKE
            this.strokeWidth = strokeWidth
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.style = Paint.Style.FILL
        }

        // Subtle drop-shadow pass for visual depth.
        if (drawShadow) {
            val shadowDx = strokeWidth * 0.22f
            val shadowDy = strokeWidth * 0.28f
            val shadowColor = applyAlpha(0x33000000, alphaFactor)
            linePaint.color = shadowColor
            for (seg in geometry.segments) {
                canvas.drawLine(
                    seg.x1 + shadowDx,
                    seg.y1 + shadowDy,
                    seg.x2 + shadowDx,
                    seg.y2 + shadowDy,
                    linePaint
                )
            }
            val head = geometry.head
            if (head != null) {
                if (style.fillHead) {
                    fillPaint.color = shadowColor
                    canvas.drawCircle(head.cx + shadowDx, head.cy + shadowDy, head.radius, fillPaint)
                } else {
                    canvas.drawCircle(head.cx + shadowDx, head.cy + shadowDy, head.radius, linePaint)
                }
            }
        }

        // Crisp rounded-cap limbs.
        for (seg in geometry.segments) {
            linePaint.color = applyAlpha(seg.color, alphaFactor)
            canvas.drawLine(seg.x1, seg.y1, seg.x2, seg.y2, linePaint)
        }

        // Optional joint dots.
        if (style.drawJointDots && geometry.joints.isNotEmpty()) {
            val dotRadius = max(1.5f, strokeWidth * 0.5f * style.jointDotRadiusScale)
            for ((pos, color) in geometry.joints) {
                fillPaint.color = applyAlpha(color, alphaFactor)
                canvas.drawCircle(pos.x, pos.y, dotRadius, fillPaint)
            }
        }

        // Optional head circle.
        val head = geometry.head
        if (style.drawHeadCircle && head != null) {
            val headColor = applyAlpha(head.color, alphaFactor)
            if (style.fillHead) {
                fillPaint.color = headColor
                canvas.drawCircle(head.cx, head.cy, head.radius, fillPaint)
            } else {
                linePaint.color = headColor
                canvas.drawCircle(head.cx, head.cy, head.radius, linePaint)
            }
        }
    }
}
