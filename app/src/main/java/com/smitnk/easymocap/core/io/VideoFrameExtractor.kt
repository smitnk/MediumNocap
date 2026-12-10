package com.smitnk.easymocap.core.io

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import android.net.Uri
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Metadata returned after extracting sampled video frames via [VideoFrameExtractor].
 *
 * @property width Effective video frame width in pixels.
 * @property height Effective video frame height in pixels.
 * @property durationMs Total video duration in milliseconds.
 * @property frameCount Number of frames successfully extracted and delivered to `onFrame`.
 */
data class ExtractedVideoMeta(
    val width: Int,
    val height: Int,
    val durationMs: Long,
    val frameCount: Int
)

/**
 * Android OS video frame extractor replacing EasyMocap's FFmpeg/OpenCV frame extraction
 * (`easymocap/mytools/reader.py` & `ffmpeg_wrapper.py`) with zero FFmpeg dependencies.
 *
 * Uses [MediaMetadataRetriever] to sample frames across the full video duration up to
 * [maxFrames], ensuring every extracted [Bitmap] is cleanly recycled after the caller's
 * callback completes.
 */
class VideoFrameExtractor(private val context: Context) {

    /**
     * Extracts up to [maxFrames] video frames from [uri] sampled at [targetFps] frames per second.
     * When the full video at [targetFps] exceeds [maxFrames], timestamps are distributed uniformly
     * within the media duration so the entire clip is covered instead of truncating early.
     */
    fun extractFrames(
        uri: Uri,
        maxFrames: Int = 240,
        targetFps: Int = 15,
        onFrame: (frameIndex: Int, timestampMs: Long, bitmap: Bitmap) -> Unit
    ): ExtractedVideoMeta {
        val safeMaxFrames = max(1, maxFrames)
        val safeTargetFps = max(1, targetFps)
        val stepMs = max(1L, (1000.0 / safeTargetFps.toDouble()).roundToLong())

        val retriever = MediaMetadataRetriever()
        var width: Int
        var height: Int
        var durationMs: Long
        var extractedCount = 0

        try {
            retriever.setDataSource(context, uri)

            width = 0
            height = 0
            durationMs = retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                ?.toLongOrNull() ?: 0L

            val timestampsMs = buildSamplingTimestamps(
                durationMs = durationMs,
                stepMs = stepMs,
                maxFrames = safeMaxFrames
            )

            for (tsMs in timestampsMs) {
                val timeUs = tsMs * 1000L
                val rawBitmap = retriever.getFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST
                ) ?: retriever.getFrameAtTime(
                    timeUs,
                    MediaMetadataRetriever.OPTION_CLOSEST_SYNC
                ) ?: continue

                val argbBitmap = if (rawBitmap.config == Bitmap.Config.ARGB_8888) {
                    rawBitmap
                } else {
                    val converted = rawBitmap.copy(Bitmap.Config.ARGB_8888, false)
                    if (!rawBitmap.isRecycled) {
                        rawBitmap.recycle()
                    }
                    converted ?: continue
                }

                try {
                    if (width <= 0 || height <= 0) {
                        width = argbBitmap.width
                        height = argbBitmap.height
                    }
                    onFrame(extractedCount, tsMs, argbBitmap)
                    extractedCount++
                } finally {
                    if (!argbBitmap.isRecycled) {
                        argbBitmap.recycle()
                    }
                }
            }
        } finally {
            try {
                retriever.release()
            } catch (_: Throwable) {
                // Ignore release errors on already-closed retriever
            }
        }

        return ExtractedVideoMeta(
            width = width,
            height = height,
            durationMs = durationMs,
            frameCount = extractedCount
        )
    }

    companion object {
        /**
         * Builds sampling timestamps covering the clip before its end timestamp.
         * Uses [stepMs] when the clip fits within [maxFrames], or distributes [maxFrames]
         * uniformly across the full duration when the clip is longer.
         */
        fun buildSamplingTimestamps(
            durationMs: Long,
            stepMs: Long,
            maxFrames: Int
        ): List<Long> {
            val safeMax = max(1, maxFrames)
            val safeStep = max(1L, stepMs)
            if (durationMs <= 0L || safeMax == 1) return listOf(0L)

            val lastTimestamp = durationMs - 1L
            val desiredCount = (lastTimestamp / safeStep) + 1L
            if (desiredCount <= safeMax.toLong()) {
                val timestamps = ArrayList<Long>(desiredCount.toInt())
                var t = 0L
                while (t <= lastTimestamp && timestamps.size < safeMax) {
                    timestamps.add(t)
                    t += safeStep
                }
                return timestamps.ifEmpty { listOf(0L) }
            }

            return List(safeMax) { i ->
                ((i.toDouble() * lastTimestamp) / (safeMax - 1)).roundToLong()
            }
        }
    }
}
