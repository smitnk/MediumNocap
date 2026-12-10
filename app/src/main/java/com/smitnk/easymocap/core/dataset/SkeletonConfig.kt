package com.smitnk.easymocap.core.dataset

import kotlin.math.min

/**
 * Describes a skeleton topology: joint count, kinematic bone edges, joint names,
 * and canonical reference indices for head, neck, and hip center.
 *
 * Note: For formats without an explicit Neck or MidHip joint (such as COCO and MEDIAPIPE33),
 * [neckJointIndex] and [hipCenterIndex] are `-1`.
 */
data class SkeletonTopology(
    val bodyType: BodyType,
    val nJoints: Int,
    val kintree: List<Pair<Int, Int>>,
    val jointNames: List<String>,
    val headJointIndex: Int,
    val neckJointIndex: Int,
    val hipCenterIndex: Int
)

/**
 * Faithful Kotlin port of EasyMocap's `easymocap/dataset/config.py` (`CONFIG`)
 * and `easymocap/estimator/mediapipe_wrapper.py` (MediaPipe-33 -> Body25 mapping),
 * plus Body25 -> SMPL-24 conversion and neutral 1.72m T-pose generation.
 */
object SkeletonConfig {

    /**
     * Exact MediaPipe-33 index table for OpenPose Body25 from `easymocap/estimator/mediapipe_wrapper.py`:
     * `openpose25_in_33 = [0, 0, 12, 14, 16, 11, 13, 15, 0, 24, 26, 28, 23, 25, 27, 5, 2, 8, 7, 31, 31, 29, 32, 32, 30]`
     * Indices 1 (Neck) and 8 (MidHip) are overwritten by midpoints of shoulders and hips respectively.
     */
    private val OPENPOSE25_IN_MEDIAPIPE33 = intArrayOf(
        0, 0, 12, 14, 16, 11, 13, 15, 0, 24, 26, 28, 23, 25, 27,
        5, 2, 8, 7, 31, 31, 29, 32, 32, 30
    )

    /**
     * Exact COCO-17 index table inside Body25 from `easymocap/dataset/config.py`:
     * `COCO17_IN_BODY25 = [0, 16, 15, 18, 17, 5, 2, 6, 3, 7, 4, 12, 9, 13, 10, 14, 11]`
     */
    private val COCO17_IN_BODY25 = intArrayOf(
        0, 16, 15, 18, 17, 5, 2, 6, 3, 7, 4, 12, 9, 13, 10, 14, 11
    )

    private val BODY25_JOINT_NAMES = listOf(
        "Nose", "Neck", "RShoulder", "RElbow", "RWrist",
        "LShoulder", "LElbow", "LWrist", "MidHip", "RHip",
        "RKnee", "RAnkle", "LHip", "LKnee", "LAnkle",
        "REye", "LEye", "REar", "LEar", "LBigToe",
        "LSmallToe", "LHeel", "RBigToe", "RSmallToe", "RHeel"
    )

    private val BODY25_KINTREE = listOf(
        1 to 0,
        2 to 1,
        3 to 2,
        4 to 3,
        5 to 1,
        6 to 5,
        7 to 6,
        8 to 1,
        9 to 8,
        10 to 9,
        11 to 10,
        12 to 8,
        13 to 12,
        14 to 13,
        15 to 0,
        16 to 0,
        17 to 15,
        18 to 16,
        19 to 14,
        20 to 19,
        21 to 14,
        22 to 11,
        23 to 22,
        24 to 11
    )

    private val BODY15_KINTREE = listOf(
        1 to 0,
        2 to 1,
        3 to 2,
        4 to 3,
        5 to 1,
        6 to 5,
        7 to 6,
        8 to 1,
        9 to 8,
        10 to 9,
        11 to 10,
        12 to 8,
        13 to 12,
        14 to 13
    )

    private val COCO_JOINT_NAMES = listOf(
        "Nose", "LEye", "REye", "LEar", "REar",
        "LShoulder", "RShoulder", "LElbow", "RElbow",
        "LWrist", "RWrist", "LHip", "RHip",
        "LKnee", "RKnee", "LAnkle", "RAnkle"
    )

    private val COCO_KINTREE = listOf(
        0 to 1, 0 to 2, 1 to 3, 2 to 4, 0 to 5, 0 to 6,
        5 to 6, 5 to 7, 6 to 8, 7 to 9, 8 to 10, 5 to 11,
        5 to 12, 11 to 12, 11 to 13, 12 to 14, 13 to 15, 14 to 16
    )

