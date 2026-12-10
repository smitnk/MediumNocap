package com.smitnk.easymocap.core.io

import android.graphics.Bitmap
import android.media.Image
import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import com.smitnk.easymocap.core.dataset.PersonKeypoints2D
import com.smitnk.easymocap.core.pipeline.MocapFrame
import com.google.gson.GsonBuilder
import com.smitnk.easymocap.core.smpl.SmplBodyModel
import com.smitnk.easymocap.core.stickfigure.StickFigureRenderer2D
import com.smitnk.easymocap.core.stickfigure.StickFigureStyle
import java.io.File
import java.io.FileOutputStream
import java.util.Locale
import kotlin.math.max

/**
 * Exports rendered stick-figure sequences (PNG frames or H.264 MP4 via Android OS
 * [MediaCodec] + [MediaMuxer], replacing EasyMocap's `ffmpeg_wrapper.py` with zero FFmpeg
 * dependency) and complete EasyMocap-compatible motion capture session bundles.
 */
class VideoStickFigureExporter {

    companion object {
        private const val ONION_SKIN_HISTORY_COUNT = 3
        private const val DEFAULT_BVH_FPS = 30f
        private const val CODEC_TIMEOUT_US = 10_000L
        private const val MAX_WAIT_NS = 10_000_000_000L
    }

