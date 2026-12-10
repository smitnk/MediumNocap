package com.smitnk.easymocap.core.matching

import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.camera.CameraUtils
import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.dataset.Keypoint2D
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.math.Mat3
import com.smitnk.easymocap.core.math.Vec3
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.cos
import kotlin.math.sin

class MultiViewMatcherTest {

    private fun buildLookAtCamera(
        name: String,
        cameraCenter: Vec3,
        lookAt: Vec3,
        focalPx: Float = 1000f,
        width: Int = 1920,
        height: Int = 1080,
        dist: FloatArray = FloatArray(5)
    ): CameraParams {
        val zAxis = (lookAt - cameraCenter).normalized()
        val worldUp = Vec3(0f, 1f, 0f)
        val xAxis = zAxis.cross(worldUp).normalized()
        val yAxis = zAxis.cross(xAxis).normalized()

        val r = Mat3(
            floatArrayOf(
                xAxis.x, xAxis.y, xAxis.z,
                yAxis.x, yAxis.y, yAxis.z,
                zAxis.x, zAxis.y, zAxis.z
            )
        )
        val t = Vec3(
            -(xAxis.dot(cameraCenter)),
            -(yAxis.dot(cameraCenter)),
            -(zAxis.dot(cameraCenter))
        )
        val k = Mat3(
            floatArrayOf(
                focalPx, 0f, width * 0.5f,
                0f, focalPx, height * 0.5f,
                0f, 0f, 1f
            )
        )
        return CameraParams(
            name = name,
            K = k,
            dist = dist,
            R = r,
            T = t,
            width = width,
            height = height
        )
    }

    private fun createThreeCameraRig(dist: FloatArray = FloatArray(5)): List<CameraParams> {
        val target = Vec3(0f, 1.0f, 0f)
        val radius = 4.5f
        val anglesDeg = listOf(0.0, 120.0, 240.0)
        return anglesDeg.mapIndexed { idx, deg ->
            val rad = Math.toRadians(deg)
            val cx = (radius * sin(rad)).toFloat()
            val cz = (radius * cos(rad)).toFloat()
            val cy = 1.4f + 0.15f * idx
            buildLookAtCamera("cam$idx", Vec3(cx, cy, cz), target, dist = dist.copyOf())
        }
    }

    private fun buildPersonSkeleton3D(centerX: Float, centerZ: Float): List<Vec3> = listOf(
        Vec3(centerX, 1.70f, centerZ + 0.05f),          // head / nose
        Vec3(centerX, 1.42f, centerZ),                  // neck
        Vec3(centerX - 0.22f, 1.40f, centerZ),          // right shoulder
        Vec3(centerX - 0.35f, 1.12f, centerZ + 0.08f),  // right elbow
        Vec3(centerX - 0.42f, 0.88f, centerZ + 0.15f),  // right wrist
        Vec3(centerX + 0.22f, 1.40f, centerZ),          // left shoulder
        Vec3(centerX + 0.34f, 1.10f, centerZ - 0.05f),  // left elbow
        Vec3(centerX + 0.40f, 0.86f, centerZ - 0.10f),  // left wrist
        Vec3(centerX, 0.95f, centerZ),                  // mid hip
        Vec3(centerX - 0.12f, 0.52f, centerZ + 0.04f),  // right knee
        Vec3(centerX + 0.12f, 0.52f, centerZ - 0.04f),  // left knee
        Vec3(centerX - 0.14f, 0.08f, centerZ + 0.06f),  // right ankle
        Vec3(centerX + 0.14f, 0.08f, centerZ - 0.06f)   // left ankle
    )

    private fun projectPerson(
        cam: CameraParams,
        joints3D: List<Vec3>,
        detectionId: Int,
        confidence: Float = 0.9f,
        jitterPx: Float = 0f,
        applyDistortion: Boolean = false
    ): PersonKeypoints2D {
        val kpts = joints3D.mapIndexed { idx, pt ->
            val proj = CameraUtils.projectPoint(cam, pt, applyDistortion = applyDistortion)
            val dx = if (idx % 2 == 0) jitterPx else -jitterPx
            val dy = if (idx % 3 == 0) -jitterPx else jitterPx
            Keypoint2D(proj.x + dx, proj.y + dy, confidence = confidence)
        }
        val minX = kpts.minOf { it.x } - 10f
        val minY = kpts.minOf { it.y } - 10f
        val maxX = kpts.maxOf { it.x } + 10f
        val maxY = kpts.maxOf { it.y } + 10f
        return PersonKeypoints2D(
            personId = detectionId,
            bbox = floatArrayOf(minX, minY, maxX, maxY, confidence),
            keypoints = kpts,
            bodyType = BodyType.BODY25
        )
    }