    private val MPII_JOINT_NAMES = listOf(
        "rank", "rkne", "rhip", "lhip", "lkne", "lank",
        "pelv", "thrx", "neck", "head",
        "rwri", "relb", "rsho", "lsho", "lelb", "lwri"
    )

    private val MPII_KINTREE = listOf(
        0 to 1, 1 to 2, 3 to 4, 4 to 5, 2 to 6, 3 to 6,
        6 to 7, 7 to 8, 8 to 9, 10 to 11, 11 to 12,
        7 to 12, 7 to 13, 13 to 14, 14 to 15
    )

    private val SMPL_JOINT_NAMES = listOf(
        "MidHip",      // 0
        "LUpLeg",      // 1
        "RUpLeg",      // 2
        "spine",       // 3
        "LLeg",        // 4
        "RLeg",        // 5
        "spine1",      // 6
        "LFoot",       // 7
        "RFoot",       // 8
        "spine2",      // 9
        "LToeBase",    // 10
        "RToeBase",    // 11
        "neck",        // 12
        "LShoulder",   // 13
        "RShoulder",   // 14
        "head",        // 15
        "LArm",        // 16
        "RArm",        // 17
        "LForeArm",    // 18
        "RForeArm",    // 19
        "LHand",       // 20
        "RHand",       // 21
        "LHandIndex1", // 22
        "RHandIndex1"  // 23
    )

    private val SMPL_KINTREE = listOf(
        0 to 1,
        0 to 2,
        0 to 3,
        1 to 4,
        2 to 5,
        3 to 6,
        4 to 7,
        5 to 8,
        6 to 9,
        7 to 10,
        8 to 11,
        9 to 12,
        9 to 13,
        9 to 14,
        12 to 15,
        13 to 16,
        14 to 17,
        16 to 18,
        17 to 19,
        18 to 20,
        19 to 21,
        20 to 22,
        21 to 23
    )

    private val SMPLH_JOINT_NAMES = SMPL_JOINT_NAMES.subList(0, 22) + listOf(
        "LIndex1", "LIndex2", "LIndex3",
        "LMiddle1", "LMiddle2", "LMiddle3",
        "LPinky1", "LPinky2", "LPinky3",
        "LRing1", "LRing2", "LRing3",
        "LThumb1", "LThumb2", "LThumb3",
        "RIndex1", "RIndex2", "RIndex3",
        "RMiddle1", "RMiddle2", "RMiddle3",
        "RPinky1", "RPinky2", "RPinky3",
        "RRing1", "RRing2", "RRing3",
        "RThumb1", "RThumb2", "RThumb3"
    )

    private val SMPLH_KINTREE = listOf(
        1 to 0, 2 to 0, 3 to 0, 4 to 1, 5 to 2, 6 to 3, 7 to 4, 8 to 5,
        9 to 6, 10 to 7, 11 to 8, 12 to 9, 13 to 9, 14 to 9, 15 to 12,
        16 to 13, 17 to 14, 18 to 16, 19 to 17, 20 to 18, 21 to 19,
        22 to 20, 23 to 22, 24 to 23,
        25 to 20, 26 to 25, 27 to 26,
        28 to 20, 29 to 28, 30 to 29,
        31 to 20, 32 to 31, 33 to 32,
        34 to 20, 35 to 34, 36 to 35,
        37 to 21, 38 to 37, 39 to 38,
        40 to 21, 41 to 40, 42 to 41,
        43 to 21, 44 to 43, 45 to 44,
        46 to 21, 47 to 46, 48 to 47,
        49 to 21, 50 to 49, 51 to 50
    )

    private val MEDIAPIPE33_JOINT_NAMES = listOf(
        "Nose", "LEyeInner", "LEye", "LEyeOuter",
        "REyeInner", "REye", "REyeOuter",
        "LEar", "REar", "MouthLeft", "MouthRight",
        "LShoulder", "RShoulder", "LElbow", "RElbow",
        "LWrist", "RWrist", "LPinky", "RPinky",
        "LIndex", "RIndex", "LThumb", "RThumb",
        "LHip", "RHip", "LKnee", "RKnee",
        "LAnkle", "RAnkle", "LHeel", "RHeel",
        "LFootIndex", "RFootIndex"
    )

