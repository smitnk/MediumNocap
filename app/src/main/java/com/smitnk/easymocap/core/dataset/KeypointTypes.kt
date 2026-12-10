package com.smitnk.easymocap.core.dataset

/**
 * 2D keypoint in image pixel or normalized coordinates with detection confidence.
 */
data class Keypoint2D(
    val x: Float,
    val y: Float,
    val confidence: Float = 1f
)

/**
 * 3D keypoint in world/camera metric coordinates (meters) with confidence.
 */
data class Keypoint3D(
    val x: Float,
    val y: Float,
    val z: Float,
    val confidence: Float = 1f
)

/**
 * Skeleton keypoint format identifiers corresponding to EasyMocap's `dataset/config.py`.
 */
enum class BodyType(val id: String) {
    BODY25("body25"),
    BODY15("body15"),
    COCO("coco"),
    MPII("mpii"),
    SMPL("smpl"),
    SMPLH("smplh"),
    MEDIAPIPE33("mediapipe33")
}

/**
 * Detected 2D skeleton and bounding box for a single person.
 *
 * @property personId Tracked person identifier.
 * @property bbox Bounding box array `[xMin, yMin, xMax, yMax, score]` (or 4-element `[xMin, yMin, xMax, yMax]`).
 * @property keypoints Ordered list of 2D joints matching [bodyType].
 * @property bodyType Skeleton topology format of [keypoints].
 */
data class PersonKeypoints2D(
    val personId: Int,
    val bbox: FloatArray,
    val keypoints: List<Keypoint2D>,
    val bodyType: BodyType = BodyType.BODY25
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is PersonKeypoints2D) return false
        return personId == other.personId &&
            bbox.contentEquals(other.bbox) &&
            keypoints == other.keypoints &&
            bodyType == other.bodyType
    }

    override fun hashCode(): Int {
        var result = personId
        result = 31 * result + bbox.contentHashCode()
        result = 31 * result + keypoints.hashCode()
        result = 31 * result + bodyType.hashCode()
        return result
    }
}

/**
 * Reconstructed or estimated 3D skeleton for a single person.
 *
 * @property personId Tracked person identifier.
 * @property keypoints Ordered list of 3D joints matching [bodyType].
 * @property bodyType Skeleton topology format of [keypoints].
 */
data class PersonKeypoints3D(
    val personId: Int,
    val keypoints: List<Keypoint3D>,
    val bodyType: BodyType = BodyType.BODY25
)