    @Test
    fun matchAcrossViews_twoPeopleSeparatedBy2m_shuffledPerView_groupsAllThreeViews() {
        val cameras = createThreeCameraRig()
        // Two distinct 3D people separated by 2.0 meters along X
        val person0Joints = buildPersonSkeleton3D(centerX = -1.0f, centerZ = 0.0f)
        val person1Joints = buildPersonSkeleton3D(centerX = 1.0f, centerZ = 0.0f)

        // Shuffled ordering per view:
        //   View 0: [Person0, Person1] -> Person0 @ idx 0, Person1 @ idx 1
        //   View 1: [Person1, Person0] -> Person0 @ idx 1, Person1 @ idx 0
        //   View 2: [Person1, Person0] -> Person0 @ idx 1, Person1 @ idx 0
        val perViewPersons = listOf(
            listOf(
                projectPerson(cameras[0], person0Joints, detectionId = 0),
                projectPerson(cameras[0], person1Joints, detectionId = 1)
            ),
            listOf(
                projectPerson(cameras[1], person1Joints, detectionId = 0),
                projectPerson(cameras[1], person0Joints, detectionId = 1)
            ),
            listOf(
                projectPerson(cameras[2], person1Joints, detectionId = 0),
                projectPerson(cameras[2], person0Joints, detectionId = 1)
            )
        )

        val matcher = MultiViewMatcher(maxEpipolarDistPx = 50f, minAffinity = 0.25f, minViews = 2)
        val matched = matcher.matchAcrossViews(cameras, perViewPersons)

        assertEquals("Should recover exactly 2 matched 3D people", 2, matched.size)
        assertEquals(listOf(0, 1), matched.map { it.personId })

        val expectedPerson0Map = mapOf(0 to 0, 1 to 1, 2 to 1)
        val expectedPerson1Map = mapOf(0 to 1, 1 to 0, 2 to 0)

        val group0 = matched.find { it.viewToPersonIndex == expectedPerson0Map }
        val group1 = matched.find { it.viewToPersonIndex == expectedPerson1Map }

        assertNotNull("Expected all 3 views of Person 0 grouped together: $matched", group0)
        assertNotNull("Expected all 3 views of Person 1 grouped together: $matched", group1)
        assertTrue("Person 0 avgAffinity should be > 0.95, got ${group0!!.avgAffinity}", group0.avgAffinity > 0.95f)
        assertTrue("Person 1 avgAffinity should be > 0.95, got ${group1!!.avgAffinity}", group1.avgAffinity > 0.95f)
    }

    @Test
    fun computePairwiseAffinity_highForSamePerson_zeroForDifferentPeople_andIgnoresLowConf() {
        val cameras = createThreeCameraRig()
        val person0Joints = buildPersonSkeleton3D(centerX = -1.0f, centerZ = 0.0f)
        val person1Joints = buildPersonSkeleton3D(centerX = 1.0f, centerZ = 0.0f)

        val p0Cam0 = projectPerson(cameras[0], person0Joints, detectionId = 0)
        val p1Cam0 = projectPerson(cameras[0], person1Joints, detectionId = 1)
        val p0Cam1 = projectPerson(cameras[1], person0Joints, detectionId = 0)
        val p1Cam1 = projectPerson(cameras[1], person1Joints, detectionId = 1)

        // Inject a massively corrupted joint with low confidence (< minConf) into p0Cam1
        val corruptedKeypoints = p0Cam1.keypoints.mapIndexed { idx, kp ->
            if (idx == 0) Keypoint2D(kp.x + 800f, kp.y - 600f, confidence = 0.05f) else kp
        }
        val p0Cam1WithOutlier = p0Cam1.copy(keypoints = corruptedKeypoints)

        val aff = AffinityMatrix.computePairwiseAffinity(
            camA = cameras[0],
            personsA = listOf(p0Cam0, p1Cam0),
            camB = cameras[1],
            personsB = listOf(p1Cam1, p0Cam1WithOutlier),
            maxEpipolarDistPx = 50f,
            minConf = 0.2f
        )

        assertEquals(2, aff.size)
        assertEquals(2, aff[0].size)
        assertTrue("Same person (P0) affinity should be > 0.99, got ${aff[0][1]}", aff[0][1] > 0.99f)
        assertTrue("Same person (P1) affinity should be > 0.99, got ${aff[1][0]}", aff[1][0] > 0.99f)
        assertTrue("Different people (P0 vs P1) affinity should be < 0.05, got ${aff[0][0]}", aff[0][0] < 0.05f)
        assertTrue("Different people (P1 vs P0) affinity should be < 0.05, got ${aff[1][1]}", aff[1][1] < 0.05f)
    }