    private val MEDIAPIPE33_KINTREE = listOf(
        0 to 1, 0 to 4, 1 to 2, 2 to 3, 3 to 7,
        4 to 5, 5 to 6, 6 to 8, 9 to 10,
        11 to 12, 11 to 13, 11 to 23, 12 to 14, 12 to 24,
        13 to 15, 14 to 16,
        15 to 17, 15 to 19, 15 to 21,
        16 to 18, 16 to 20, 16 to 22,
        17 to 19, 18 to 20,
        23 to 24, 23 to 25, 24 to 26,
        25 to 27, 26 to 28,
        27 to 29, 27 to 31, 28 to 30, 28 to 32,
        29 to 31, 30 to 32
    )

    private val TOPOLOGIES: Map<BodyType, SkeletonTopology> = mapOf(
        BodyType.BODY25 to SkeletonTopology(
            bodyType = BodyType.BODY25,
            nJoints = 25,
            kintree = BODY25_KINTREE,
            jointNames = BODY25_JOINT_NAMES,
            headJointIndex = 0,
            neckJointIndex = 1,
            hipCenterIndex = 8
        ),
        BodyType.BODY15 to SkeletonTopology(
            bodyType = BodyType.BODY15,
            nJoints = 15,
            kintree = BODY15_KINTREE,
            jointNames = BODY25_JOINT_NAMES.subList(0, 15),
            headJointIndex = 0,
            neckJointIndex = 1,
            hipCenterIndex = 8
        ),
        BodyType.COCO to SkeletonTopology(
            bodyType = BodyType.COCO,
            nJoints = 17,
            kintree = COCO_KINTREE,
            jointNames = COCO_JOINT_NAMES,
            headJointIndex = 0,
            neckJointIndex = -1,
            hipCenterIndex = -1
        ),
        BodyType.MPII to SkeletonTopology(
            bodyType = BodyType.MPII,
            nJoints = 16,
            kintree = MPII_KINTREE,
            jointNames = MPII_JOINT_NAMES,
            headJointIndex = 9,
            neckJointIndex = 8,
            hipCenterIndex = 6
        ),
        BodyType.SMPL to SkeletonTopology(
            bodyType = BodyType.SMPL,
            nJoints = 24,
            kintree = SMPL_KINTREE,
            jointNames = SMPL_JOINT_NAMES,
            headJointIndex = 15,
            neckJointIndex = 12,
            hipCenterIndex = 0
        ),
        BodyType.SMPLH to SkeletonTopology(
            bodyType = BodyType.SMPLH,
            nJoints = 52,
            kintree = SMPLH_KINTREE,
            jointNames = SMPLH_JOINT_NAMES,
            headJointIndex = 15,
            neckJointIndex = 12,
            hipCenterIndex = 0
        ),
        BodyType.MEDIAPIPE33 to SkeletonTopology(
            bodyType = BodyType.MEDIAPIPE33,
            nJoints = 33,
            kintree = MEDIAPIPE33_KINTREE,
            jointNames = MEDIAPIPE33_JOINT_NAMES,
            headJointIndex = 0,
            neckJointIndex = -1,
            hipCenterIndex = -1
        )
    )

    /**
     * Returns the exact [SkeletonTopology] for [bodyType].
     */
    fun getTopology(bodyType: BodyType): SkeletonTopology =
        TOPOLOGIES.getValue(bodyType)

    /**
     * Converts MediaPipe Pose 33-landmark 2D keypoints to OpenPose Body25 2D keypoints,
     * faithfully matching `easymocap/estimator/mediapipe_wrapper.py`:
     * - Neck (1) = midpoint(RShoulder [2], LShoulder [5]), confidence = min(conf[2], conf[5])
     * - MidHip (8) = midpoint(RHip [9], LHip [12]), confidence = min(conf[9], conf[12])
     */
    fun mediaPipe33ToBody25(mp: List<Keypoint2D>): List<Keypoint2D> {
        require(mp.size >= 33) { "Expected at least 33 MediaPipe 2D keypoints, got ${mp.size}" }
        val out = MutableList(25) { idx -> mp[OPENPOSE25_IN_MEDIAPIPE33[idx]] }

        val rHip = out[9]
        val lHip = out[12]
        out[8] = Keypoint2D(
            x = (rHip.x + lHip.x) * 0.5f,
            y = (rHip.y + lHip.y) * 0.5f,
            confidence = min(rHip.confidence, lHip.confidence)
        )

        val rShoulder = out[2]
        val lShoulder = out[5]
        out[1] = Keypoint2D(
            x = (rShoulder.x + lShoulder.x) * 0.5f,
            y = (rShoulder.y + lShoulder.y) * 0.5f,
            confidence = min(rShoulder.confidence, lShoulder.confidence)
        )

        return out
    }

