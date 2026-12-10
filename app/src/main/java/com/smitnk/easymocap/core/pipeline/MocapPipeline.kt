package com.smitnk.easymocap.core.pipeline

/**
 * Multi-stage motion capture pipeline runner faithfully porting EasyMocap's
 * `apps/mocap/run.py` (`emc` `process`) and `myeasymocap/stages/basestage.py` (`MultiStage`).
 *
 * Execution follows EasyMocap's two-phase schedule:
 * 1. **Per-frame pass (`atStep`)**: iterates through every frame `i in 0 until frames.size`
 *    and runs each stage's [MocapStage.atStep] in order.
 * 2. **Sequence-level pass (`atFinal`)**: runs each stage's [MocapStage.atFinal] in order
 *    across the full list of per-frame outputs.
 *
 * @property stages Ordered list of [MocapStage] instances composing this pipeline.
 */
class MocapPipeline(val stages: List<MocapStage>) {

    /**
     * Executes all [stages] over [frames], invoking [onProgress] for every per-frame
     * step and every sequence-level finalization pass.
     *
     * @param frames Input sequence of [MocapFrame]s to process.
     * @param onProgress Optional callback receiving [PipelineProgress] updates.
     * @return Final sequence of processed [MocapFrame]s.
     */
    fun run(
        frames: List<MocapFrame>,
        onProgress: (PipelineProgress) -> Unit = {}
    ): List<MocapFrame> {
        if (frames.isEmpty()) {
            return emptyList()
        }

        val totalFrames = frames.size
        val stepOutputs = ArrayList<MocapFrame>(totalFrames)

        // Phase 1: Per-frame atStep across all stages (mirrors apps/mocap/run.py process loop)
        for (stepIndex in frames.indices) {
            var currentFrame = frames[stepIndex]
            for (stage in stages) {
                currentFrame = stage.atStep(currentFrame, stepIndex)
                onProgress(
                    PipelineProgress(
                        stageName = stage.name,
                        currentFrame = stepIndex + 1,
                        totalFrames = totalFrames,
                        message = "${stage.name}: processed frame ${stepIndex + 1}/$totalFrames"
                    )
                )
            }
            stepOutputs.add(currentFrame)
        }

        // Phase 2: Sequence-level atFinal across all stages (mirrors MultiStage.at_final)
        var finalFrames: List<MocapFrame> = stepOutputs
        for (stage in stages) {
            finalFrames = stage.atFinal(finalFrames)
            onProgress(
                PipelineProgress(
                    stageName = stage.name,
                    currentFrame = finalFrames.size,
                    totalFrames = totalFrames,
                    message = "${stage.name}: finalized ${finalFrames.size} frames"
                )
            )
        }

        return finalFrames
    }
}
