package com.mockmate.app.core.video

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import com.mockmate.app.core.audio.AudioFocusPolicy
import java.io.File

data class WavPcmSlice(
    val dataOffset: Int,
    val dataLength: Int,
    val sampleRate: Int,
    val channels: Int,
    val bitsPerSample: Int,
) {
    val durationMs: Long
        get() = (dataLength.toLong() * 1000L) / (sampleRate.toLong() * channels * (bitsPerSample / 8))
}

object WavHeader {
    fun parse24kMonoPcm(bytes: ByteArray): WavPcmSlice {
        require(bytes.size >= 44) { "WAV 文件头不完整" }
        require(ascii(bytes, 0, 4) == "RIFF" && ascii(bytes, 8, 4) == "WAVE") {
            "非法的 RIFF/WAVE 文件头"
        }
        var offset = 12
        var channels = 0
        var sampleRate = 0
        var bitsPerSample = 0
        var audioFormat = 0
        var foundFmt = false
        var dataOffset = -1
        var dataLength = 0

        while (offset + 8 <= bytes.size) {
            val chunkId = ascii(bytes, offset, 4)
            val chunkSize = leInt(bytes, offset + 4)
            val bodyStart = offset + 8
            if (chunkSize < 0 || bodyStart.toLong() + chunkSize.toLong() > bytes.size.toLong()) {
                throw IllegalArgumentException("WAV chunk 越界：$chunkId")
            }
            when (chunkId) {
                "fmt " -> {
                    require(chunkSize >= 16) { "WAV fmt chunk 不完整" }
                    audioFormat = leShort(bytes, bodyStart)
                    channels = leShort(bytes, bodyStart + 2)
                    sampleRate = leInt(bytes, bodyStart + 4)
                    bitsPerSample = leShort(bytes, bodyStart + 14)
                    foundFmt = true
                }
                "data" -> {
                    dataOffset = bodyStart
                    dataLength = chunkSize
                }
            }
            val padded = chunkSize + (chunkSize and 1)
            offset = bodyStart + padded
        }

        require(foundFmt && dataOffset >= 44 && dataLength >= 2) { "缺少有效 fmt 或 data 块" }
        require(audioFormat == 1 && channels == 1 && sampleRate == 24_000 && bitsPerSample == 16) {
            "仅支持 24kHz 单声道 PCM16 WAV（实际=$audioFormat/$channels/$sampleRate/$bitsPerSample）"
        }
        require(dataLength % 2 == 0) { "WAV PCM 样本字节数必须为偶数" }
        return WavPcmSlice(dataOffset, dataLength, sampleRate, channels, bitsPerSample)
    }

    private fun ascii(buf: ByteArray, offset: Int, len: Int): String =
        String(buf, offset, len, Charsets.US_ASCII)

