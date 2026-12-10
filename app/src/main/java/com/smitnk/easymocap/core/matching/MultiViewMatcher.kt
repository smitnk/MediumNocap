package com.smitnk.easymocap.core.matching

import com.smitnk.easymocap.core.camera.CameraParams
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D

/**
 * A single 3D person matched across multiple calibrated camera views.
 *
 * @property personId Sequential matched person identifier (`0, 1, ...`).
 * @property viewToPersonIndex Mapping from view index to the detection index within that view's person list.
 * @property avgAffinity Mean pairwise affinity across all matched view pairs for this person.
 */
data class MatchedPerson(
    val personId: Int,
    val viewToPersonIndex: Map<Int, Int>,
    val avgAffinity: Float
)

/**
 * Multi-view cross-camera person matcher ported from EasyMocap's
 * `easymocap/affinity/`, `easymocap/assignment/associate.py`, and
 * `myeasymocap/operations/match.py`.
 *
 * Computes pairwise epipolar affinities between all view pairs and performs
 * cycle-consistent greedy clustering across views so that:
 * 1. Every cluster contains at most one detection per camera view.
 * 2. Every pair of detections within a cluster satisfies `affinity >= minAffinity`.
 * 3. Only clusters observed in at least [minViews] views are emitted.
 */
class MultiViewMatcher(
    val maxEpipolarDistPx: Float = 50f,
    val minAffinity: Float = 0.25f,
    val minViews: Int = 2
) {
    private data class CandidateEdge(
        val u: Int,
        val v: Int,
        val affinity: Float
    )

    private class Cluster(
        val members: MutableList<Int>,
        val views: MutableSet<Int>
    )

    /**
     * Matches 2D person detections across calibrated camera views into consistent
     * multi-view [MatchedPerson] clusters.
     */
    fun matchAcrossViews(
        cameras: List<CameraParams>,
        perViewPersons: List<List<PersonKeypoints2D>>
    ): List<MatchedPerson> {
        require(cameras.size == perViewPersons.size) {
            "cameras.size (${cameras.size}) must match perViewPersons.size (${perViewPersons.size})"
        }
        if (cameras.size < minViews) {
            return emptyList()
        }

        val (affinity, dimGroups) = AffinityMatrix.buildFullAffinityMatrix(
            cameras = cameras,
            perViewPersons = perViewPersons,
            maxEpipolarDistPx = maxEpipolarDistPx
        )
        val totalDetections = dimGroups[cameras.size]
        if (totalDetections == 0) {
            return emptyList()
        }

        val nodeToView = IntArray(totalDetections)
        val nodeToLocalIdx = IntArray(totalDetections)
        for (v in cameras.indices) {
            val start = dimGroups[v]
            val count = perViewPersons[v].size
            for (localIdx in 0 until count) {
                val node = start + localIdx
                nodeToView[node] = v
                nodeToLocalIdx[node] = localIdx
            }
        }

        // Gather all cross-view edges meeting the minimum affinity threshold
        val edges = ArrayList<CandidateEdge>()
        for (u in 0 until totalDetections) {
            val viewU = nodeToView[u]
            for (v in u + 1 until totalDetections) {
                if (nodeToView[v] == viewU) continue
                val score = affinity[u][v]
                if (score >= minAffinity) {
                    edges.add(CandidateEdge(u, v, score))
                }
            }
        }

        // Greedy highest-affinity-first merging with cycle-consistency enforcement
        edges.sortWith(
            compareByDescending<CandidateEdge> { it.affinity }
                .thenBy { it.u }
                .thenBy { it.v }
        )

        val clusters = Array(totalDetections) { node ->
            Cluster(
                members = mutableListOf(node),
                views = mutableSetOf(nodeToView[node])
            )
        }

        for (edge in edges) {
            val clusterU = clusters[edge.u]
            val clusterV = clusters[edge.v]
            if (clusterU === clusterV) continue

            // Constraint 1: at most one detection per view in a cluster
            if (hasViewOverlap(clusterU.views, clusterV.views)) continue

            // Constraint 2: cycle consistency — all cross-cluster pairs must agree
            if (!isCycleConsistentMerge(clusterU.members, clusterV.members, affinity)) continue

            // Merge smaller cluster into larger cluster
            val (target, source) = if (clusterU.members.size >= clusterV.members.size) {
                Pair(clusterU, clusterV)
            } else {
                Pair(clusterV, clusterU)
            }
            for (member in source.members) {
                target.members.add(member)
                clusters[member] = target
            }
            target.views.addAll(source.views)
        }

        // Deduplicate surviving clusters meeting minViews
        val uniqueClusters = LinkedHashSet<Cluster>()
        for (node in 0 until totalDetections) {
            val cluster = clusters[node]
            if (cluster.members.size >= minViews) {
                uniqueClusters.add(cluster)
            }
        }

        // Build and deterministically order MatchedPerson results
        val preliminary = uniqueClusters.map { cluster ->
            val sortedMembers = cluster.members.sortedBy { nodeToView[it] }
            val viewMap = LinkedHashMap<Int, Int>(sortedMembers.size)
            for (member in sortedMembers) {
                viewMap[nodeToView[member]] = nodeToLocalIdx[member]
            }

            var affSum = 0.0
            var pairCount = 0
            for (i in sortedMembers.indices) {
                val a = sortedMembers[i]
                for (j in i + 1 until sortedMembers.size) {
                    val b = sortedMembers[j]
                    affSum += affinity[a][b].toDouble()
                    pairCount++
                }
            }
            val avgAff = if (pairCount > 0) (affSum / pairCount).toFloat() else 0f
            val firstView = nodeToView[sortedMembers.first()]
            val firstPersonIdx = nodeToLocalIdx[sortedMembers.first()]
            Triple(viewMap, avgAff, Pair(firstView, firstPersonIdx))
        }.sortedWith(
            compareByDescending<Triple<LinkedHashMap<Int, Int>, Float, Pair<Int, Int>>> { it.first.size }
                .thenByDescending { it.second }
                .thenBy { it.third.first }
                .thenBy { it.third.second }
        )

        return preliminary.mapIndexed { pid, (viewMap, avgAff, _) ->
            MatchedPerson(
                personId = pid,
                viewToPersonIndex = viewMap,
                avgAffinity = avgAff
            )
        }
    }

    private fun hasViewOverlap(viewsA: Set<Int>, viewsB: Set<Int>): Boolean {
        val (smaller, larger) = if (viewsA.size <= viewsB.size) {
            Pair(viewsA, viewsB)
        } else {
            Pair(viewsB, viewsA)
        }
        for (v in smaller) {
            if (v in larger) return true
        }
        return false
    }

    private fun isCycleConsistentMerge(
        membersA: List<Int>,
        membersB: List<Int>,
        affinity: Array<FloatArray>
    ): Boolean {
        for (a in membersA) {
            val row = affinity[a]
            for (b in membersB) {
                if (row[b] < minAffinity) {
                    return false
                }
            }
        }
        return true
    }
}
