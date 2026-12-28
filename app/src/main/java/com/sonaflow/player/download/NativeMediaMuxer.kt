package com.sonaflow.player.download

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.nio.ByteBuffer

/**
 * Native Android MediaMuxer utility that losslessly muxes adaptive YouTube
 * video-only + audio-only tracks into a single .mp4 (or .webm) file without FFmpeg.
 */
object NativeMediaMuxer {

    fun mux(
        videoFile: File,
        audioFile: File,
        outputFile: File,
        isWebm: Boolean = false,
        onProgress: (Int) -> Unit = {},
        isCanceled: () -> Boolean = { false }
    ) {
        outputFile.parentFile?.mkdirs()
        if (outputFile.exists()) outputFile.delete()

        val videoExtractor = MediaExtractor()
        val audioExtractor = MediaExtractor()
        var muxer: MediaMuxer? = null
        var muxerStarted = false

        try {
            videoExtractor.setDataSource(videoFile.absolutePath)
            audioExtractor.setDataSource(audioFile.absolutePath)

            val videoTrackIdx = findTrackIndex(videoExtractor, "video/")
            val audioTrackIdx = findTrackIndex(audioExtractor, "audio/")

            require(videoTrackIdx >= 0) { "تعذر العثور على مسار الفيديو للدمج" }
            require(audioTrackIdx >= 0) { "تعذر العثور على مسار الصوت للدمج" }

            videoExtractor.selectTrack(videoTrackIdx)
            audioExtractor.selectTrack(audioTrackIdx)

            val videoFormat = videoExtractor.getTrackFormat(videoTrackIdx)
            val audioFormat = audioExtractor.getTrackFormat(audioTrackIdx)

            val videoDurationUs = videoFormat.getLongOrDefault(MediaFormat.KEY_DURATION, 1L).coerceAtLeast(1L)
            val audioDurationUs = audioFormat.getLongOrDefault(MediaFormat.KEY_DURATION, 1L).coerceAtLeast(1L)

            val outputFormat = if (isWebm) {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_WEBM
            } else {
                MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4
            }

            muxer = MediaMuxer(outputFile.absolutePath, outputFormat)
            val muxVideoTrack = muxer.addTrack(videoFormat)
            val muxAudioTrack = muxer.addTrack(audioFormat)
            muxer.start()
            muxerStarted = true

            val maxVideoBuf = videoFormat.getIntOrDefault(MediaFormat.KEY_MAX_INPUT_SIZE, 2 * 1024 * 1024)
            val maxAudioBuf = audioFormat.getIntOrDefault(MediaFormat.KEY_MAX_INPUT_SIZE, 512 * 1024)
            val bufferCapacity = maxOf(maxVideoBuf, maxAudioBuf, 2 * 1024 * 1024)
            val buffer = ByteBuffer.allocateDirect(bufferCapacity)
            val bufferInfo = MediaCodec.BufferInfo()

            // Copy Video Track (0..65% of muxing progress)
            copyTrack(
                extractor = videoExtractor,
                muxer = muxer,
                muxTrackIndex = muxVideoTrack,
                buffer = buffer,
                bufferInfo = bufferInfo,
                durationUs = videoDurationUs,
                progressStart = 0,
                progressSpan = 65,
                onProgress = onProgress,
                isCanceled = isCanceled
            )

            // Copy Audio Track (65..100% of muxing progress)
            copyTrack(
                extractor = audioExtractor,
                muxer = muxer,
                muxTrackIndex = muxAudioTrack,
                buffer = buffer,
                bufferInfo = bufferInfo,
                durationUs = audioDurationUs,
                progressStart = 65,
                progressSpan = 35,
                onProgress = onProgress,
                isCanceled = isCanceled
            )

            onProgress(100)
        } catch (t: Throwable) {
            if (outputFile.exists()) outputFile.delete()
            throw t
        } finally {
            runCatching {
                if (muxerStarted) muxer?.stop()
            }
            runCatching { muxer?.release() }
            runCatching { videoExtractor.release() }
            runCatching { audioExtractor.release() }
        }
    }

    private fun copyTrack(
        extractor: MediaExtractor,
        muxer: MediaMuxer,
        muxTrackIndex: Int,
        buffer: ByteBuffer,
        bufferInfo: MediaCodec.BufferInfo,
        durationUs: Long,
        progressStart: Int,
        progressSpan: Int,
        onProgress: (Int) -> Unit,
        isCanceled: () -> Boolean
    ) {
        var lastReported = -1
        var lastPtsUs = -1L

        while (true) {
            if (isCanceled()) throw InterruptedException("تم إلغاء الدمج")
            buffer.clear()
            val sampleSize = extractor.readSampleData(buffer, 0)
            if (sampleSize < 0) break

            val rawPts = extractor.sampleTime.coerceAtLeast(0L)
            val pts = if (rawPts < lastPtsUs) lastPtsUs else rawPts
            lastPtsUs = pts

            bufferInfo.offset = 0
            bufferInfo.size = sampleSize
            bufferInfo.presentationTimeUs = pts
            bufferInfo.flags = mapExtractorFlags(extractor.sampleFlags)

            muxer.writeSampleData(muxTrackIndex, buffer, bufferInfo)
            extractor.advance()

            val fraction = (pts.toDouble() / durationUs.toDouble()).coerceIn(0.0, 1.0)
            val pct = progressStart + (fraction * progressSpan).toInt()
            if (pct != lastReported) {
                lastReported = pct
                onProgress(pct.coerceIn(0, 100))
            }
        }
    }

    private fun mapExtractorFlags(sampleFlags: Int): Int {
        var codecFlags = 0
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC) != 0) {
            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_KEY_FRAME
        }
        if ((sampleFlags and MediaExtractor.SAMPLE_FLAG_PARTIAL_FRAME) != 0) {
            codecFlags = codecFlags or MediaCodec.BUFFER_FLAG_PARTIAL_FRAME
        }
        return codecFlags
    }

    private fun findTrackIndex(extractor: MediaExtractor, mimePrefix: String): Int {
        for (i in 0 until extractor.trackCount) {
            val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME) ?: continue
            if (mime.startsWith(mimePrefix)) return i
        }
        return -1
    }

    private fun MediaFormat.getLongOrDefault(key: String, defaultVal: Long): Long {
        return if (containsKey(key)) runCatching { getLong(key) }.getOrDefault(defaultVal) else defaultVal
    }

    private fun MediaFormat.getIntOrDefault(key: String, defaultVal: Int): Int {
        return if (containsKey(key)) runCatching { getInteger(key) }.getOrDefault(defaultVal) else defaultVal
    }
}
