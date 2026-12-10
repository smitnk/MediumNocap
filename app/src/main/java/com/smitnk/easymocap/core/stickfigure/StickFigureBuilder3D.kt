package com.smitnk.easymocap.core.stickfigure

import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.PersonKeypoints3D
import com.smitnk.easymocap.core.dataset.SkeletonConfig
import com.smitnk.easymocap.core.math.Vec3

/**
 * Packed 3D stick-figure geometry ready for direct OpenGL ES 3.0 rendering:
 * - [lineVertices]: `GL_LINES` vertex positions `[x1, y1, z1, x2, y2, z2, ...]` (`6 * segmentCount` floats)
 * - [lineColors]: per-vertex normalized RGB colors `[r1, g1, b1, r2, g2, b2, ...]` (`6 * segmentCount` floats)
 * - [headCenter]: 3D center of the proportional stick-figure head sphere/ring, or `null` if unavailable/disabled
 * - [headRadius]: 3D radius of the head in meters (`0f` when [headCenter] is `null`)
 * - [jointCenters]: packed 3D joint positions `[x, y, z, ...]` (`3 * jointCount` floats)
 */
data class StickFigure3DData(
    val lineVertices: FloatArray,
    val lineColors: FloatArray,
    val headCenter: Vec3?,
    val headRadius: Float,
    val jointCenters: FloatArray
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is StickFigure3DData) return false
        return lineVertices.contentEquals(other.lineVertices) &&
            lineColors.contentEquals(other.lineColors) &&
            headCenter == other.headCenter &&
            headRadius == other.headRadius &&
            jointCenters.contentEquals(other.jointCenters)
    }

    override fun hashCode(): Int {
        var result = lineVertices.contentHashCode()
        result = 31 * result + lineColors.contentHashCode()
        result = 31 * result + (headCenter?.hashCode() ?: 0)
        result = 31 * result + headRadius.hashCode()
        result = 31 * result + jointCenters.contentHashCode()
        return result
    }
}

/**
 * Pure-JVM 3D Stick Figure builder integrated with EasyMocap's [SkeletonConfig] topologies.
 */
object StickFigureBuilder3D {

    private data class BoneDef(val from: Int, val to: Int, val side: LimbSide)

    private const val HEAD_TO_NECK_RADIUS_RATIO = 0.50f
    private const val TORSO_HEAD_RADIUS_RATIO = 0.24f
    private const val SHOULDER_HEAD_RADIUS_RATIO = 0.40f
    private const val TORSO_HEAD_OFFSET_RATIO = 0.46f
    private const val EPS = 1e-4f

    /**
     * Builds OpenGL-ready 3D stick-figure bone segments, RGB vertex colors, proportional 3D head
     * center & radius, and joint centers from [person] using [style].
     */
    fun build3D(
        person: PersonKeypoints3D,
        style: StickFigureStyle = StickFigureStyle()
    ): StickFigure3DData {
        val kps = person.keypoints
        if (kps.isEmpty()) {
            return StickFigure3DData(
                lineVertices = FloatArray(0),
                lineColors = FloatArray(0),
                headCenter = null,
                headRadius = 0f,
                jointCenters = FloatArray(0)
            )
        }

        val minConf = style.minConfidence
        val topology = SkeletonConfig.getTopology(person.bodyType)

        fun validPoint(index: Int): Vec3? {
            if (index !in kps.indices) return null
            val kp = kps[index]
            if (kp.confidence < minConf) return null
            if (!kp.x.isFinite() || !kp.y.isFinite() || !kp.z.isFinite()) return null
            return Vec3(kp.x, kp.y, kp.z)
        }

        fun midpoint(i: Int, j: Int): Vec3? {
            val a = validPoint(i) ?: return null
            val b = validPoint(j) ?: return null
            return Vec3(
                (a.x + b.x) * 0.5f,
                (a.y + b.y) * 0.5f,
                (a.z + b.z) * 0.5f
            )
        }

        val verts = ArrayList<Float>(128)
        val colors = ArrayList<Float>(128)
        val jointList = ArrayList<Float>(64)
        val seenJoints = HashSet<Int>()

        fun addSegment(a: Vec3?, b: Vec3?, side: LimbSide) {
            if (a == null || b == null) return
            verts.add(a.x)
            verts.add(a.y)
            verts.add(a.z)
            verts.add(b.x)
            verts.add(b.y)
            verts.add(b.z)

            val (r, g, bCol) = argbToRgbFloats(resolveLimbColor(side, style))
            colors.add(r)
            colors.add(g)
            colors.add(bCol)
            colors.add(r)
            colors.add(g)
            colors.add(bCol)
        }

        fun addJointIndex(idx: Int) {
            if (seenJoints.add(idx)) {
                val p = validPoint(idx) ?: return
                jointList.add(p.x)
                jointList.add(p.y)
                jointList.add(p.z)
            }
        }

        fun addJointPoint(p: Vec3?) {
            if (p != null) {
                jointList.add(p.x)
                jointList.add(p.y)
                jointList.add(p.z)
            }
        }

        val neckPos: Vec3?
        val midHipPos: Vec3?
        val lShoulderPos: Vec3?
        val rShoulderPos: Vec3?
        val headPos: Vec3? = validPoint(topology.headJointIndex)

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

        // Compute proportional 3D head sphere/ring center & radius.
        val torsoLen = if (neckPos != null && midHipPos != null) (neckPos - midHipPos).norm() else 0f
        val shoulderWidth = if (lShoulderPos != null && rShoulderPos != null) {
            (lShoulderPos - rShoulderPos).norm()
        } else {
            0f
        }

        val headPair = if (style.drawHeadCircle) {
            computeHead3D(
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

        val headCenter = headPair?.first
        val headRadius = headPair?.second ?: 0f

        // Add clean 3D neck stem stopping at the head sphere surface when drawing a head.
        if (neckPos != null) {
            if (headCenter != null && headRadius > EPS) {
                val delta = headCenter - neckPos
                val dist = delta.norm()
                if (dist > headRadius + EPS) {
                    val dir = delta / dist
                    val neckEnd = headCenter - dir * headRadius
                    addSegment(neckPos, neckEnd, LimbSide.CENTER)
                }
            } else if (headPos != null) {
                addSegment(neckPos, headPos, LimbSide.CENTER)
            }
        }

        return StickFigure3DData(
            lineVertices = verts.toFloatArray(),
            lineColors = colors.toFloatArray(),
            headCenter = headCenter,
            headRadius = headRadius,
            jointCenters = if (style.drawJointDots) jointList.toFloatArray() else FloatArray(0)
        )
    }

    private fun computeHead3D(
        bodyType: BodyType,
        headPos: Vec3?,
        neckPos: Vec3?,
        midHipPos: Vec3?,
        torsoLen: Float,
        shoulderWidth: Float,
        style: StickFigureStyle
    ): Pair<Vec3, Float>? {
        val scale = style.headRadiusScale.coerceAtLeast(0.1f)
        val center: Vec3
        val baseRadius: Float

        when {
            headPos != null && neckPos != null -> {
                val neckToHead = (headPos - neckPos).norm()
                center = if (bodyType == BodyType.MPII) {
                    Vec3(
                        (neckPos.x + headPos.x) * 0.5f,
                        (neckPos.y + headPos.y) * 0.5f,
                        (neckPos.z + headPos.z) * 0.5f
                    )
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
        return center to radius
    }
}
