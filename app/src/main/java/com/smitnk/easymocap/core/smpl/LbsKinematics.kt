package com.smitnk.easymocap.core.smpl

import com.smitnk.easymocap.core.math.Mat3
import com.smitnk.easymocap.core.math.Mat4
import com.smitnk.easymocap.core.math.Rodrigues
import com.smitnk.easymocap.core.math.Vec3

/**
 * Exact SMPL 24-joint Linear Blend Skinning (LBS) forward kinematics,
 * faithfully porting `batch_rigid_transform` and `lbs` from EasyMocap's `easymocap/smplmodel/lbs.py`.
 */
object LbsKinematics {

    const val NUM_SMPL_JOINTS = 24

    /**
     * Standard 24-joint SMPL kinematic tree parent indices (`kintree_table[0]`, with root parent = -1).
     */
    val SMPL_PARENTS: IntArray = intArrayOf(
        -1, 0, 0, 0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 9, 9, 12, 13, 14, 16, 17, 18, 19, 20, 21
    )

    /**
     * Runs the exact SMPL 24-joint hierarchical forward kinematic chain using [Rodrigues.rodrigues].
     *
     * Matches `lbs.batch_rigid_transform` followed by EasyMocap's global orientation `Rh` and
     * global translation `Th` (`R_global * p + Th` in `body_model.py`).
     *
     * @param restJoints 24 rest-pose 3D joint positions in meters.
     * @param rh Global root orientation axis-angle vector in radians.
     * @param th Global root translation vector in meters.
     * @param bodyPoses Axis-angle joint rotations: 69 floats (23 non-root joints, joints 1..23)
     *   or 72 floats (24 joints including root joint 0 at indices 0..2).
     * @return Pair of `(posedJoints, worldTransforms)` with 24 posed 3D joint positions and
     *   24 world-space 4x4 homogeneous transform matrices.
     */
    fun forwardKinematics(
        restJoints: List<Vec3>,
        rh: Vec3,
        th: Vec3,
        bodyPoses: FloatArray
    ): Pair<List<Vec3>, List<Mat4>> {
        require(restJoints.size == NUM_SMPL_JOINTS) {
            "Expected $NUM_SMPL_JOINTS rest joints, got ${restJoints.size}"
        }
        require(bodyPoses.size == 69 || bodyPoses.size >= 72) {
            "Expected bodyPoses length 69 (23*3) or >= 72 (24*3), got ${bodyPoses.size}"
        }

        val rotMats = poseRotations(bodyPoses)
        val localChain = jointTransformChain(restJoints, rotMats, SMPL_PARENTS)
        val globalTransform = Mat4.fromRt(Rodrigues.rodrigues(rh), th)
        val worldTransforms = localChain.map { globalTransform * it }
        return Pair(worldTransforms.map { it.translation() }, worldTransforms)
    }

    internal fun poseRotations(bodyPoses: FloatArray): Array<Mat3> {
        val hasRootInPoses = bodyPoses.size >= 72
        return Array(NUM_SMPL_JOINTS) { j ->
            if (j == 0) {
                if (hasRootInPoses) {
                    Rodrigues.rodrigues(Vec3(bodyPoses[0], bodyPoses[1], bodyPoses[2]))
                } else {
                    Mat3.identity()
                }
            } else {
                val base = if (hasRootInPoses) j * 3 else (j - 1) * 3
                Rodrigues.rodrigues(Vec3(bodyPoses[base], bodyPoses[base + 1], bodyPoses[base + 2]))
            }
        }
    }

    internal fun jointTransformChain(
        restJoints: List<Vec3>,
        rotations: Array<Mat3>,
        parents: IntArray
    ): List<Mat4> {
        val localChain = ArrayList<Mat4>(NUM_SMPL_JOINTS)
        for (i in 0 until NUM_SMPL_JOINTS) {
            val parent = parents[i]
            val relOffset = if (parent < 0) {
                restJoints[i]
            } else {
                restJoints[i] - restJoints[parent]
            }
            val localMat = Mat4.fromRt(rotations[i], relOffset)
            val accum = if (parent < 0) {
                localMat
            } else {
                localChain[parent] * localMat
            }
            localChain.add(accum)
        }
        return localChain
    }

