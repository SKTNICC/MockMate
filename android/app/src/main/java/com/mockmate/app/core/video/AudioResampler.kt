package com.mockmate.app.core.video

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

/**
 * 纯 Kotlin 音频重采样与非阻塞旁路缓冲。
 *
 * M4 视频 AAC 编码器固定采用 48,000 Hz / 单声道：
 * - 服务端 TTS WAV 为 24,000 Hz PCM16LE → 2× 线性插值到 48,000 Hz；
 * - 客户端录音为 16,000 Hz PCM16LE → 3× 线性插值到 48,000 Hz。
 */
object AudioResampler {
    data class ResampleResult(
        val bytes: ByteArray,
        val lastSample: Short?,
    )

    fun upsample2x24kTo48k(
        pcm24k: ByteArray,
        length: Int = pcm24k.size,
        prevSample: Short? = null,
    ): ResampleResult {
        val usable = length.coerceAtMost(pcm24k.size).let { it - (it % 2) }
        if (usable <= 0) return ResampleResult(ByteArray(0), prevSample)
        val inSamples = usable / 2
        val out = ByteArray(inSamples * 4)
        var prev = prevSample
        var outIdx = 0
        for (i in 0 until inSamples) {
            val curr = readPcm16Le(pcm24k, i * 2)
            val p = (prev ?: curr).toInt()
            val c = curr.toInt()
            val mid = ((p + c) / 2).toShort()
            writePcm16Le(out, outIdx, mid)
            writePcm16Le(out, outIdx + 2, curr)
            outIdx += 4
            prev = curr
        }
        return ResampleResult(out, prev)
    }

    fun upsample3x16kTo48k(
        pcm16k: ByteArray,
        length: Int = pcm16k.size,
        prevSample: Short? = null,
    ): ResampleResult {
        val usable = length.coerceAtMost(pcm16k.size).let { it - (it % 2) }
        if (usable <= 0) return ResampleResult(ByteArray(0), prevSample)
        val inSamples = usable / 2
        val out = ByteArray(inSamples * 6)
        var prev = prevSample
        var outIdx = 0
        for (i in 0 until inSamples) {
            val curr = readPcm16Le(pcm16k, i * 2)
            val p = (prev ?: curr).toInt()
            val c = curr.toInt()
            val s1 = ((2 * p + c) / 3).toShort()
            val s2 = ((p + 2 * c) / 3).toShort()
            writePcm16Le(out, outIdx, s1)
            writePcm16Le(out, outIdx + 2, s2)
            writePcm16Le(out, outIdx + 4, curr)
            outIdx += 6
            prev = curr
        }
        return ResampleResult(out, prev)
    }

    private fun readPcm16Le(buf: ByteArray, offset: Int): Short {
        val lo = buf[offset].toInt() and 0xFF
        val hi = buf[offset + 1].toInt()
        return ((hi shl 8) or lo).toShort()
    }

    private fun writePcm16Le(buf: ByteArray, offset: Int, sample: Short) {
        val v = sample.toInt()
        buf[offset] = (v and 0xFF).toByte()
        buf[offset + 1] = ((v ushr 8) and 0xFF).toByte()
    }
}

/**
 * 录像音频旁路队列：写入永不阻塞 VoiceRecorder 或 TtsPcmPlayer；
 * 当编码器暂时繁忙导致队列满时仅丢弃旁路帧并计数，绝不反压 M3 录音主路。
 */
class NonBlockingPcmQueue(capacityChunks: Int = 96) {
    private val queue = ArrayBlockingQueue<ByteArray>(capacityChunks.coerceAtLeast(4))
    private val dropped = AtomicLong(0L)

    val droppedChunks: Long
        get() = dropped.get()

    val size: Int
        get() = queue.size

    fun offer(pcm48k: ByteArray): Boolean {
        if (pcm48k.isEmpty()) return true
        val accepted = queue.offer(pcm48k)
        if (!accepted) {
            dropped.incrementAndGet()
        }
        return accepted
    }

    fun poll(timeoutMs: Long): ByteArray? =
        queue.poll(timeoutMs, TimeUnit.MILLISECONDS)

    fun clear() {
        queue.clear()
    }
}
