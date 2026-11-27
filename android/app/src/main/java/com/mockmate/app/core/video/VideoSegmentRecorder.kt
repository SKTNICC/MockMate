package com.mockmate.app.core.video

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.media.MediaMuxer
import android.view.Surface
import java.io.File
import java.nio.ByteBuffer
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

data class SegmentCaptureResult(
    val ok: Boolean,
    val file: File?,
    val durationMs: Long,
    val byteLength: Long,
    val error: String? = null,
)

/**
 * 单个事件分段录制器：
 * - 视频输入来自 GlVideoCompositor 推帧的 MediaCodec Surface（720×1280, 30fps, H.264）；
 * - 音频输入来自 NonBlockingPcmQueue 的 48kHz 单声道 PCM（24kHz TTS 2× 或 16kHz 麦克风 3×）；
 * - 双轨同步写入 .part 临时文件，正常封存后原子转正为分段 MP4。
 */
class VideoSegmentRecorder(
    private val compositor: GlVideoCompositor,
) {
    private class PendingMuxSample(
        val isVideo: Boolean,
        val data: ByteBuffer,
        val info: MediaCodec.BufferInfo,
    )

    private val stateLock = Any()
    private val muxerLock = Any()

    @Volatile private var recording = false
    @Volatile private var stopping = false
    @Volatile private var fatalError: String? = null

    private var targetFile: File? = null
    private var partFile: File? = null
    private var pcmQueue: NonBlockingPcmQueue? = null

    private var videoEncoder: MediaCodec? = null
    private var audioEncoder: MediaCodec? = null
    private var encoderInputSurface: Surface? = null
    private var muxer: MediaMuxer? = null

    private var videoTrackIndex = -1
    private var audioTrackIndex = -1
    private var muxerStarted = false
    private val pendingSamples = mutableListOf<PendingMuxSample>()
    private var lastMuxVideoPtsUs = -1L
    private var lastMuxAudioPtsUs = -1L

    private var startNanos = 0L
    private var videoThread: Thread? = null
    private var audioThread: Thread? = null
    private var audioEosLatch: CountDownLatch? = null
    private var videoEosLatch: CountDownLatch? = null

    val isRecording: Boolean
        get() = recording

    fun start(outputFile: File, queue: NonBlockingPcmQueue): Boolean {
        synchronized(stateLock) {
            if (recording) return false
            fatalError = null
            stopping = false
            outputFile.parentFile?.mkdirs()
            outputFile.delete()
            val stagingPart = File(outputFile.parentFile, ".part-${outputFile.name}")
            stagingPart.delete()

            targetFile = outputFile
            partFile = stagingPart
            pcmQueue = queue
            videoTrackIndex = -1
            audioTrackIndex = -1
            muxerStarted = false
            pendingSamples.clear()
            lastMuxVideoPtsUs = -1L
            lastMuxAudioPtsUs = -1L

            return try {
                val videoFormat = MediaFormat.createVideoFormat(
                    MediaFormat.MIMETYPE_VIDEO_AVC,
                    GlVideoCompositor.VIDEO_WIDTH,
                    GlVideoCompositor.VIDEO_HEIGHT,
                ).apply {
                    setInteger(
                        MediaFormat.KEY_COLOR_FORMAT,
                        MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface,
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, VIDEO_BIT_RATE)
                    setInteger(MediaFormat.KEY_FRAME_RATE, GlVideoCompositor.FPS)
                    setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1)
                }
                val vCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_VIDEO_AVC)
                vCodec.configure(videoFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                val inputSurface = vCodec.createInputSurface()
                vCodec.start()

                val audioFormat = MediaFormat.createAudioFormat(
                    MediaFormat.MIMETYPE_AUDIO_AAC,
                    AUDIO_SAMPLE_RATE,
                    1,
                ).apply {
                    setInteger(
                        MediaFormat.KEY_AAC_PROFILE,
                        MediaCodecInfo.CodecProfileLevel.AACObjectLC,
                    )
                    setInteger(MediaFormat.KEY_BIT_RATE, AUDIO_BIT_RATE)
                    setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 32_768)
                }
                val aCodec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
                aCodec.configure(audioFormat, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
                aCodec.start()

                val mediaMuxer = MediaMuxer(
                    stagingPart.absolutePath,
                    MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4,
                )

                videoEncoder = vCodec
                audioEncoder = aCodec
                encoderInputSurface = inputSurface
                muxer = mediaMuxer
                startNanos = System.nanoTime()
                recording = true
                videoEosLatch = CountDownLatch(1)
                audioEosLatch = CountDownLatch(1)

                compositor.attachEncoderSurface(inputSurface, startNanos) {}
                videoThread = Thread({ runVideoDrainLoop(vCodec) }, "MockMateVidEnc").apply {
                    isDaemon = true
                    start()
                }
                audioThread = Thread({ runAudioEncodeLoop(aCodec, queue) }, "MockMateAudEnc").apply {
                    isDaemon = true
                    start()
                }
                true
            } catch (e: Exception) {
                fatalError = "视频编码器启动失败：${e.javaClass.simpleName}"
                cleanupOnFailure()
                false
            }
        }
    }

    fun stop(): SegmentCaptureResult {
        val vCodec: MediaCodec?
        val vThread: Thread?
        val aThread: Thread?
        val outFile: File?
        val stagingPart: File?
        val vLatch: CountDownLatch?
        val aLatch: CountDownLatch?
        val elapsedMs: Long

        synchronized(stateLock) {
            if (!recording) {
                return SegmentCaptureResult(false, null, 0L, 0L, fatalError ?: "当前未在录制")
            }
            stopping = true
            recording = false
            vCodec = videoEncoder
            vThread = videoThread
            aThread = audioThread
            outFile = targetFile
            stagingPart = partFile
            vLatch = videoEosLatch
            aLatch = audioEosLatch
            elapsedMs = ((System.nanoTime() - startNanos) / 1_000_000L).coerceAtLeast(1L)
        }

        compositor.detachEncoderSurface()
        runCatching { vCodec?.signalEndOfInputStream() }
        vLatch?.await(2_500, TimeUnit.MILLISECONDS)
        aLatch?.await(2_500, TimeUnit.MILLISECONDS)
        vThread?.join(1_000)
        aThread?.join(1_000)

        var error = fatalError
        var sealed: File? = null
        synchronized(muxerLock) {
            if (muxerStarted) {
                runCatching { muxer?.stop() }.onFailure { err ->
                    if (error == null) error = "分段封存失败：${err.javaClass.simpleName}"
                }
            } else if (error == null) {
                error = "视频分段未产生完整音画轨道"
            }
            runCatching { muxer?.release() }
            muxer = null
            pendingSamples.clear()
        }

        releaseCodecs()
        if (error == null && stagingPart != null && outFile != null && stagingPart.exists() && stagingPart.length() > 0) {
            if (stagingPart.renameTo(outFile)) {
                sealed = outFile
            } else {
                error = "分段重命名失败"
            }
        }
        if (sealed == null) {
            stagingPart?.delete()
            outFile?.delete()
        }
        val finalDuration = maxOf(lastMuxVideoPtsUs / 1000L, lastMuxAudioPtsUs / 1000L, elapsedMs)
        return SegmentCaptureResult(
            ok = sealed != null && error == null,
            file = sealed,
            durationMs = if (sealed != null) finalDuration else 0L,
            byteLength = sealed?.length() ?: 0L,
            error = error,
        )
    }

    private fun runVideoDrainLoop(codec: MediaCodec) {
        val info = MediaCodec.BufferInfo()
        try {
            while (true) {
                val idx = codec.dequeueOutputBuffer(info, 15_000L)
                when {
                    idx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                        synchronized(muxerLock) {
                            if (videoTrackIndex < 0 && muxer != null) {
                                videoTrackIndex = muxer!!.addTrack(codec.outputFormat)
                                tryStartMuxerLocked()
                            }
                        }
                    }
                    idx >= 0 -> {
                        val outBuf = codec.getOutputBuffer(idx)
                        if (outBuf != null && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                            outBuf.position(info.offset)
                            outBuf.limit(info.offset + info.size)
                            val copy = ByteBuffer.allocateDirect(info.size).apply {
                                put(outBuf)
                                flip()
                            }
                            val copyInfo = MediaCodec.BufferInfo().apply {
                                set(0, info.size, info.presentationTimeUs, info.flags)
                            }
                            writeMuxSample(isVideo = true, data = copy, info = copyInfo)
                        }
                        codec.releaseOutputBuffer(idx, false)
                        if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            break
                        }
                    }
                    idx == MediaCodec.INFO_TRY_AGAIN_LATER -> {
                        if (stopping && !recording && Thread.currentThread().isInterrupted) break
                    }
                }
            }
        } catch (e: Exception) {
            if (fatalError == null) fatalError = "视频编码异常：${e.javaClass.simpleName}"
        } finally {
            videoEosLatch?.countDown()
        }
    }

    private fun runAudioEncodeLoop(codec: MediaCodec, queue: NonBlockingPcmQueue) {
        val info = MediaCodec.BufferInfo()
        var pendingPcm = ByteArray(0)
        var totalSamples = 0L
        var inputDone = false
        var outputDone = false
        val silenceChunk = ByteArray(AUDIO_FRAME_BYTES)

        try {
            while (!outputDone) {
                if (!inputDone) {
                    val chunk = queue.poll(12L)
                    if (chunk != null && chunk.isNotEmpty()) {
                        pendingPcm = concatBytes(pendingPcm, chunk)
                    } else if (!stopping) {
                        val expectedSamples = ((System.nanoTime() - startNanos).coerceAtLeast(0L) * AUDIO_SAMPLE_RATE) / 1_000_000_000L
                        if (totalSamples + pendingPcm.size / 2 + AUDIO_FRAME_SAMPLES < expectedSamples) {
                            pendingPcm = concatBytes(pendingPcm, silenceChunk)
                        }
                    }

                    while (pendingPcm.size >= AUDIO_FRAME_BYTES) {
                        val inIdx = codec.dequeueInputBuffer(5_000L)
                        if (inIdx < 0) break
                        val inBuf = codec.getInputBuffer(inIdx) ?: break
                        inBuf.clear()
                        inBuf.put(pendingPcm, 0, AUDIO_FRAME_BYTES)
                        val ptsUs = totalSamples * 1_000_000L / AUDIO_SAMPLE_RATE
                        codec.queueInputBuffer(inIdx, 0, AUDIO_FRAME_BYTES, ptsUs, 0)
                        totalSamples += AUDIO_FRAME_SAMPLES
                        pendingPcm = pendingPcm.copyOfRange(AUDIO_FRAME_BYTES, pendingPcm.size)
                    }

                    if (stopping && queue.size == 0) {
                        if (pendingPcm.isNotEmpty()) {
                            val inIdx = codec.dequeueInputBuffer(5_000L)
                            if (inIdx >= 0) {
                                val inBuf = codec.getInputBuffer(inIdx)
                                if (inBuf != null) {
                                    inBuf.clear()
                                    inBuf.put(pendingPcm)
                                    val ptsUs = totalSamples * 1_000_000L / AUDIO_SAMPLE_RATE
                                    codec.queueInputBuffer(
                                        inIdx,
                                        0,
                                        pendingPcm.size,
                                        ptsUs,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                    )
                                    inputDone = true
                                }
                            }
                        } else {
                            val inIdx = codec.dequeueInputBuffer(5_000L)
                            if (inIdx >= 0) {
                                val ptsUs = totalSamples * 1_000_000L / AUDIO_SAMPLE_RATE
                                codec.queueInputBuffer(
                                    inIdx,
                                    0,
                                    0,
                                    ptsUs,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM,
                                )
                                inputDone = true
                            }
                        }
                    }
                }

                while (true) {
                    val outIdx = codec.dequeueOutputBuffer(info, 5_000L)
                    when {
                        outIdx == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED -> {
                            synchronized(muxerLock) {
                                if (audioTrackIndex < 0 && muxer != null) {
                                    audioTrackIndex = muxer!!.addTrack(codec.outputFormat)
                                    tryStartMuxerLocked()
                                }
                            }
                        }
                        outIdx >= 0 -> {
                            val outBuf = codec.getOutputBuffer(outIdx)
                            if (outBuf != null && (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0) {
                                outBuf.position(info.offset)
                                outBuf.limit(info.offset + info.size)
                                val copy = ByteBuffer.allocateDirect(info.size).apply {
                                    put(outBuf)
                                    flip()
                                }
                                val copyInfo = MediaCodec.BufferInfo().apply {
                                    set(0, info.size, info.presentationTimeUs, info.flags)
                                }
                                writeMuxSample(isVideo = false, data = copy, info = copyInfo)
                            }
                            codec.releaseOutputBuffer(outIdx, false)
                            if ((info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                                outputDone = true
                                break
                            }
                        }
                        else -> break
                    }
                }
            }
        } catch (e: Exception) {
            if (fatalError == null) fatalError = "音频编码异常：${e.javaClass.simpleName}"
        } finally {
            audioEosLatch?.countDown()
        }
    }

    private fun tryStartMuxerLocked() {
        if (!muxerStarted && videoTrackIndex >= 0 && audioTrackIndex >= 0 && muxer != null) {
            muxer!!.start()
            muxerStarted = true
            pendingSamples.forEach { writeSampleLocked(it.isVideo, it.data, it.info) }
            pendingSamples.clear()
        }
    }

    private fun writeMuxSample(isVideo: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        synchronized(muxerLock) {
            if (!muxerStarted) {
                if (pendingSamples.size < MAX_PENDING_SAMPLES) {
                    pendingSamples.add(PendingMuxSample(isVideo, data, info))
                }
                return
            }
            writeSampleLocked(isVideo, data, info)
        }
    }

    private fun writeSampleLocked(isVideo: Boolean, data: ByteBuffer, info: MediaCodec.BufferInfo) {
        val m = muxer ?: return
        val track = if (isVideo) videoTrackIndex else audioTrackIndex
        if (track < 0) return
        if (isVideo) {
            if (info.presentationTimeUs <= lastMuxVideoPtsUs) {
                info.presentationTimeUs = lastMuxVideoPtsUs + 1_000L
            }
            lastMuxVideoPtsUs = info.presentationTimeUs
        } else {
            if (info.presentationTimeUs <= lastMuxAudioPtsUs) {
                info.presentationTimeUs = lastMuxAudioPtsUs + 1_000L
            }
            lastMuxAudioPtsUs = info.presentationTimeUs
        }
        m.writeSampleData(track, data, info)
    }

    private fun cleanupOnFailure() {
        recording = false
        stopping = true
        compositor.detachEncoderSurface()
        synchronized(muxerLock) {
            runCatching { if (muxerStarted) muxer?.stop() }
            runCatching { muxer?.release() }
            muxer = null
            pendingSamples.clear()
        }
        releaseCodecs()
        partFile?.delete()
        targetFile?.delete()
    }

    private fun releaseCodecs() {
        runCatching { videoEncoder?.stop() }
        runCatching { videoEncoder?.release() }
        videoEncoder = null
        runCatching { encoderInputSurface?.release() }
        encoderInputSurface = null
        runCatching { audioEncoder?.stop() }
        runCatching { audioEncoder?.release() }
        audioEncoder = null
    }

    private fun concatBytes(first: ByteArray, second: ByteArray): ByteArray {
        if (first.isEmpty()) return second
        if (second.isEmpty()) return first
        return ByteArray(first.size + second.size).also { out ->
            System.arraycopy(first, 0, out, 0, first.size)
            System.arraycopy(second, 0, out, first.size, second.size)
        }
    }

    companion object {
        const val AUDIO_SAMPLE_RATE = 48_000
        private const val VIDEO_BIT_RATE = 2_500_000
        private const val AUDIO_BIT_RATE = 96_000
        private const val AUDIO_FRAME_SAMPLES = 1024
        private const val AUDIO_FRAME_BYTES = AUDIO_FRAME_SAMPLES * 2
        private const val MAX_PENDING_SAMPLES = 360
    }
}