    /**
     * Converts MediaPipe Pose 33-landmark 3D keypoints to OpenPose Body25 3D keypoints,
     * applying the exact same index mapping and Neck / MidHip midpoint computation in 3D.
     */
    fun mediaPipe33ToBody25_3D(mp: List<Keypoint3D>): List<Keypoint3D> {
        require(mp.size >= 33) { "Expected at least 33 MediaPipe 3D keypoints, got ${mp.size}" }
        val out = MutableList(25) { idx -> mp[OPENPOSE25_IN_MEDIAPIPE33[idx]] }

        val rHip = out[9]
        val lHip = out[12]
        out[8] = Keypoint3D(
            x = (rHip.x + lHip.x) * 0.5f,
            y = (rHip.y + lHip.y) * 0.5f,
            z = (rHip.z + lHip.z) * 0.5f,
            confidence = min(rHip.confidence, lHip.confidence)
        )

        val rShoulder = out[2]
        val lShoulder = out[5]
        out[1] = Keypoint3D(
            x = (rShoulder.x + lShoulder.x) * 0.5f,
            y = (rShoulder.y + lShoulder.y) * 0.5f,
            z = (rShoulder.z + lShoulder.z) * 0.5f,
            confidence = min(rShoulder.confidence, lShoulder.confidence)
        )

        return out
    }

    /**
     * Maps OpenPose Body25 3D keypoints to SMPL 24-joint order (`CONFIG['smpl']`):
     * - Direct joint correspondences for pelvis, hips, knees, ankles, toes, neck, head, arms, wrists
     * - Interpolated spine (`spine`, `spine1`, `spine2`) along MidHip -> Neck
     * - Interpolated collar joints (`LShoulder`, `RShoulder`) midway between Neck and shoulder sockets
     * - Extrapolated hand index knuckles (`LHandIndex1`, `RHandIndex1`) along forearm direction
     */
    fun body25ToSmpl24(body25: List<Keypoint3D>): List<Keypoint3D> {
        require(body25.size >= 25) { "Expected at least 25 Body25 3D keypoints, got ${body25.size}" }

        val nose = body25[0]
        val neck = body25[1]
        val rShoulder = body25[2]
        val rElbow = body25[3]
        val rWrist = body25[4]
        val lShoulder = body25[5]
        val lElbow = body25[6]
        val lWrist = body25[7]
        val midHip = body25[8]
        val rHip = body25[9]
        val rKnee = body25[10]
        val rAnkle = body25[11]
        val lHip = body25[12]
        val lKnee = body25[13]
        val lAnkle = body25[14]
        val lBigToe = body25[19]
        val rBigToe = body25[22]

        return listOf(
            midHip,                              // 0: MidHip
            lHip,                                // 1: LUpLeg
            rHip,                                // 2: RUpLeg
            lerp3D(midHip, neck, 0.25f),         // 3: spine
            lKnee,                               // 4: LLeg
            rKnee,                               // 5: RLeg
            lerp3D(midHip, neck, 0.50f),         // 6: spine1
            lAnkle,                              // 7: LFoot
            rAnkle,                              // 8: RFoot
            lerp3D(midHip, neck, 0.75f),         // 9: spine2
            lBigToe,                             // 10: LToeBase
            rBigToe,                             // 11: RToeBase
            neck,                                // 12: neck
            lerp3D(neck, lShoulder, 0.50f),      // 13: LShoulder (collar)
            lerp3D(neck, rShoulder, 0.50f),      // 14: RShoulder (collar)
            nose,                                // 15: head
            lShoulder,                           // 16: LArm
            rShoulder,                           // 17: RArm
            lElbow,                              // 18: LForeArm
            rElbow,                              // 19: RForeArm
            lWrist,                              // 20: LHand
            rWrist,                              // 21: RHand
            extrapolateHand(lElbow, lWrist),     // 22: LHandIndex1
            extrapolateHand(rElbow, rWrist)      // 23: RHandIndex1
        )
    }

    fun <T> body25ToCoco17(body25: List<T>): List<T> = COCO17_IN_BODY25.map(body25::get)