    /**
     * Computes LBS relative skinning matrices `A[i] = worldTransforms[i] * T(-restJoints[i])`,
     * matching `rel_transforms` in EasyMocap's `lbs.batch_rigid_transform`.
     */
    fun computeSkinningTransforms(
        restJoints: List<Vec3>,
        worldTransforms: List<Mat4>
    ): List<Mat4> {
        require(restJoints.size == NUM_SMPL_JOINTS && worldTransforms.size == NUM_SMPL_JOINTS) {
            "Expected $NUM_SMPL_JOINTS joints and transforms, got ${restJoints.size} and ${worldTransforms.size}"
        }
        return List(NUM_SMPL_JOINTS) { i ->
            val w = worldTransforms[i]
            val j = restJoints[i]
            // Subtract R_world * J_rest from the translation column (equivalent to W * [I | -J; 0 | 1])
            val rx = (w[0, 0].toDouble() * j.x + w[0, 1].toDouble() * j.y + w[0, 2].toDouble() * j.z).toFloat()
            val ry = (w[1, 0].toDouble() * j.x + w[1, 1].toDouble() * j.y + w[1, 2].toDouble() * j.z).toFloat()
            val rz = (w[2, 0].toDouble() * j.x + w[2, 1].toDouble() * j.y + w[2, 2].toDouble() * j.z).toFloat()
            val out = w.data.copyOf()
            out[3] -= rx
            out[7] -= ry
            out[11] -= rz
            Mat4(out)
        }
    }

    /**
     * Applies Linear Blend Skinning (LBS) to [restVertices] (flat `[x0, y0, z0, ...]`) using
     * per-vertex joint influence indices and weights (stride = [influencesPerVertex]).
     */
    fun linearBlendSkinning(
        restVertices: FloatArray,
        skinningTransforms: List<Mat4>,
        skinJointIndices: IntArray,
        skinJointWeights: FloatArray,
        influencesPerVertex: Int
    ): FloatArray = linearBlendSkinning(
        restVertices, skinningTransforms, skinJointWeights, influencesPerVertex, skinJointIndices
    )

    internal fun linearBlendSkinning(
        restVertices: FloatArray,
        skinningTransforms: List<Mat4>,
        denseJointWeights: FloatArray
    ): FloatArray = linearBlendSkinning(
        restVertices, skinningTransforms, denseJointWeights, NUM_SMPL_JOINTS, null
    )

    private fun linearBlendSkinning(
        restVertices: FloatArray,
        skinningTransforms: List<Mat4>,
        skinJointWeights: FloatArray,
        influencesPerVertex: Int,
        skinJointIndices: IntArray?
    ): FloatArray {
        require(restVertices.size % 3 == 0) { "restVertices length must be a multiple of 3" }
        val numVerts = restVertices.size / 3
        require(skinJointIndices == null || skinJointIndices.size == numVerts * influencesPerVertex) {
            "skinJointIndices length (${skinJointIndices?.size}) != numVerts * influencesPerVertex (${numVerts * influencesPerVertex})"
        }
        require(skinJointWeights.size == numVerts * influencesPerVertex) {
            "skinJointWeights length (${skinJointWeights.size}) != numVerts * influencesPerVertex (${numVerts * influencesPerVertex})"
        }

        val out = FloatArray(restVertices.size)
        for (v in 0 until numVerts) {
            val vx = restVertices[v * 3].toDouble()
            val vy = restVertices[v * 3 + 1].toDouble()
            val vz = restVertices[v * 3 + 2].toDouble()

            var px = 0.0
            var py = 0.0
            var pz = 0.0

            val wBase = v * influencesPerVertex
            for (k in 0 until influencesPerVertex) {
                val weight = skinJointWeights[wBase + k].toDouble()
                if (weight == 0.0) continue
                val joint = skinJointIndices?.get(wBase + k) ?: k
                val m = skinningTransforms[joint].data
                px += weight * (m[0] * vx + m[1] * vy + m[2] * vz + m[3])
                py += weight * (m[4] * vx + m[5] * vy + m[6] * vz + m[7])
                pz += weight * (m[8] * vx + m[9] * vy + m[10] * vz + m[11])
            }

            out[v * 3] = px.toFloat()
            out[v * 3 + 1] = py.toFloat()
            out[v * 3 + 2] = pz.toFloat()
        }
        return out
    }
}

internal fun Mat4.translation(): Vec3 = Vec3(this[0, 3], this[1, 3], this[2, 3])
