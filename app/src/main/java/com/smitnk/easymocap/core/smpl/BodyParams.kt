package com.smitnk.easymocap.core.smpl

/**
 * SMPL body pose, global orientation/translation, and shape parameters,
 * faithfully matching EasyMocap's `easymocap/smplmodel/body_param.py` and `body_model.py`.
 *
 * @property id Tracked person identifier.
 * @property rh Global root orientation as an axis-angle vector `[rx, ry, rz]` in radians (length 3, EasyMocap `Rh`).
 * @property th Global root translation `[tx, ty, tz]` in meters (length 3, EasyMocap `Th`).
 * @property poses Joint axis-angle pose parameters: either 69 floats (23 body joints, joints 1..23)
 *   or 72 floats (24 joints including root joint 0..2).
 * @property shapes SMPL PCA shape beta coefficients (length 10).
 */
data class SmplParams(
    val id: Int = 0,
    val rh: FloatArray = FloatArray(3),
    val th: FloatArray = FloatArray(3),
    val poses: FloatArray = FloatArray(69),
    val shapes: FloatArray = FloatArray(10)
) {
    init {
        require(rh.size == 3) { "rh must have length 3, got ${rh.size}" }
        require(th.size == 3) { "th must have length 3, got ${th.size}" }
        require(poses.size == NUM_BODY_POSES || poses.size == NUM_FULL_POSES) {
            "poses must have length $NUM_BODY_POSES (23*3) or $NUM_FULL_POSES (24*3), got ${poses.size}"
        }
        require(shapes.size == NUM_SHAPES) { "shapes must have length $NUM_SHAPES, got ${shapes.size}" }
    }

    /**
     * Returns a deep copy of this [SmplParams] instance with cloned parameter arrays.
     */
    fun copyParams(): SmplParams = SmplParams(
        id = id,
        rh = rh.copyOf(),
        th = th.copyOf(),
        poses = poses.copyOf(),
        shapes = shapes.copyOf()
    )

    /**
     * Returns a 72-element axis-angle pose array (24 joints * 3).
     * When [poses] has 69 elements, prepends a zero root rotation `[0, 0, 0]`.
     */
    fun fullPoses72(): FloatArray {
        if (poses.size == NUM_FULL_POSES) return poses.copyOf()
        val out = FloatArray(NUM_FULL_POSES)
        poses.copyInto(out, destinationOffset = 3)
        return out
    }

    /**
     * Serializes parameters into EasyMocap's standard dictionary/JSON structure:
     * `id`, `Rh` (1x3), `Th` (1x3), `poses` (1x69 or 1x72), `shapes` (1x10).
     */
    fun toEasyMocapMap(): Map<String, Any> = linkedMapOf(
        "id" to id,
        "Rh" to listOf(rh.toList()),
        "Th" to listOf(th.toList()),
        "poses" to listOf(poses.toList()),
        "shapes" to listOf(shapes.toList())
    )

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is SmplParams) return false
        return id == other.id &&
            rh.contentEquals(other.rh) &&
            th.contentEquals(other.th) &&
            poses.contentEquals(other.poses) &&
            shapes.contentEquals(other.shapes)
    }

    override fun hashCode(): Int {
        var result = id
        result = 31 * result + rh.contentHashCode()
        result = 31 * result + th.contentHashCode()
        result = 31 * result + poses.contentHashCode()
        result = 31 * result + shapes.contentHashCode()
        return result
    }

    companion object {
        const val NUM_BODY_POSES = 69
        const val NUM_FULL_POSES = 72
        const val NUM_SHAPES = 10

        /**
         * Merges a sequence of per-frame [SmplParams], optionally averaging `shapes` across frames
         * (mirroring `merge_params(..., share_shape=True)` in `body_param.py`).
         */
        fun mergeParams(
            paramList: List<SmplParams>,
            shareShape: Boolean = true
        ): List<SmplParams> {
            if (paramList.isEmpty()) return emptyList()
            if (!shareShape) return paramList.map { it.copyParams() }

            val meanShapes = FloatArray(NUM_SHAPES)
            for (p in paramList) {
                for (i in 0 until NUM_SHAPES) {
                    meanShapes[i] += p.shapes[i]
                }
            }
            val invCount = 1f / paramList.size.toFloat()
            for (i in 0 until NUM_SHAPES) {
                meanShapes[i] *= invCount
            }

            return paramList.map { p ->
                SmplParams(
                    id = p.id,
                    rh = p.rh.copyOf(),
                    th = p.th.copyOf(),
                    poses = p.poses.copyOf(),
                    shapes = meanShapes.copyOf()
                )
            }
        }

        /**
         * Selects a single frame from a sequence of [SmplParams] (mirroring `select_nf` in `body_param.py`).
         */
        fun selectFrame(paramList: List<SmplParams>, frameIndex: Int): SmplParams {
            require(frameIndex in paramList.indices) {
                "frameIndex $frameIndex out of bounds for size ${paramList.size}"
            }
            return paramList[frameIndex].copyParams()
        }
    }
}