    /**
     * Generates an anatomically scaled neutral standing T-pose (~1.72m tall, Y-up, facing +Z,
     * feet resting at y = 0.0m, bone lengths derived from EasyMocap `CONFIG['body25']['skeleton']`).
     */
    fun generateNeutralTPose3D(bodyType: BodyType = BodyType.BODY25): List<Keypoint3D> {
        val body25 = generateBody25TPose3D()
        return when (bodyType) {
            BodyType.BODY25 -> body25
            BodyType.BODY15 -> body25.subList(0, 15)
            BodyType.COCO -> COCO17_IN_BODY25.map { body25[it] }
            BodyType.SMPL -> body25ToSmpl24(body25)
            BodyType.SMPLH -> generateSmplhTPose3D(body25ToSmpl24(body25))
            BodyType.MPII -> generateMpiiTPose3D(body25)
            BodyType.MEDIAPIPE33 -> generateMediaPipe33TPose3D(body25)
        }
    }

    private fun generateBody25TPose3D(): List<Keypoint3D> {
        // Y-up, +X = subject's left, -X = subject's right, +Z = forward.
        // Proportions follow EasyMocap's mean limb lengths in meters for a 1.72m adult.
        return listOf(
            Keypoint3D(0.000f, 1.625f, 0.080f),  // 0: Nose (crown at ~1.72m)
            Keypoint3D(0.000f, 1.403f, 0.000f),  // 1: Neck
            Keypoint3D(-0.145f, 1.403f, 0.000f), // 2: RShoulder
            Keypoint3D(-0.428f, 1.403f, 0.000f), // 3: RElbow
            Keypoint3D(-0.686f, 1.403f, 0.000f), // 4: RWrist
            Keypoint3D(0.145f, 1.403f, 0.000f),  // 5: LShoulder
            Keypoint3D(0.426f, 1.403f, 0.000f),  // 6: LElbow
            Keypoint3D(0.684f, 1.403f, 0.000f),  // 7: LWrist
            Keypoint3D(0.000f, 0.920f, 0.000f),  // 8: MidHip
            Keypoint3D(-0.106f, 0.920f, 0.000f), // 9: RHip
            Keypoint3D(-0.106f, 0.482f, 0.000f), // 10: RKnee
            Keypoint3D(-0.106f, 0.076f, 0.000f), // 11: RAnkle
            Keypoint3D(0.106f, 0.920f, 0.000f),  // 12: LHip
            Keypoint3D(0.106f, 0.482f, 0.000f),  // 13: LKnee
            Keypoint3D(0.106f, 0.074f, 0.000f),  // 14: LAnkle
            Keypoint3D(-0.032f, 1.655f, 0.065f), // 15: REye
            Keypoint3D(0.032f, 1.655f, 0.065f),  // 16: LEye
            Keypoint3D(-0.085f, 1.645f, -0.010f),// 17: REar
            Keypoint3D(0.085f, 1.645f, -0.010f), // 18: LEar
            Keypoint3D(0.106f, 0.000f, 0.165f),  // 19: LBigToe
            Keypoint3D(0.142f, 0.000f, 0.150f),  // 20: LSmallToe
            Keypoint3D(0.106f, 0.000f, -0.044f), // 21: LHeel
            Keypoint3D(-0.106f, 0.000f, 0.165f), // 22: RBigToe
            Keypoint3D(-0.142f, 0.000f, 0.150f), // 23: RSmallToe
            Keypoint3D(-0.106f, 0.000f, -0.044f) // 24: RHeel
        )
    }

    private fun generateMpiiTPose3D(body25: List<Keypoint3D>): List<Keypoint3D> {
        val neck = body25[1]
        val midHip = body25[8]
        val thorax = lerp3D(midHip, neck, 0.85f)
        val upperNeck = lerp3D(neck, body25[0], 0.35f)
        val headTop = Keypoint3D(0.0f, 1.720f, 0.0f)
        return listOf(
            body25[11], // 0: rank
            body25[10], // 1: rkne
            body25[9],  // 2: rhip
            body25[12], // 3: lhip
            body25[13], // 4: lkne
            body25[14], // 5: lank
            midHip,     // 6: pelv
            thorax,     // 7: thrx
            upperNeck,  // 8: neck
            headTop,    // 9: head
            body25[4],  // 10: rwri
            body25[3],  // 11: relb
            body25[2],  // 12: rsho
            body25[5],  // 13: lsho
            body25[6],  // 14: lelb
            body25[7]   // 15: lwri
        )
    }

