package com.mockmate.app

import com.mockmate.app.core.audio.AudioFocusPolicy
import com.mockmate.app.core.audio.VoiceFileCipher
import com.mockmate.app.core.audio.VoicePhase
import com.mockmate.app.core.audio.VoiceRecorder
import com.mockmate.app.core.video.AudioResampler
import com.mockmate.app.core.video.ConcatResult
import com.mockmate.app.core.video.DigitalHumanCatalog
import com.mockmate.app.core.video.DigitalHumanState
import com.mockmate.app.core.video.GlVideoCompositor
import com.mockmate.app.core.video.InspectedSegment
import com.mockmate.app.core.video.LocalVideoRecord
import com.mockmate.app.core.video.NonBlockingPcmQueue
import com.mockmate.app.core.video.QuestionStagingManifest
import com.mockmate.app.core.video.SegmentConcatenator
import com.mockmate.app.core.video.SegmentInspector
import com.mockmate.app.core.video.StagedSegmentEntry
import com.mockmate.app.core.video.TtsFocusController
import com.mockmate.app.core.video.TtsPcmPlayer
import com.mockmate.app.core.video.TtsTrackEngine
import com.mockmate.app.core.video.TtsTrackHandle
import com.mockmate.app.core.video.VideoQuestionAssembler
import com.mockmate.app.core.video.VideoQuotaPolicy
import com.mockmate.app.core.video.VideoRecordStatus
import com.mockmate.app.core.video.VideoSegmentKind
import com.mockmate.app.core.video.WavHeader
import com.mockmate.app.core.video.InMemoryVideoRecordStorage
import com.mockmate.app.core.video.digitalHumanStateFor
import com.mockmate.app.core.video.formatSubtitleLines
import com.mockmate.app.core.video.recoverPendingStaging
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class M4VideoPipelineTest {
    @get:Rule
    val temp = TemporaryFolder()

    private fun pcm16Bytes(vararg samples: Short): ByteArray {
        val buf = ByteBuffer.allocate(samples.size * 2).order(ByteOrder.LITTLE_ENDIAN)
        samples.forEach { buf.putShort(it) }
        return buf.array()
    }

    private fun readPcm16(bytes: ByteArray): List<Short> {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        return List(bytes.size / 2) { buf.short }
    }

    private fun wav24kMono(pcmBytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + pcmBytes.size)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16) // PCM fmt size
        header.putShort(1) // PCM format
        header.putShort(1) // mono
        header.putInt(24_000) // sample rate
        header.putInt(24_000 * 2) // byte rate
        header.putShort(2) // block align
        header.putShort(16) // bits per sample
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(pcmBytes.size)
        out.write(header.array())
        out.write(pcmBytes)
        return out.toByteArray()
    }

    @Test
    fun digitalHumanStateMappingAndFallbackCatalog() {
        assertFalse(DigitalHumanCatalog.SPEAKING_USING_THINKING_FALLBACK)
        assertEquals(
            listOf(DigitalHumanState.LISTENING, DigitalHumanState.THINKING, DigitalHumanState.SPEAKING),
            DigitalHumanCatalog.activeDecodedStates(),
        )
        assertEquals(
            DigitalHumanState.SPEAKING,
            digitalHumanStateFor(VoicePhase.PLAYING, "awaiting_answer", "active"),
        )
        assertEquals(
            DigitalHumanState.LISTENING,
            digitalHumanStateFor(VoicePhase.RECORDING, "awaiting_answer", "active"),
        )
        assertEquals(
            DigitalHumanState.LISTENING,
            digitalHumanStateFor(VoicePhase.REVIEW, "awaiting_answer", "active"),
        )
        assertEquals(
            DigitalHumanState.THINKING,
            digitalHumanStateFor(VoicePhase.TRANSCRIBING, "awaiting_answer", "active"),
        )
        assertEquals(
            DigitalHumanState.THINKING,
            digitalHumanStateFor(VoicePhase.IDLE, "deciding_follow_up", "active"),
        )
        assertEquals(
            DigitalHumanState.THINKING,
            digitalHumanStateFor(VoicePhase.IDLE, "closed", "ended"),
        )
        assertEquals(
            DigitalHumanState.THINKING,
            digitalHumanStateFor(VoicePhase.IDLE, "awaiting_answer", "paused"),
        )
    }

    @Test
    fun subtitleLinesAndCenterCropMath() {
        val lines = formatSubtitleLines(
            "第一行比较长需要自动按每行十个字符进行拆行并且超出最大行数后加上省略号",
            maxCharsPerLine = 10,
            maxLines = 3,
        )
        assertEquals(3, lines.size)
        assertTrue(lines.last().endsWith("…"))
        assertEquals(emptyList<String>(), formatSubtitleLines("   "))

        val (sx, sy) = GlVideoCompositor.centerCropScale(1280, 720, 720, 1280)
        assertTrue(sx < 1f)
        assertEquals(1f, sy, 0.0001f)
    }

    @Test
    fun audioResampler2xAnd3xMaintainChunkContinuityAndSafety() {
        // 2x: 24k -> 48k
        val c1 = AudioResampler.upsample2x24kTo48k(pcm16Bytes(0, 100))
        assertEquals(listOf<Short>(0, 0, 50, 100), readPcm16(c1.bytes))
        val c2 = AudioResampler.upsample2x24kTo48k(pcm16Bytes(200), prevSample = c1.lastSample)
        assertEquals(listOf<Short>(150, 200), readPcm16(c2.bytes))

        // 3x: 16k -> 48k
        val m1 = AudioResampler.upsample3x16kTo48k(pcm16Bytes(0, 300))
        assertEquals(listOf<Short>(0, 0, 0, 100, 200, 300), readPcm16(m1.bytes))
        val m2 = AudioResampler.upsample3x16kTo48k(pcm16Bytes(600), prevSample = m1.lastSample)
        assertEquals(listOf<Short>(400, 500, 600), readPcm16(m2.bytes))

        // 奇数字节安全忽略尾字节
        val odd = AudioResampler.upsample2x24kTo48k(byteArrayOf(10, 0, 99), length = 3)
        assertEquals(4, odd.bytes.size)
        val empty = AudioResampler.upsample3x16kTo48k(byteArrayOf(1), length = 1)
        assertEquals(0, empty.bytes.size)
    }

    @Test
    fun nonBlockingQueueDropsOverflowWithoutBlocking() {
        val queue = NonBlockingPcmQueue(capacityChunks = 4)
        repeat(4) { assertTrue(queue.offer(byteArrayOf(1, 2))) }
        assertFalse(queue.offer(byteArrayOf(3, 4)))
        assertEquals(1L, queue.droppedChunks)
        assertEquals(4, queue.size)
    }

    @Test
    fun wavHeaderValidationAndTtsPcmPlayerGenerationAndFocusIsolation() {
        val pcm = pcm16Bytes(10, 20, 30, 40)
        val wav = wav24kMono(pcm)
        val slice = WavHeader.parse24kMonoPcm(wav)
        assertEquals(44, slice.dataOffset)
        assertEquals(8, slice.dataLength)
        assertEquals(24_000, slice.sampleRate)

        val badRate = wav.copyOf()
        // 16000 Hz instead of 24000 Hz at offset 24
        ByteBuffer.wrap(badRate, 24, 4).order(ByteOrder.LITTLE_ENDIAN).putInt(16_000)
        var rejected = false
        try {
            WavHeader.parse24kMonoPcm(badRate)
        } catch (_: IllegalArgumentException) {
            rejected = true
        }
        assertTrue(rejected)

        val wavFile = temp.newFile("tts.wav").apply { writeBytes(wav) }
        var focusListener: ((Int) -> Unit)? = null
        val focus = object : TtsFocusController {
            var abandonCount = 0
            override fun request(onChange: (Int) -> Unit): Boolean {
                focusListener = onChange
                return true
            }
            override fun abandon() {
                abandonCount += 1
            }
        }
        val writeLatch = CountDownLatch(1)
        val releaseWrite = CountDownLatch(1)
        var createdTracks = 0
        val trackEngine = object : TtsTrackEngine {
            override fun create24kMono(bufferBytes: Int): TtsTrackHandle {
                val trackNum = ++createdTracks
                return object : TtsTrackHandle {
                    override fun write(pcm: ByteArray, offset: Int, size: Int): Int {
                        if (trackNum == 1) {
                            writeLatch.countDown()
                            releaseWrite.await(2, TimeUnit.SECONDS)
                        }
                        return size
                    }
                    override fun setVolume(volume: Float) = Unit
                    override fun stop() {
                        releaseWrite.countDown()
                    }
                    override fun release() = Unit
                }
            }
        }
        val player = TtsPcmPlayer(trackEngine, focus)
        val oldErrors = mutableListOf<String>()
        val newFinished = CountDownLatch(1)
        val splitBytes = mutableListOf<Int>()

        assertTrue(
            player.play(
                file = wavFile,
                tag = "first",
                onPcm24kChunk = { _, _ -> },
                onFinished = { oldErrors.add("unexpected-finish") },
                onError = { tag, msg -> oldErrors.add("$tag:$msg") },
            ),
        )
        assertTrue(writeLatch.await(2, TimeUnit.SECONDS))
        val firstFocus = focusListener!!

        assertTrue(
            player.play(
                file = wavFile,
                tag = "second",
                onPcm24kChunk = { _, len -> splitBytes.add(len) },
                onFinished = { newFinished.countDown() },
                onError = { _, msg -> oldErrors.add("second:$msg") },
            ),
        )
        // 旧焦点失焦不应打断或释放 second 播放。
        firstFocus(AudioFocusPolicy.LOSS)
        assertTrue(newFinished.await(2, TimeUnit.SECONDS))
        assertEquals(emptyList<String>(), oldErrors)
        assertEquals(8, splitBytes.sum())
    }

    @Test
    fun voiceRecorderPcmTapExceptionDoesNotInterruptMainPath() {
        val noopCipher = object : VoiceFileCipher {
            override fun openEncryptedOutput(target: File): OutputStream = ByteArrayOutputStream()
            override fun openDecryptedInput(source: File): InputStream = ByteArray(0).inputStream()
        }
        val recorder = VoiceRecorder(noopCipher)
        recorder.setPcmTap { _, _ -> throw RuntimeException("simulated encoder failure") }
        // emitPcmTap 内部吞掉副路异常，确保不打断 readLoop。
        recorder.emitPcmTap(byteArrayOf(1, 2, 3, 4), 0, 4)
    }

    @Test
    fun quotaPolicyEnforcesFreeSpaceAndQuestionLimits() {
        assertTrue(
            VideoQuotaPolicy.checkCanRecordSegment(
                accumulatedBytes = 10_000_000L,
                accumulatedDurationMs = 120_000L,
                availableFreeBytes = 500L * 1024L * 1024L,
            ).allowed,
        )
        assertFalse(
            VideoQuotaPolicy.checkCanRecordSegment(
                accumulatedBytes = 0L,
                accumulatedDurationMs = 0L,
                availableFreeBytes = 150L * 1024L * 1024L,
            ).allowed,
        )
        assertFalse(
            VideoQuotaPolicy.checkCanRecordSegment(
                accumulatedBytes = VideoQuotaPolicy.MAX_QUESTION_BYTES,
                accumulatedDurationMs = 60_000L,
                availableFreeBytes = 1024L * 1024L * 1024L,
            ).allowed,
        )
        assertFalse(
            VideoQuotaPolicy.checkCanRecordSegment(
                accumulatedBytes = 10_000L,
                accumulatedDurationMs = VideoQuotaPolicy.MAX_QUESTION_DURATION_MS,
                availableFreeBytes = 1024L * 1024L * 1024L,
            ).allowed,
        )
    }

    @Test
    fun questionAssemblerPreservesReplayRerecordFiltersCorruptAndMarksPartial() {
        val stageDir = temp.newFolder("stage")
        val outDir = temp.newFolder("final")
        listOf("seg1.mp4", "seg2.mp4", "seg3_replay.mp4", "seg4_rerecord.mp4", "seg5_corrupt.mp4").forEach {
            File(stageDir, it).writeBytes(byteArrayOf(1, 2, 3, 4))
        }

        val inspector = object : SegmentInspector {
            override fun inspect(file: File): InspectedSegment {
                return if (file.name.contains("corrupt")) {
                    InspectedSegment(valid = false)
                } else {
                    InspectedSegment(valid = true, durationUs = 2_000_000L, hasVideo = true, hasAudio = true)
                }
            }
        }
        val recordedOrder = mutableListOf<String>()
        val concatenator = object : SegmentConcatenator {
            override fun concatenate(files: List<File>, outputFile: File): ConcatResult {
                recordedOrder.clear()
                recordedOrder.addAll(files.map { it.name })
                outputFile.parentFile?.mkdirs()
                outputFile.writeBytes(ByteArray(files.size * 1024))
                return ConcatResult(ok = true, durationMs = files.size * 2000L, byteLength = outputFile.length())
            }
        }
        val assembler = VideoQuestionAssembler(inspector, concatenator)

        // 1) 正常含重播+重录全部顺序保留拼接 -> COMPLETE
        val fullManifest = QuestionStagingManifest(
            accountId = "acc-a",
            sessionId = "s1",
            questionId = "q1",
            questionPosition = 1,
            roleId = "java-backend",
            level = "intern",
            promptPreview = "HashMap",
            segments = listOf(
                StagedSegmentEntry(4, VideoSegmentKind.ANSWER_RERECORD, "seg4_rerecord.mp4", 2000L, 4L),
                StagedSegmentEntry(1, VideoSegmentKind.PROMPT_MAIN, "seg1.mp4", 2000L, 4L),
                StagedSegmentEntry(3, VideoSegmentKind.PROMPT_REPLAY, "seg3_replay.mp4", 2000L, 4L),
                StagedSegmentEntry(2, VideoSegmentKind.ANSWER_MAIN, "seg2.mp4", 2000L, 4L),
            ),
        )
        val completeRes = assembler.assemble(fullManifest, stageDir, File(outDir, "q1.mp4"))
        assertEquals(VideoRecordStatus.COMPLETE, completeRes.status)
        assertEquals(
            listOf("seg1.mp4", "seg2.mp4", "seg3_replay.mp4", "seg4_rerecord.mp4"),
            recordedOrder,
        )
        assertEquals(4, completeRes.assembledSegmentCount)
        assertNull(completeRes.issueReason)

        // 2) 含损坏残片 -> 过滤并标记 PARTIAL
        val partialManifest = fullManifest.copy(
            segments = fullManifest.segments + StagedSegmentEntry(
                5, VideoSegmentKind.ANSWER_FOLLOW_UP, "seg5_corrupt.mp4", 0L, 4L,
            ),
        )
        val partialRes = assembler.assemble(partialManifest, stageDir, File(outDir, "q1_partial.mp4"))
        assertEquals(VideoRecordStatus.PARTIAL, partialRes.status)
        assertEquals(4, partialRes.assembledSegmentCount)
        assertNotNull(partialRes.issueReason)

        // 3) 仅文字备用降级 -> PARTIAL
        val fallbackManifest = fullManifest.copy(
            hadFailureOrFallback = true,
            issueNotes = listOf("本回合改用文字回答"),
        )
        val fallbackRes = assembler.assemble(fallbackManifest, stageDir, File(outDir, "q1_fb.mp4"))
        assertEquals(VideoRecordStatus.PARTIAL, fallbackRes.status)
        assertTrue(fallbackRes.issueReason!!.contains("文字"))

        // 4) 无有效分段 -> UNAVAILABLE 且不留输出文件
        val corruptOnly = fullManifest.copy(
            segments = listOf(StagedSegmentEntry(1, VideoSegmentKind.PROMPT_MAIN, "seg5_corrupt.mp4", 0L, 4L)),
        )
        val unavailFile = File(outDir, "q1_unavail.mp4")
        val unavailRes = assembler.assemble(corruptOnly, stageDir, unavailFile)
        assertEquals(VideoRecordStatus.UNAVAILABLE, unavailRes.status)
        assertFalse(unavailFile.exists())
    }

    @Test
    fun recordStoreEnforcesAccountIsolationMissingFileDegradationAndRecovery() {
        val root = temp.newFolder("videos_root")
        val store = InMemoryVideoRecordStorage(root)
        val fileA = store.finalVideoFile("acc-a", "sess-1", "q1").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(2048))
        }
        store.upsertRecord(
            LocalVideoRecord(
                accountId = "acc-a",
                sessionId = "sess-1",
                questionId = "q1",
                questionPosition = 1,
                roleId = "java-backend",
                level = "intern",
                promptPreview = "Q1",
                filePath = fileA.absolutePath,
                status = VideoRecordStatus.COMPLETE,
                durationMs = 5000L,
                byteLength = 2048L,
                segmentCount = 2,
            ),
        )

        // 跨账号隔离：acc-b 看不到也无法删除 acc-a
        assertTrue(store.listForAccount("acc-b").isEmpty())
        assertEquals(0L, store.totalBytesForAccount("acc-b"))
        store.deleteSession("acc-b", "sess-1")
        assertEquals(1, store.listForAccount("acc-a").size)
        assertEquals(2048L, store.totalBytesForAccount("acc-a"))

        // 文件被外部删除后，查询如实降级为 UNAVAILABLE
        assertTrue(fileA.delete())
        val missingProj = store.getQuestionRecord("acc-a", "sess-1", "q1")
        assertNotNull(missingProj)
        assertEquals(VideoRecordStatus.UNAVAILABLE, missingProj!!.status)

        // 冷启 staging 恢复：有有效分段恢复为 PARTIAL 并清理 staging
        val stageDir = store.stagingDir("acc-a", "sess-2", "q2").apply { mkdirs() }
        File(stageDir, "seg1.mp4").writeBytes(byteArrayOf(9, 9, 9))
        store.writeManifest(
            QuestionStagingManifest(
                accountId = "acc-a",
                sessionId = "sess-2",
                questionId = "q2",
                questionPosition = 2,
                roleId = "java-backend",
                level = "intern",
                promptPreview = "Q2",
                segments = listOf(StagedSegmentEntry(1, VideoSegmentKind.PROMPT_MAIN, "seg1.mp4", 1500L, 3L)),
            ),
        )
        val assembler = VideoQuestionAssembler(
            inspector = object : SegmentInspector {
                override fun inspect(file: File) =
                    InspectedSegment(file.exists() && file.length() > 0, 1_500_000L, true, true)
            },
            concatenator = object : SegmentConcatenator {
                override fun concatenate(files: List<File>, outputFile: File): ConcatResult {
                    outputFile.parentFile?.mkdirs()
                    outputFile.writeBytes(ByteArray(1024))
                    return ConcatResult(true, 1500L, 1024L)
                }
            },
        )
        assertEquals(1, store.recoverPendingStaging("acc-a", assembler))
        val recovered = store.getQuestionRecord("acc-a", "sess-2", "q2")
        assertNotNull(recovered)
        assertEquals(VideoRecordStatus.PARTIAL, recovered!!.status)
        assertTrue(store.listPendingStagingKeys("acc-a").isEmpty())
    }
}
