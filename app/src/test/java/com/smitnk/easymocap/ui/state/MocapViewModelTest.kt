package com.smitnk.easymocap.ui.state

import com.smitnk.easymocap.core.dataset.BodyType
import com.smitnk.easymocap.core.stickfigure.StickFigureTheme
import com.smitnk.easymocap.render.RenderMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import com.smitnk.easymocap.core.estimator.SyntheticWalkPoseEstimator
import org.junit.Test

class MocapViewModelTest {

    @Test
    fun stateMutations_updateTabBodyTypeRenderModeAndStickStyle() {
        val vm = MocapViewModel()
        vm.selectTab(AppTab.VIEWER)
        vm.selectBodyType(BodyType.SMPL)
        vm.selectRenderMode(RenderMode.COMBINED)
        vm.updateStickStyle { it.copy(theme = StickFigureTheme.BLUEPRINT, strokeWidthPx = 14f) }

        val s = vm.uiState.value
        assertEquals(AppTab.VIEWER, s.selectedTab)
        assertEquals(BodyType.SMPL, s.bodyType)
        assertEquals(RenderMode.COMBINED, s.renderMode)
        assertEquals(StickFigureTheme.BLUEPRINT, s.stickStyle.theme)
        assertEquals(14f, s.stickStyle.strokeWidthPx, 1e-4f)
    }

    @Test
    fun livePreview_clearsMissesAndStartsWithoutSyntheticFrames() {
        val vm = MocapViewModel()
        assertTrue(vm.uiState.value.frames.isEmpty())
        assertNull(vm.uiState.value.sessionSource)
        val pose = SyntheticWalkPoseEstimator(BodyType.BODY25).estimateFrame(0, 1080, 1920)
        vm.onLivePoseDetected(pose.persons2D, pose.persons3D, 1080, 1920, 300L)
        assertTrue(vm.uiState.value.livePersons2D.isNotEmpty())
        vm.onLivePoseDetected(emptyList(), emptyList(), 1080, 1920, 366L)
        assertTrue(vm.uiState.value.livePersons2D.isEmpty())
        assertTrue(vm.uiState.value.liveHistory2D.isEmpty())
        vm.clearLivePose()
        assertEquals(0, vm.uiState.value.liveWidth)
        val (stick3D, skelMesh, smplMesh) = vm.buildCurrentFrameRenderData()
        assertNull(stick3D)
        assertNull(skelMesh)
        assertNull(smplMesh)

    }
}