    private fun generateSmplhTPose3D(smpl24: List<Keypoint3D>): List<Keypoint3D> {
        val base22 = smpl24.subList(0, 22)
        val lWrist = base22[20]
        val rWrist = base22[21]
        val leftFingers = buildList {
            val zOffsets = floatArrayOf(0.025f, 0.008f, -0.028f, -0.010f, 0.040f)
            for (zOff in zOffsets) {
                add(Keypoint3D(lWrist.x + 0.08f, lWrist.y, lWrist.z + zOff))
                add(Keypoint3D(lWrist.x + 0.115f, lWrist.y, lWrist.z + zOff))
                add(Keypoint3D(lWrist.x + 0.140f, lWrist.y, lWrist.z + zOff))
            }
        }
        val rightFingers = buildList {
            val zOffsets = floatArrayOf(0.025f, 0.008f, -0.028f, -0.010f, 0.040f)
            for (zOff in zOffsets) {
                add(Keypoint3D(rWrist.x - 0.08f, rWrist.y, rWrist.z + zOff))
                add(Keypoint3D(rWrist.x - 0.115f, rWrist.y, rWrist.z + zOff))
                add(Keypoint3D(rWrist.x - 0.140f, rWrist.y, rWrist.z + zOff))
            }
        }
        return base22 + leftFingers + rightFingers
    }

    private fun generateMediaPipe33TPose3D(body25: List<Keypoint3D>): List<Keypoint3D> {
        val lWrist = body25[7]
        val rWrist = body25[4]
        return listOf(
            body25[0],                                              // 0: Nose
            Keypoint3D(0.020f, 1.655f, 0.068f),                     // 1: LEyeInner
            body25[16],                                             // 2: LEye
            Keypoint3D(0.045f, 1.655f, 0.060f),                     // 3: LEyeOuter
            Keypoint3D(-0.020f, 1.655f, 0.068f),                    // 4: REyeInner
            body25[15],                                             // 5: REye
            Keypoint3D(-0.045f, 1.655f, 0.060f),                    // 6: REyeOuter
            body25[18],                                             // 7: LEar
            body25[17],                                             // 8: REar
            Keypoint3D(0.022f, 1.585f, 0.072f),                     // 9: MouthLeft
            Keypoint3D(-0.022f, 1.585f, 0.072f),                    // 10: MouthRight
            body25[5],                                              // 11: LShoulder
            body25[2],                                              // 12: RShoulder
            body25[6],                                              // 13: LElbow
            body25[3],                                              // 14: RElbow
            lWrist,                                                 // 15: LWrist
            rWrist,                                                 // 16: RWrist
            Keypoint3D(lWrist.x + 0.08f, lWrist.y, lWrist.z - 0.025f), // 17: LPinky
            Keypoint3D(rWrist.x - 0.08f, rWrist.y, rWrist.z - 0.025f), // 18: RPinky
            Keypoint3D(lWrist.x + 0.09f, lWrist.y, lWrist.z + 0.020f), // 19: LIndex
            Keypoint3D(rWrist.x - 0.09f, rWrist.y, rWrist.z + 0.020f), // 20: RIndex
            Keypoint3D(lWrist.x + 0.04f, lWrist.y, lWrist.z + 0.045f), // 21: LThumb
            Keypoint3D(rWrist.x - 0.04f, rWrist.y, rWrist.z + 0.045f), // 22: RThumb
            body25[12],                                             // 23: LHip
            body25[9],                                              // 24: RHip
            body25[13],                                             // 25: LKnee
            body25[10],                                             // 26: RKnee
            body25[14],                                             // 27: LAnkle
            body25[11],                                             // 28: RAnkle
            body25[21],                                             // 29: LHeel
            body25[24],                                             // 30: RHeel
            body25[19],                                             // 31: LFootIndex
            body25[22]                                              // 32: RFootIndex
        )
    }

    private fun lerp3D(a: Keypoint3D, b: Keypoint3D, t: Float): Keypoint3D =
        Keypoint3D(
            x = a.x + (b.x - a.x) * t,
            y = a.y + (b.y - a.y) * t,
            z = a.z + (b.z - a.z) * t,
            confidence = min(a.confidence, b.confidence)
        )

    private fun extrapolateHand(elbow: Keypoint3D, wrist: Keypoint3D): Keypoint3D {
        val scale = 0.30f
        return Keypoint3D(
            x = wrist.x + (wrist.x - elbow.x) * scale,
            y = wrist.y + (wrist.y - elbow.y) * scale,
            z = wrist.z + (wrist.z - elbow.z) * scale,
            confidence = min(elbow.confidence, wrist.confidence)
        )
    }
}