    private fun leShort(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or ((buf[offset + 1].toInt() and 0xFF) shl 8)

    private fun leInt(buf: ByteArray, offset: Int): Int =
        (buf[offset].toInt() and 0xFF) or
            ((buf[offset + 1].toInt() and 0xFF) shl 8) or
            ((buf[offset + 2].toInt() and 0xFF) shl 16) or
            ((buf[offset + 3].toInt() and 0xFF) shl 24)
}

internal interface TtsTrackHandle {
    fun write(pcm: ByteArray, offset: Int, size: Int): Int
    fun setVolume(volume: Float)
    fun stop()
    fun release()
}

internal interface TtsTrackEngine {
    fun create24kMono(bufferBytes: Int): TtsTrackHandle
}

internal interface TtsFocusController {
    fun request(onChange: (Int) -> Unit): Boolean
    fun abandon()
}

/**
 * M4 视频模式专用播题播放器：直接向 AudioTrack 写入 24kHz PCM，并把同源样本
 * 实时分叉到录像编码器（确保佩戴有线/蓝牙耳机时仍完整录入面试官问题声音）。
 * 沿用 QuestionPlayer 的 generation 与焦点隔离设计。
 */
class TtsPcmPlayer internal constructor(
    private val trackEngine: TtsTrackEngine,
    private val focus: TtsFocusController,
) {
    constructor(context: Context) : this(
        AndroidTtsTrackEngine(),
        AndroidTtsFocusController(
            context.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager,
        ),
    )

    private class Playback(
        val generation: Long,
        val tag: String,
        val onFinished: (String) -> Unit,
        val onError: (String, String) -> Unit,
        @Volatile var stopping: Boolean = false,
        var track: TtsTrackHandle? = null,
        var thread: Thread? = null,
        var released: Boolean = false,
        var focusHeld: Boolean = false,
    )

    private val lock = Any()
    private var generation: Long = 0L
    private var current: Playback? = null

    val isPlaying: Boolean
        get() = synchronized(lock) { current?.released == false }

    fun play(
        file: File,
        tag: String,
        onPcm24kChunk: (ByteArray, Int) -> Unit,
        onFinished: (String) -> Unit,
        onError: (String, String) -> Unit,
    ): Boolean {
        stop()
        if (!file.exists() || file.length() <= 44) {
            onError(tag, "语音文件不存在或不完整")
            return false
        }
        val bytes = try {
            file.readBytes()
        } catch (e: Exception) {
            onError(tag, "读取语音文件失败：${e.javaClass.simpleName}")
            return false
        }
        val slice = try {
            WavHeader.parse24kMonoPcm(bytes)
        } catch (e: Exception) {
            onError(tag, e.message ?: "语音文件格式非法")
            return false
        }

        val playback: Playback
        synchronized(lock) {
            playback = Playback(generation, tag, onFinished, onError)
            val granted = focus.request { change ->
                var stopCurrent = false
                synchronized(lock) {
                    if (!isCurrentLocked(playback)) return@request
                    when (AudioFocusPolicy.actionFor(change)) {
                        AudioFocusPolicy.Action.STOP -> {
                            playback.stopping = true
                            stopCurrent = true
                        }
                        AudioFocusPolicy.Action.DUCK ->
                            runCatching { playback.track?.setVolume(0.2f) }
                        AudioFocusPolicy.Action.RESTORE ->
                            runCatching { playback.track?.setVolume(1f) }
                        AudioFocusPolicy.Action.IGNORE -> Unit
                    }
                }
                if (stopCurrent) {
                    finish(playback, "播放被系统或来电打断，可重新播放题目")
                }
            }
            if (!granted) {
                onError(tag, "无法获取音频焦点，请关闭其他正在播放的应用")
                return false
            }
            playback.focusHeld = true
            val track = try {
                trackEngine.create24kMono(CHUNK_BYTES * 4)
            } catch (e: Exception) {
                discardLocked(playback)
                onError(tag, "播放设备初始化失败：${e.javaClass.simpleName}")
                return false
            }
            playback.track = track
            current = playback
        }

        val worker = Thread({
            runPlaybackLoop(playback, bytes, slice, onPcm24kChunk)
        }, "MockMateTtsPcm").apply {
            isDaemon = true
            start()
        }
        synchronized(lock) {
            playback.thread = worker
        }
        return true
    }

    fun stop() {
        val playback: Playback?
        synchronized(lock) {
            generation += 1
            playback = current
            current = null
            playback?.stopping = true
        }
        if (playback != null) {
            releaseResources(playback, abandonFocus = true)
            playback.thread?.join(600)
        }
    }

    private fun runPlaybackLoop(
        playback: Playback,
        bytes: ByteArray,
        slice: WavPcmSlice,
        onPcm24kChunk: (ByteArray, Int) -> Unit,
    ) {
        var error: String? = null
        try {
            var pos = slice.dataOffset
            val end = slice.dataOffset + slice.dataLength
            val track = playback.track ?: return
            while (pos < end && !playback.stopping) {
                val len = minOf(CHUNK_BYTES, end - pos)
                val written = track.write(bytes, pos, len)
                if (written < 0) {
                    error = "音频写入失败（$written）"
                    break
                }
                if (written > 0) {
                    val copy = bytes.copyOfRange(pos, pos + written)
                    runCatching { onPcm24kChunk(copy, written) }
                    pos += written
                } else {
                    break
                }
            }
        } catch (e: Exception) {
            if (!playback.stopping) {
                error = "播报失败：${e.javaClass.simpleName}"
            }
        } finally {
            if (!playback.stopping || error != null) {
                finish(playback, error)
            } else {
                releaseResources(playback, abandonFocus = false)
            }
        }
    }

    private fun isCurrentLocked(playback: Playback): Boolean =
        playback.generation == generation && current === playback

    private fun finish(playback: Playback, error: String?) {
        val wasCurrent: Boolean
        synchronized(lock) {
            wasCurrent = isCurrentLocked(playback)
            if (wasCurrent) {
                generation += 1
                current = null
            }
        }
        releaseResources(playback, abandonFocus = wasCurrent)
        if (!wasCurrent) return
        if (error == null) playback.onFinished(playback.tag)
        else playback.onError(playback.tag, error)
    }

    private fun finishLocked(playback: Playback, error: String?) {
        val wasCurrent = isCurrentLocked(playback)
        if (wasCurrent) {
            generation += 1
            current = null
        }
        releaseResources(playback, abandonFocus = wasCurrent)
        if (!wasCurrent) return
        if (error == null) playback.onFinished(playback.tag)
        else playback.onError(playback.tag, error)
    }

    private fun discardLocked(playback: Playback) {
        if (isCurrentLocked(playback)) {
            generation += 1
            current = null
        }
        releaseResources(playback, abandonFocus = true)
    }

    private fun releaseResources(playback: Playback, abandonFocus: Boolean) {
        val handleToRelease: TtsTrackHandle?
        val doAbandonFocus: Boolean
        synchronized(lock) {
            if (!playback.released) {
                playback.released = true
                handleToRelease = playback.track
                playback.track = null
            } else {
                handleToRelease = null
            }
            doAbandonFocus = abandonFocus && playback.focusHeld
            if (doAbandonFocus) {
                playback.focusHeld = false
            }
        }
        handleToRelease?.let { handle ->
            runCatching { handle.stop() }
            runCatching { handle.release() }
        }
        if (doAbandonFocus) {
            focus.abandon()
        }
    }

    private class AndroidTtsTrackEngine : TtsTrackEngine {
        override fun create24kMono(bufferBytes: Int): TtsTrackHandle {
            val minSize = AudioTrack.getMinBufferSize(
                24_000,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
            ).coerceAtLeast(1024)
            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setSampleRate(24_000)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build(),
                )
                .setBufferSizeInBytes(maxOf(minSize, bufferBytes))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .build()
            track.play()
            return object : TtsTrackHandle {
                override fun write(pcm: ByteArray, offset: Int, size: Int): Int =
                    track.write(pcm, offset, size, AudioTrack.WRITE_BLOCKING)

                override fun setVolume(volume: Float) {
                    track.setVolume(volume)
                }

                override fun stop() {
                    runCatching { track.pause() }
                    runCatching { track.flush() }
                    runCatching { track.stop() }
                }

                override fun release() {
                    runCatching { track.release() }
                }
            }
        }
    }

    private class AndroidTtsFocusController(
        private val audioManager: AudioManager,
    ) : TtsFocusController {
        private var request: AudioFocusRequest? = null

        override fun request(onChange: (Int) -> Unit): Boolean {
            abandon()
            val next = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build(),
                )
                .setOnAudioFocusChangeListener { change -> onChange(change) }
                .build()
            val granted = audioManager.requestAudioFocus(next) ==
                AudioManager.AUDIOFOCUS_REQUEST_GRANTED
            if (granted) request = next
            return granted
        }

        override fun abandon() {
            request?.let { runCatching { audioManager.abandonAudioFocusRequest(it) } }
            request = null
        }
    }

    companion object {
        // 24kHz * 16bit * mono * 20ms = 960 bytes
        private const val CHUNK_BYTES = 960
    }
}