    /**
     * Renders every frame in [frames] via [StickFigureRenderer2D.renderToBitmap] with onion-skin
     * trailing history and writes PNG files named `frame_000000.png`, `frame_000001.png`, ...
     * into [outputDir].
     *
     * @param outputDir Destination directory (created if absent).
     * @param frames Ordered list of per-frame 2D person detections.
     * @param width Output image width in pixels.
     * @param height Output image height in pixels.
     * @param style Visual styling configuration for [StickFigureRenderer2D].
     * @return Ordered list of written PNG [File]s.
     */
    fun exportPngSequence(
        outputDir: File,
        frames: List<List<PersonKeypoints2D>>,
        width: Int,
        height: Int,
        style: StickFigureStyle
    ): List<File> {
        require(width > 0 && height > 0) {
            "width and height must be positive, got ${width}x${height}"
        }
        if (!outputDir.exists()) {
            outputDir.mkdirs()
        }

        val writtenFiles = ArrayList<File>(frames.size)
        for (i in frames.indices) {
            val historyFrames = continuousHistory(frames, i)
            val bitmap = StickFigureRenderer2D.renderToBitmap(
                width,
                height,
                frames[i],
                style,
                historyFrames
            )
            val outFile = File(outputDir, String.format(Locale.US, "frame_%06d.png", i))
            try {
                FileOutputStream(outFile).use { fos ->
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, fos)
                }
                writtenFiles.add(outFile)
            } finally {
                if (!bitmap.isRecycled) {
                    bitmap.recycle()
                }
            }
        }
        return writtenFiles
    }

    /** Encodes H.264 with explicit timestamps from the captured or sampled frames. */
    fun exportMp4Video(
        outputFile: File,
        frames: List<List<PersonKeypoints2D>>,
        width: Int,
        height: Int,
        style: StickFigureStyle,
        timestampsMs: List<Long>,
        durationMs: Long? = null,
        bitRate: Int = 4_000_000
    ): File {
        require(width > 0 && height > 0 && width % 2 == 0 && height % 2 == 0)
        require(frames.isNotEmpty() && frames.size == timestampsMs.size)
        require(timestampsMs.zipWithNext().all { (a, b) -> b > a })
        outputFile.parentFile?.mkdirs()

        val ptsUs = timestampsMs.map { (it - timestampsMs.first()) * 1000L }
        val avgFps = nominalFps(timestampsMs)
        val lastFrameTimeUs = (durationMs?.minus(timestampsMs.first())?.times(1000L) ?: 0L)
            .takeIf { it > ptsUs.last() }
            ?: (ptsUs.last() + (1_000_000.0 / avgFps).toLong())
        val format = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, bitRate)
            setInteger(MediaFormat.KEY_FRAME_RATE, avgFps.toInt().coerceIn(1, 60))
            setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
        }

        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
        try {
            val muxer = MediaMuxer(outputFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            try {
                codec.configure(format, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                codec.start()
                writeVideo(codec, muxer, frames, format, style, ptsUs, lastFrameTimeUs)
            } finally {
                muxer.release()
            }
        } finally {
            codec.release()
        }
        return outputFile
    }

    private fun writeVideo(
        codec: MediaCodec,
        muxer: MediaMuxer,
        frames: List<List<PersonKeypoints2D>>,
        format: MediaFormat,
        style: StickFigureStyle,
        ptsUs: List<Long>,
        endUs: Long
    ) {
        val width = format.getInteger(MediaFormat.KEY_WIDTH)
        val height = format.getInteger(MediaFormat.KEY_HEIGHT)
        val bufferInfo = MediaCodec.BufferInfo()
        var trackIndex = -1
        var encodedFrames = 0

        fun drain(): Boolean {
            while (true) {
                val index = codec.dequeueOutputBuffer(bufferInfo, CODEC_TIMEOUT_US)
                when {
                    index == MediaCodec.INFO_TRY_AGAIN_LATER -> return false
                    index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        trackIndex = muxer.addTrack(codec.outputFormat)
                        muxer.start()
                    }
                    index >= 0 -> {
                        try {
                            val end = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0
                            val config = bufferInfo.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0
                            if (!config && bufferInfo.size > 0) {
                                val encoded = checkNotNull(codec.getOutputBuffer(index))
                                encoded.position(bufferInfo.offset)
                                encoded.limit(bufferInfo.offset + bufferInfo.size)
                                bufferInfo.flags = bufferInfo.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM.inv()
                                muxer.writeSampleData(trackIndex, encoded, bufferInfo)
                                encodedFrames++
                            }
                            if (end) return true
                        } finally {
                            codec.releaseOutputBuffer(index, false)
                        }
                    }
                }
            }
        }

        fun acquireInput(): Int {
            val deadline = System.nanoTime() + MAX_WAIT_NS
            while (System.nanoTime() < deadline) {
                val index = codec.dequeueInputBuffer(CODEC_TIMEOUT_US)
                if (index >= 0) return index
                drain()
            }
            error("H.264 encoder timed out waiting for an input buffer")
        }

        val pixels = IntArray(width * height)
        val frameBytes = width * height * 3 / 2
        try {
            for (i in frames.indices) {
                val index = acquireInput()
                val bitmap = StickFigureRenderer2D.renderToBitmap(
                    width, height, frames[i], style, continuousHistory(frames, i)
                )
                try {
                    bitmap.getPixels(pixels, 0, width, 0, 0, width, height)
                    val image = checkNotNull(codec.getInputImage(index)) { "Encoder has no flexible YUV input image" }
                    try {
                        fillYuvImage(image, pixels, width, height)
                    } finally {
                        image.close()
                    }
                    codec.queueInputBuffer(index, 0, frameBytes, ptsUs[i], 0)
                } finally {
                    bitmap.recycle()
                }
                drain()
            }
            codec.queueInputBuffer(acquireInput(), 0, 0, endUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            val deadline = System.nanoTime() + MAX_WAIT_NS
            while (!drain()) check(System.nanoTime() < deadline) { "H.264 encoder did not finish" }
            check(trackIndex >= 0 && encodedFrames == frames.size) { "H.264 encoder omitted video frames" }
            bufferInfo.set(0, 0, endUs, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
            muxer.writeSampleData(trackIndex, java.nio.ByteBuffer.allocateDirect(0), bufferInfo)
        } finally {
            if (trackIndex >= 0) muxer.stop()
        }
    }

    private fun fillYuvImage(image: Image, pixels: IntArray, width: Int, height: Int) {
        val (y, u, v) = image.planes
        val crop = image.cropRect
        fun put(plane: Image.Plane, x: Int, row: Int, value: Int) {
            val offset = plane.buffer.position() + row * plane.rowStride + x * plane.pixelStride
            plane.buffer.put(offset, value.coerceIn(0, 255).toByte())
        }
        for (row in 0 until height step 2) {
            for (col in 0 until width step 2) {
                var redSum = 0
                var greenSum = 0
                var blueSum = 0
                for (dy in 0..1) {
                    for (dx in 0..1) {
                        val rgb = pixels[(row + dy) * width + col + dx]
                        val r = rgb ushr 16 and 255
                        val g = rgb ushr 8 and 255
                        val b = rgb and 255
                        redSum += r
                        greenSum += g
                        blueSum += b
                        val luma = ((66 * r + 129 * g + 25 * b + 128) shr 8) + 16
                        put(y, crop.left + col + dx, crop.top + row + dy, luma)
                    }
                }
                val x = (crop.left + col) / 2
                val chromaRow = (crop.top + row) / 2
                put(u, x, chromaRow, ((-38 * redSum - 74 * greenSum + 112 * blueSum + 512) shr 10) + 128)
                put(v, x, chromaRow, ((112 * redSum - 94 * greenSum - 18 * blueSum + 512) shr 10) + 128)
            }
        }
    }

    private fun continuousHistory(frames: List<List<PersonKeypoints2D>>, index: Int): List<List<PersonKeypoints2D>> {
        if (frames[index].isEmpty()) return emptyList()
        val start = max(0, index - ONION_SKIN_HISTORY_COUNT)
        val history = frames.subList(start, index)
        return history.drop(history.indexOfLast { it.isEmpty() } + 1)
    }

    /**
     * Writes a complete EasyMocap-compatible motion capture session directory bundle into [outputDir]:
     * - `keypoints2d/` — per-frame 2D `annots` JSON files (`000000.json`, or `<cam>/000000.json` for multi-view)
     * - `keypoints3d/` — per-frame 3D keypoint JSON files (`000000.json`, ...)
     * - `smpl/` — per-frame SMPL parameter JSON files (`000000.json`, ...)
     * - `motion.bvh` — 24-joint SMPL BVH skeletal animation for the primary tracked person
     *
     * @param outputDir Root directory for the exported session bundle.
     * @param frames Ordered sequence of processed [MocapFrame]s.
     * @param width Image width in pixels recorded in 2D `annots` JSON files.
     * @param height Image height in pixels recorded in 2D `annots` JSON files.
     * @return The populated [outputDir].
     */
    fun exportSessionBundle(
        outputDir: File,
        frames: List<MocapFrame>,
        width: Int,
        height: Int,
        model: SmplBodyModel? = null,
        source: String = "Imported motion",
        durationMs: Long? = null
    ): File {
        val keypoints2dDir = File(outputDir, "keypoints2d").apply { mkdirs() }
        val keypoints3dDir = File(outputDir, "keypoints3d").apply { mkdirs() }
        val smplDir = File(outputDir, "smpl").apply { mkdirs() }

        for (frame in frames) {
            val fileName = String.format(Locale.US, "%06d.json", frame.frameIndex)

            // 1. Write 2D keypoints (single-camera directly in keypoints2d/, multi-view per camera subfolder)
            if (frame.persons2D.size == 1) {
                val persons = frame.persons2D.values.first()
                MocapFileWriter.writeKeypoints2DJson(
                    file = File(keypoints2dDir, fileName),
                    persons = persons,
                    imgWidth = width,
                    imgHeight = height
                )
            } else if (frame.persons2D.size > 1) {
                for ((camName, persons) in frame.persons2D) {
                    val camDir = File(keypoints2dDir, camName).apply { mkdirs() }
                    MocapFileWriter.writeKeypoints2DJson(
                        file = File(camDir, fileName),
                        persons = persons,
                        imgWidth = width,
                        imgHeight = height
                    )
                }
            }

            MocapFileWriter.writeKeypoints3DJson(File(keypoints3dDir, fileName), frame.persons3D)
            if (model != null) {
                MocapFileWriter.writeSmplParamsJson(File(smplDir, fileName), frame.smplParams)
            }
        }

        val timestamps = frames.map { it.timestampMs }
        val firstTimestamp = timestamps.firstOrNull() ?: 0L
        val primaryId = frames.firstOrNull()?.smplParams?.firstOrNull()?.id
        val track = frames.map { frame -> frame.smplParams.firstOrNull { it.id == primaryId } }
        val ordered = track.filterNotNull()
        val canWriteBvh = model != null && ordered.isNotEmpty() && ordered.size == track.size &&
            ordered.all { it.shapes.contentEquals(ordered.first().shapes) }
        if (canWriteBvh) {
            val samples = uniformFrameIndices(timestamps).map { ordered[it] }
            MocapFileWriter.writeBvhMotion(File(outputDir, "motion.bvh"), samples, checkNotNull(model), nominalFps(timestamps))
        }
        val manifest = linkedMapOf(
            "source" to source,
            "width" to width,
            "height" to height,
            "sourceDurationMs" to durationMs,
            "bvh" to if (canWriteBvh) "motion.bvh" else null,
            "frames" to frames.map {
                mapOf(
                    "index" to it.frameIndex,
                    "timestampMs" to it.timestampMs - firstTimestamp,
                    "sourceTimestampMs" to it.timestampMs,
                    "has3D" to it.persons3D.isNotEmpty(),
                    "hasSmpl" to (model != null && it.smplParams.isNotEmpty())
                )
            }
        )
        File(outputDir, "session.json").writeText(GsonBuilder().serializeNulls().setPrettyPrinting().create().toJson(manifest))

        return outputDir
    }

    private fun nominalFps(timestamps: List<Long>): Float {
        if (timestamps.size < 2) return DEFAULT_BVH_FPS
        val elapsed = timestamps.last() - timestamps.first()
        if (elapsed <= 0) return DEFAULT_BVH_FPS
        return ((timestamps.size - 1) * 1000.0 / elapsed).toFloat()
    }

    private fun uniformFrameIndices(timestamps: List<Long>): List<Int> {
        if (timestamps.size < 2) return timestamps.indices.toList()
        var sourceIndex = 0
        return List(timestamps.size) { index ->
            val target = timestamps.first() +
                (timestamps.last() - timestamps.first()) * index.toDouble() / timestamps.lastIndex
            while (sourceIndex < timestamps.lastIndex &&
                target - timestamps[sourceIndex] > timestamps[sourceIndex + 1] - target
            ) sourceIndex++
            sourceIndex
        }
    }
}
