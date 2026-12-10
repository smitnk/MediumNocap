package com.smitnk.easymocap.core.smpl

import com.smitnk.easymocap.core.dataset.Keypoint3D
import com.smitnk.easymocap.core.math.Mat3
import com.smitnk.easymocap.core.math.Mat4
import com.smitnk.easymocap.core.math.Rodrigues
import com.smitnk.easymocap.core.math.Vec3

/**
 * SMPL shape/pose blend shapes and linear blend skinning, in model coordinates until Rh/Th.
 * The parameter conventions match EasyMocap SMPLlayer.forward with use_lbs enabled.
 */
internal class DenseSmplModel(
    private val template: FloatArray,
    private val shapeDirections: FloatArray,
    private val poseDirections: FloatArray,
    jointRegressor: FloatArray,
    private val weights: FloatArray,
    private val faces: IntArray,
    private val parents: IntArray
) {
    private val vertexCount = template.size / 3

    // Joint regression is linear. Regress the template and each shape direction once so
    // an optimization step only evaluates 24 shaped joints and their kinematic chain.
    private val jointShapeBasis = regressJointShapeBasis(jointRegressor)
    private val neutralJoints = shapedJoints(FloatArray(SHAPE_COUNT))

    fun restJoints(): List<Vec3> = neutralJoints.toList()

    fun restJoints(shapes: FloatArray): List<Vec3> {
        require(shapes.size == SHAPE_COUNT && shapes.all(Float::isFinite))
        return shapedJoints(shapes)
    }

    fun forwardJoints(params: SmplParams): List<Keypoint3D> {
        validate(params)
        val restJoints = shapedJoints(params.shapes)
        val rotations = LbsKinematics.poseRotations(params.poses)
        val chain = LbsKinematics.jointTransformChain(restJoints, rotations, parents)
        val global = globalTransform(params)
        return chain.map { global.transformPoint(it.translation()).toKeypoint() }
    }

    fun forward(params: SmplParams): SmplOutput {
        validate(params)
        val restJoints = shapedJoints(params.shapes)
        val rotations = LbsKinematics.poseRotations(params.poses)
        val chain = LbsKinematics.jointTransformChain(restJoints, rotations, parents)
        val posed = poseVertices(params.shapes, rotations)
        val skinningTransforms = LbsKinematics.computeSkinningTransforms(restJoints, chain)
        val vertices = LbsKinematics.linearBlendSkinning(posed, skinningTransforms, weights)

        // EasyMocap applies Rh around the model origin after skinning, then adds Th.
        val world = globalTransform(params)
        val worldChain = chain.map { world * it }
        val matrix = world.data
        for (index in vertices.indices step 3) {
            val x = vertices[index].toDouble()
            val y = vertices[index + 1].toDouble()
            val z = vertices[index + 2].toDouble()
            vertices[index] = (matrix[0] * x + matrix[1] * y + matrix[2] * z + matrix[3]).toFloat()
            vertices[index + 1] = (matrix[4] * x + matrix[5] * y + matrix[6] * z + matrix[7]).toFloat()
            vertices[index + 2] = (matrix[8] * x + matrix[9] * y + matrix[10] * z + matrix[11]).toFloat()
        }
        return SmplOutput(
            joints3d = worldChain.map { it.translation().toKeypoint() },
            jointTransforms = worldChain,
            vertices = vertices,
            faces = faces.copyOf()
        )
    }

    private fun regressJointShapeBasis(regressor: FloatArray): DoubleArray {
        val stride = SHAPE_COUNT + 1
        val basis = DoubleArray(JOINT_COUNT * 3 * stride)
        for (joint in 0 until JOINT_COUNT) {
            val weightOffset = joint * vertexCount
            for (vertex in 0 until vertexCount) {
                val weight = regressor[weightOffset + vertex].toDouble()
                if (weight == 0.0) continue
                for (axis in 0 until 3) {
                    val coordinate = vertex * 3 + axis
                    val jointOffset = (joint * 3 + axis) * stride
                    val shapeOffset = coordinate * SHAPE_COUNT
                    basis[jointOffset] += weight * template[coordinate]
                    for (beta in 0 until SHAPE_COUNT) {
                        basis[jointOffset + beta + 1] += weight * shapeDirections[shapeOffset + beta]
                    }
                }
            }
        }
        return basis
    }

    private fun shapedJoints(shapes: FloatArray): List<Vec3> = List(JOINT_COUNT) { joint ->
        val stride = SHAPE_COUNT + 1
        val offset = joint * 3 * stride
        Vec3(
            shapedJointCoordinate(offset, shapes),
            shapedJointCoordinate(offset + stride, shapes),
            shapedJointCoordinate(offset + 2 * stride, shapes)
        )
    }

    private fun shapedJointCoordinate(offset: Int, shapes: FloatArray): Float {
        var value = jointShapeBasis[offset]
        for (beta in shapes.indices) {
            value += shapes[beta] * jointShapeBasis[offset + beta + 1]
        }
        return value.toFloat()
    }

    private fun poseVertices(shapes: FloatArray, rotations: Array<Mat3>): FloatArray {
        // Flatten the non-root R - I blocks in row-major order.
        val features = FloatArray(POSE_FEATURE_COUNT)
        val activeFeatures = IntArray(features.size)
        var activeCount = 0
        for (joint in 1 until JOINT_COUNT) {
            for (element in 0 until 9) {
                val index = (joint - 1) * 9 + element
                val value = rotations[joint].data[element] - if (element % 4 == 0) 1f else 0f
                if (value != 0f) {
                    features[index] = value
                    activeFeatures[activeCount++] = index
                }
            }
        }
        return FloatArray(template.size) { coordinate ->
            var value = template[coordinate].toDouble()
            val shapeOffset = coordinate * SHAPE_COUNT
            for (beta in shapes.indices) {
                value += shapes[beta].toDouble() * shapeDirections[shapeOffset + beta]
            }
            val poseOffset = coordinate * POSE_FEATURE_COUNT
            for (active in 0 until activeCount) {
                val feature = activeFeatures[active]
                value += features[feature].toDouble() * poseDirections[poseOffset + feature]
            }
            value.toFloat()
        }
    }

    private fun validate(params: SmplParams) {
        require(params.rh.all(Float::isFinite) && params.th.all(Float::isFinite) &&
            params.shapes.all(Float::isFinite) && params.poses.all(Float::isFinite)) {
            "SMPL parameters must be finite"
        }
    }

    private fun globalTransform(params: SmplParams): Mat4 {
        val (rx, ry, rz) = params.rh
        val (tx, ty, tz) = params.th
        return Mat4.fromRt(Rodrigues.rodrigues(Vec3(rx, ry, rz)), Vec3(tx, ty, tz))
    }

    private fun Vec3.toKeypoint(): Keypoint3D = Keypoint3D(x, y, z, confidence = 1f)

    companion object {
        const val JOINT_COUNT = LbsKinematics.NUM_SMPL_JOINTS
        const val SHAPE_COUNT = SmplParams.NUM_SHAPES
        const val POSE_FEATURE_COUNT = (JOINT_COUNT - 1) * 9
    }
}
