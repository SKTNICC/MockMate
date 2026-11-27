package com.mockmate.app.core.video

import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.FileOutputStream
import java.nio.ByteBuffer

data class InspectedSegment(
    val valid: Boolean,
    val durationUs: Long = 0L,
    val hasVideo: Boolean = false,
    val hasAudio: Boolean = false,
)

data class ConcatResult(
    val ok: Boolean,
    val durationMs: Long = 0L,
    val byteLength: Long = 0L,
    val error: String? = null,
)

data class QuestionAssemblyResult(
    val status: VideoRecordStatus,
    val finalFile: File?,
    val durationMs: Long,
    val byteLength: Long,
    val assembledSegmentCount: Int,
    val issueReason: String? = null,
)

interface SegmentInspector {
    fun inspect(file: File): InspectedSegment
}

interface SegmentConcatenator {
    fun concatenate(files: List<File>, outputFile: File): ConcatResult
}

/**
 * 基于 MediaExtractor + MediaMuxer 的无重编码分段拼接器：
 * 同题全部有效分段使用一致的 720×1280 H.264 + 48kHz AAC-LC 规格，按真实发生顺序
 * 流拷贝并累积单调 PTS 偏移，几百毫秒内原子落盘。
 */
class AndroidSegmentInspector : SegmentInspector {
    override fun inspect(file: File): InspectedSegment {
        if (!file.exists() || file.length() <= 0L) return InspectedSegment(false)
        val extractor = MediaExtractor()
        return try {
            extractor.setDataSource(file.absolutePath)
            val tracks = extractor.trackCount
            if (tracks <= 0) return InspectedSegment(false)
            var hasVideo = false
            var hasAudio = false
            var maxDur = 0L
            for (i in 0 until tracks) {
                val fmt = extractor.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/")) hasVideo = true
                if (mime.startsWith("audio/")) hasAudio = true
                if (fmt.containsKey(MediaFormat.KEY_DURATION)) {
                    maxDur = maxOf(maxDur, fmt.getLong(MediaFormat.KEY_DURATION))
                }
            }
            if (!hasVideo && !hasAudio) return InspectedSegment(false)
            InspectedSegment(valid = true, durationUs = maxDur, hasVideo = hasVideo, hasAudio = hasAudio)
        } catch (_: Exception) {
            InspectedSegment(false)
        } finally {
            runCatching { extractor.release() }
        }
    }
}

class AndroidSegmentConcatenator : SegmentConcatenator {
    override fun concatenate(files: List<File>, outputFile: File): ConcatResult {
        if (files.isEmpty()) return ConcatResult(false, error = "没有可拼接的分段")
        outputFile.parentFile?.mkdirs()
        val partFile = File(outputFile.parentFile, ".part-${outputFile.name}")
        partFile.delete()

        var videoFormat: MediaFormat? = null
        var audioFormat: MediaFormat? = null
        val probe = MediaExtractor()
        try {
            probe.setDataSource(files.first().absolutePath)
            for (i in 0 until probe.trackCount) {
                val fmt = probe.getTrackFormat(i)
                val mime = fmt.getString(MediaFormat.KEY_MIME).orEmpty()
                if (mime.startsWith("video/") && videoFormat == null) videoFormat = fmt
                if (mime.startsWith("audio/") && audioFormat == null) audioFormat = fmt
            }
        } catch (e: Exception) {
            return ConcatResult(false, error = "读取首段轨道失败：${e.javaClass.simpleName}")
        } finally {
            runCatching { probe.release() }
        }

        if (videoFormat == null && audioFormat == null) {
            return ConcatResult(false, error = "分段不包含音视频轨")
        }

        var muxer: MediaMuxer? = null
        var muxerStarted = false
        return try {
            val m = MediaMuxer(partFile.absolutePath, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
            muxer = m
            val outVideoIdx = videoFormat?.let { m.addTrack(it) } ?: -1
            val outAudioIdx = audioFormat?.let { m.addTrack(it) } ?: -1
            m.start()
            muxerStarted = true

            val buffer = ByteBuffer.allocateDirect(SAMPLE_BUFFER_BYTES)
            val info = MediaCodec.BufferInfo()
            var baseOffsetUs = 0L
            var lastVideoPtsUs = -1L
            var lastAudioPtsUs = -1L

            for (seg in files) {
                val extractor = MediaExtractor()
                try {
                    extractor.setDataSource(seg.absolutePath)
                    var inVideoIdx = -1
                    var inAudioIdx = -1
                    for (i in 0 until extractor.trackCount) {
                        val mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME).orEmpty()
                        if (mime.startsWith("video/") && inVideoIdx < 0 && outVideoIdx >= 0) {
                            inVideoIdx = i
                            extractor.selectTrack(i)
                        } else if (mime.startsWith("audio/") && inAudioIdx < 0 && outAudioIdx >= 0) {
                            inAudioIdx = i
                            extractor.selectTrack(i)
                        }
                    }

                    var segMaxRelPtsUs = 0L
                    while (true) {
                        buffer.clear()
                        val sampleSize = extractor.readSampleData(buffer, 0)
                        if (sampleSize < 0) break
                        val srcTrack = extractor.sampleTrackIndex
                        val sampleTimeUs = extractor.sampleTime.coerceAtLeast(0L)
                        segMaxRelPtsUs = maxOf(segMaxRelPtsUs, sampleTimeUs)
                        val flags = extractor.sampleFlags
                        var ptsUs = baseOffsetUs + sampleTimeUs

                        when (srcTrack) {
                            inVideoIdx -> {
                                if (ptsUs <= lastVideoPtsUs) ptsUs = lastVideoPtsUs + 1_000L
                                lastVideoPtsUs = ptsUs
                                info.set(0, sampleSize, ptsUs, flags)
                                m.writeSampleData(outVideoIdx, buffer, info)
                            }
                            inAudioIdx -> {
                                if (ptsUs <= lastAudioPtsUs) ptsUs = lastAudioPtsUs + 1_000L
                                lastAudioPtsUs = ptsUs
                                info.set(0, sampleSize, ptsUs, flags)
                                m.writeSampleData(outAudioIdx, buffer, info)
                            }
                        }
                        extractor.advance()
                    }
                    baseOffsetUs += segMaxRelPtsUs + SEGMENT_GAP_US
                } finally {
                    runCatching { extractor.release() }
                }
            }

            m.stop()
            muxerStarted = false
            m.release()
            muxer = null

            FileOutputStream(partFile, true).use { it.fd.sync() }
            outputFile.delete()
            if (!partFile.renameTo(outputFile)) {
                partFile.delete()
                return ConcatResult(false, error = "成品录像原子落盘失败")
            }
            val totalDurationMs = maxOf(lastVideoPtsUs / 1000L, lastAudioPtsUs / 1000L, 1L)
            ConcatResult(true, durationMs = totalDurationMs, byteLength = outputFile.length())
        } catch (e: Exception) {
            if (muxerStarted) runCatching { muxer?.stop() }
            runCatching { muxer?.release() }
            partFile.delete()
            outputFile.delete()
            ConcatResult(false, error = "拼接失败：${e.javaClass.simpleName}")
        }
    }

