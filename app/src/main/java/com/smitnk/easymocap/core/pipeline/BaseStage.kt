package com.smitnk.easymocap.core.pipeline

import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.dataset.PersonKeypoints3D
import com.smitnk.easymocap.core.smpl.SmplParams

/**
 * Single temporal frame flowing through an EasyMocap processing pipeline,
 * mirroring the per-frame dictionary passed between `at_step` and `at_final`
 * in EasyMocap's `myeasymocap/stages/basestage.py`.
 *
 * @property frameIndex Zero-based index of this frame in the sequence.
 * @property timestampMs Capture timestamp in milliseconds.
 * @property persons2D Detected 2D skeletons grouped by camera name (`cameraName -> detections`).
 * @property persons3D Reconstructed 3D skeletons for tracked persons in this frame.
 * @property smplParams Fitted SMPL body parameters for tracked persons in this frame.
 */
data class MocapFrame(
    val frameIndex: Int,
    val timestampMs: Long,
    val persons2D: Map<String, List<PersonKeypoints2D>> = emptyMap(),
    val persons3D: List<PersonKeypoints3D> = emptyList(),
    val smplParams: List<SmplParams> = emptyList()
)

/**
 * Processing stage interface faithfully porting EasyMocap's `MultiStage`
 * lifecycle (`myeasymocap/stages/basestage.py`).
 *
 * Each stage executes [atStep] sequentially for every frame in the sequence,
 * followed by a sequence-level [atFinal] pass over all frames once per-frame
 * processing completes.
 */
interface MocapStage {
    /** Human-readable stage identifier used in progress reporting and logging. */
    val name: String

    /**
     * Per-frame step operation (equivalent to `at_step(data, index)` in EasyMocap).
     *
     * @param frame Current frame payload from the previous stage.
     * @param stepIndex Zero-based step index within the pipeline run.
     * @return Updated [MocapFrame] passed to the next stage.
     */
    fun atStep(frame: MocapFrame, stepIndex: Int): MocapFrame

    /**
     * Sequence-level finalization operation (equivalent to `at_final(infos_all)` in EasyMocap),
     * such as multi-frame SMPL fitting or temporal smoothing. Defaults to an identity pass.
     *
     * @param frames All frames produced after the per-frame [atStep] pass.
     * @return Updated sequence of [MocapFrame]s.
     */
    fun atFinal(frames: List<MocapFrame>): List<MocapFrame> = frames
}

/**
 * Progress notification emitted by [MocapPipeline.run] during per-frame and
 * sequence-level stage execution.
 *
 * @property stageName Name of the currently executing [MocapStage].
 * @property currentFrame 1-based frame index currently processed (or total frame count during `atFinal`).
 * @property totalFrames Total number of frames in the sequence.
 * @property message Human-readable status description.
 */
data class PipelineProgress(
    val stageName: String,
    val currentFrame: Int,
    val totalFrames: Int,
    val message: String
)