    @Test
    fun matchAcrossViews_handlesPartialVisibilityNoiseAndSingleViewFalsePositives() {
        val cameras = createThreeCameraRig()
        val person0Joints = buildPersonSkeleton3D(centerX = -1.0f, centerZ = 0.2f)
        val person1Joints = buildPersonSkeleton3D(centerX = 1.0f, centerZ = -0.3f)
        val ghostJoints = buildPersonSkeleton3D(centerX = 0.0f, centerZ = 1.8f)

        // Person 0 visible in all 3 views with 3px jitter
        // Person 1 visible only in views 0 and 2
        // Ghost false-positive visible only in view 1
        val perViewPersons = listOf(
            listOf(
                projectPerson(cameras[0], person0Joints, detectionId = 0, jitterPx = 3f),
                projectPerson(cameras[0], person1Joints, detectionId = 1, jitterPx = 3f)
            ),
            listOf(
                projectPerson(cameras[1], ghostJoints, detectionId = 0, jitterPx = 2f),
                projectPerson(cameras[1], person0Joints, detectionId = 1, jitterPx = 3f)
            ),
            listOf(
                projectPerson(cameras[2], person1Joints, detectionId = 0, jitterPx = 3f),
                projectPerson(cameras[2], person0Joints, detectionId = 1, jitterPx = 3f)
            )
        )

        val matcher = MultiViewMatcher(maxEpipolarDistPx = 50f, minAffinity = 0.25f, minViews = 2)
        val matched = matcher.matchAcrossViews(cameras, perViewPersons)

        assertEquals("Should match 2 people and drop 1-view false positive", 2, matched.size)
        // First result should be the 3-view person (Person 0)
        assertEquals(mapOf(0 to 0, 1 to 1, 2 to 1), matched[0].viewToPersonIndex)
        assertTrue("Expected high affinity under 3px jitter, got ${matched[0].avgAffinity}", matched[0].avgAffinity > 0.85f)
        // Second result should be the 2-view person (Person 1)
        assertEquals(mapOf(0 to 1, 2 to 0), matched[1].viewToPersonIndex)
        assertTrue("Expected high affinity under 3px jitter, got ${matched[1].avgAffinity}", matched[1].avgAffinity > 0.85f)
    }

    @Test
    fun matchAcrossViews_withRadialDistortion_undistortsAndMatchesAccurately() {
        val dist = floatArrayOf(-0.18f, 0.05f, 0.001f, -0.001f, 0.0f)
        val cameras = createThreeCameraRig(dist = dist)
        val person0Joints = buildPersonSkeleton3D(centerX = -1.0f, centerZ = 0.0f)
        val person1Joints = buildPersonSkeleton3D(centerX = 1.0f, centerZ = 0.0f)

        val perViewPersons = listOf(
            listOf(
                projectPerson(cameras[0], person0Joints, detectionId = 0, applyDistortion = true),
                projectPerson(cameras[0], person1Joints, detectionId = 1, applyDistortion = true)
            ),
            listOf(
                projectPerson(cameras[1], person1Joints, detectionId = 0, applyDistortion = true),
                projectPerson(cameras[1], person0Joints, detectionId = 1, applyDistortion = true)
            ),
            listOf(
                projectPerson(cameras[2], person0Joints, detectionId = 0, applyDistortion = true),
                projectPerson(cameras[2], person1Joints, detectionId = 1, applyDistortion = true)
            )
        )

        val matcher = MultiViewMatcher(maxEpipolarDistPx = 50f, minAffinity = 0.25f, minViews = 2)
        val matched = matcher.matchAcrossViews(cameras, perViewPersons)

        assertEquals(2, matched.size)
        val group0 = matched.find { it.viewToPersonIndex == mapOf(0 to 0, 1 to 1, 2 to 0) }
        val group1 = matched.find { it.viewToPersonIndex == mapOf(0 to 1, 1 to 0, 2 to 1) }
        assertNotNull("Expected distorted Person 0 match", group0)
        assertNotNull("Expected distorted Person 1 match", group1)
        assertTrue("Distorted Person 0 affinity should be > 0.95, got ${group0!!.avgAffinity}", group0.avgAffinity > 0.95f)
        assertTrue("Distorted Person 1 affinity should be > 0.95, got ${group1!!.avgAffinity}", group1.avgAffinity > 0.95f)
    }
}