    companion object {
        private const val SAMPLE_BUFFER_BYTES = 1024 * 1024
        private const val SEGMENT_GAP_US = 33_333L
    }
}

class VideoQuestionAssembler(
    private val inspector: SegmentInspector = AndroidSegmentInspector(),
    private val concatenator: SegmentConcatenator = AndroidSegmentConcatenator(),
) {
    fun assemble(
        manifest: QuestionStagingManifest,
        stagingDir: File,
        finalOutputFile: File,
    ): QuestionAssemblyResult {
        val validFiles = mutableListOf<File>()
        var droppedOrMissing = 0

        for (entry in manifest.segments.sortedBy { it.seq }) {
            val segFile = File(stagingDir, entry.fileName)
            val inspected = inspector.inspect(segFile)
            if (inspected.valid) {
                validFiles.add(segFile)
            } else {
                droppedOrMissing += 1
            }
        }

        if (validFiles.isEmpty()) {
            finalOutputFile.delete()
            val reason = when {
                manifest.issueNotes.isNotEmpty() -> manifest.issueNotes.joinToString("；")
                droppedOrMissing > 0 -> "本地录像分段未封存或已损坏，无法生成可播视频"
                else -> "本题未录制有效视频分段"
            }
            return QuestionAssemblyResult(
                status = VideoRecordStatus.UNAVAILABLE,
                finalFile = null,
                durationMs = 0L,
                byteLength = 0L,
                assembledSegmentCount = 0,
                issueReason = reason,
            )
        }

        val concat = concatenator.concatenate(validFiles, finalOutputFile)
        if (!concat.ok || !finalOutputFile.exists() || finalOutputFile.length() <= 0L) {
            finalOutputFile.delete()
            return QuestionAssemblyResult(
                status = VideoRecordStatus.FAILED,
                finalFile = null,
                durationMs = 0L,
                byteLength = 0L,
                assembledSegmentCount = 0,
                issueReason = concat.error ?: "视频拼接失败",
            )
        }

        val partial = droppedOrMissing > 0 || manifest.hadFailureOrFallback
        val notes = buildList {
            if (droppedOrMissing > 0) add("已过滤 $droppedOrMissing 个未完整封存或损坏片段")
            addAll(manifest.issueNotes)
        }
        return QuestionAssemblyResult(
            status = if (partial) VideoRecordStatus.PARTIAL else VideoRecordStatus.COMPLETE,
            finalFile = finalOutputFile,
            durationMs = concat.durationMs,
            byteLength = concat.byteLength,
            assembledSegmentCount = validFiles.size,
            issueReason = if (partial) notes.distinct().joinToString("；").ifBlank { "录制未完整完成" } else null,
        )
    }
}
