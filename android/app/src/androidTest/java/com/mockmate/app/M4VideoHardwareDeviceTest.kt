package com.mockmate.app

import android.content.Context
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.mockmate.app.core.video.AndroidSegmentInspector
import com.mockmate.app.core.video.AudioResampler
import com.mockmate.app.core.video.DigitalHumanState
import com.mockmate.app.core.video.GlVideoCompositor
import com.mockmate.app.core.video.LocalVideoRecord
import com.mockmate.app.core.video.NonBlockingPcmQueue
import com.mockmate.app.core.video.QuestionStagingManifest
import com.mockmate.app.core.video.StagedSegmentEntry
import com.mockmate.app.core.video.SubtitleOverlayState
import com.mockmate.app.core.video.TtsPcmPlayer
import com.mockmate.app.core.video.VideoAlbumExporter
import com.mockmate.app.core.video.VideoQuestionAssembler
import com.mockmate.app.core.video.VideoRecordStatus
import com.mockmate.app.core.video.VideoRecordStore
import com.mockmate.app.core.video.VideoSegmentKind
import com.mockmate.app.core.video.VideoSegmentRecorder
import com.mockmate.app.core.video.recoverPendingStaging
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * M4 小米 15 真机硬件通道实测：
 * 验证 OpenGL ES 双 Surface 合帧、MediaCodec H.264/AAC-LC 编码、2x/3x PCM 升采样、
 * MediaExtractor 无重编码拼接、Media3 ExoPlayer 播放、MediaStore 相册导出、
 * 损坏残片 partial 恢复与 Android Keystore 跨账号隔离。
 */
@RunWith(AndroidJUnit4::class)
class M4VideoHardwareDeviceTest {
    private val context: Context
        get() = InstrumentationRegistry.getInstrumentation().targetContext

    private fun pcmSineChunk(sampleRate: Int, frames: Int, freqHz: Double, amp: Double): ByteArray {
        val buf = ByteBuffer.allocate(frames * 2).order(ByteOrder.LITTLE_ENDIAN)
        for (i in 0 until frames) {
            val s = (sin(2.0 * Math.PI * freqHz * i / sampleRate) * amp).toInt().toShort()
            buf.putShort(s)
        }
        return buf.array()
    }

    private fun wav24kMonoFile(target: File, durationMs: Int = 500): File {
        val frames = (24_000 * durationMs) / 1000
        val pcm = pcmSineChunk(24_000, frames, 440.0, 400.0)
        val out = ByteArrayOutputStream()
        val header = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN)
        header.put("RIFF".toByteArray(Charsets.US_ASCII))
        header.putInt(36 + pcm.size)
        header.put("WAVE".toByteArray(Charsets.US_ASCII))
        header.put("fmt ".toByteArray(Charsets.US_ASCII))
        header.putInt(16)
        header.putShort(1)
        header.putShort(1)
        header.putInt(24_000)
        header.putInt(24_000 * 2)
        header.putShort(2)
        header.putShort(16)
        header.put("data".toByteArray(Charsets.US_ASCII))
        header.putInt(pcm.size)
        out.write(header.array())
        out.write(pcm)
        target.writeBytes(out.toByteArray())
        return target
    }

    private fun feedAudioForDuration(
        sampleRate: Int,
        durationMs: Int,
        upsampleFn: (ByteArray, Short?) -> AudioResampler.ResampleResult,
        queue: NonBlockingPcmQueue,
    ) {
        val framesPerChunk = sampleRate / 50 // 20ms
        val chunks = durationMs / 20
        val raw = pcmSineChunk(sampleRate, framesPerChunk, 520.0, 900.0)
        var prev: Short? = null
        repeat(chunks) {
            val res = upsampleFn(raw, prev)
            prev = res.lastSample
            queue.offer(res.bytes)
            Thread.sleep(18)
        }
    }

    @Test
    fun glCompositorMediaCodecAndAssemblerProducePlayable720x1280Mp4AndExportToGallery() {
        val root = File(context.cacheDir, "m4-hw-${UUID.randomUUID()}").apply { mkdirs() }
        val compositor = GlVideoCompositor(context)
        val displayName = "MockMate_hwtest_Q1_${System.currentTimeMillis()}.mp4"
        var exportedRowExists = false
        try {
            compositor.start()
            compositor.setSubtitle(
                SubtitleOverlayState(
                    header = "第 1/6 题",
                    body = "请结合项目经验说明高并发场景下如何定位并优化慢查询",
                    badge = "播报中",
                ),
            )
            compositor.setDigitalHumanState(DigitalHumanState.SPEAKING)
            Thread.sleep(250)

            val recorder = VideoSegmentRecorder(compositor)
            val seg1 = File(root, "seg_001_prompt.mp4")
            val q1 = NonBlockingPcmQueue()
            assertTrue("prompt encoder failed to start", recorder.start(seg1, q1))
            feedAudioForDuration(
                sampleRate = 24_000,
                durationMs = 1_400,
                upsampleFn = { chunk, prev -> AudioResampler.upsample2x24kTo48k(chunk, chunk.size, prev) },
                queue = q1,
            )
            val res1 = recorder.stop()
            assertTrue("seg1 stop failed: ${res1.error}", res1.ok && seg1.exists() && seg1.length() > 0L)

            compositor.setDigitalHumanState(DigitalHumanState.LISTENING)
            compositor.setSubtitle(
                SubtitleOverlayState(
                    header = "第 1/6 题",
                    body = "请结合项目经验说明高并发场景下如何定位并优化慢查询",
                    badge = "作答中 118s",
                ),
            )
            val seg2 = File(root, "seg_002_answer.mp4")
            val q2 = NonBlockingPcmQueue()
            assertTrue("answer encoder failed to start", recorder.start(seg2, q2))
            feedAudioForDuration(
                sampleRate = 16_000,
                durationMs = 1_400,
                upsampleFn = { chunk, prev -> AudioResampler.upsample3x16kTo48k(chunk, chunk.size, prev) },
                queue = q2,
            )
            val res2 = recorder.stop()
            assertTrue("seg2 stop failed: ${res2.error}", res2.ok && seg2.exists() && seg2.length() > 0L)

            val inspector = AndroidSegmentInspector()
            val i1 = inspector.inspect(seg1)
            val i2 = inspector.inspect(seg2)
            assertTrue("seg1 invalid", i1.valid && i1.hasVideo && i1.hasAudio)
            assertTrue("seg2 invalid", i2.valid && i2.hasVideo && i2.hasAudio)

            val finalFile = File(root, "final_q1.mp4")
            val manifest = QuestionStagingManifest(
                accountId = "hw-acc",
                sessionId = "hw-sess",
                questionId = "hw-q1",
                questionPosition = 1,
                roleId = "java-backend",
                level = "intern",
                promptPreview = "慢查询排查",
                nextSeq = 3,
                segments = listOf(
                    StagedSegmentEntry(1, VideoSegmentKind.PROMPT_MAIN, seg1.name, res1.durationMs, res1.byteLength),
                    StagedSegmentEntry(2, VideoSegmentKind.ANSWER_MAIN, seg2.name, res2.durationMs, res2.byteLength),
                ),
            )
            val assembled = VideoQuestionAssembler().assemble(manifest, root, finalFile)
            assertEquals("assemble issue=${assembled.issueReason}", VideoRecordStatus.COMPLETE, assembled.status)
            assertEquals(2, assembled.assembledSegmentCount)
            assertTrue("finalFile missing", finalFile.exists() && finalFile.length() > 10_000L)
            assertTrue("duration too short: ${assembled.durationMs}", assembled.durationMs >= 2_000L)

            val retriever = MediaMetadataRetriever()
            try {
                retriever.setDataSource(finalFile.absolutePath)
                assertEquals("yes", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_VIDEO))
                assertEquals("yes", retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_HAS_AUDIO))
                assertEquals(720, retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH)?.toIntOrNull())
                assertEquals(1280, retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)?.toIntOrNull())
            } finally {
                retriever.release()
            }

            // 验证 Media3 ExoPlayer 真实硬件解码可达 STATE_READY
            val readyLatch = CountDownLatch(1)
            val playerErr = AtomicReference<String?>(null)
            val playerRef = AtomicReference<ExoPlayer?>(null)
            InstrumentationRegistry.getInstrumentation().runOnMainSync {
                val player = ExoPlayer.Builder(context).build().apply {
                    addListener(object : Player.Listener {
                        override fun onPlaybackStateChanged(playbackState: Int) {
                            if (playbackState == Player.STATE_READY) {
                                readyLatch.countDown()
                            }
                        }

                        override fun onPlayerError(error: PlaybackException) {
                            playerErr.set("${error.errorCodeName}: ${error.message}")
                            readyLatch.countDown()
                        }
                    })
                    setMediaItem(MediaItem.fromUri(Uri.fromFile(finalFile)))
                    prepare()
                }
                playerRef.set(player)
            }
            try {
                assertTrue("ExoPlayer prepare timed out", readyLatch.await(8, TimeUnit.SECONDS))
                assertEquals(null, playerErr.get())
            } finally {
                InstrumentationRegistry.getInstrumentation().runOnMainSync {
                    playerRef.get()?.release()
                }
            }

            // 验证真机 MediaStore 导出到 Movies/MockMate
            val exportRes = VideoAlbumExporter.exportToSystemGallery(context, finalFile, displayName)
            assertTrue("export failed: ${exportRes.message}", exportRes.ok)
            context.contentResolver.query(
                MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                arrayOf(MediaStore.Video.Media._ID, MediaStore.Video.Media.SIZE),
                "${MediaStore.Video.Media.DISPLAY_NAME} = ?",
                arrayOf(displayName),
                null,
            )?.use { cursor ->
                assertTrue("exported gallery row not visible in MediaStore", cursor.moveToFirst())
                exportedRowExists = true
                assertEquals(finalFile.length(), cursor.getLong(1))
            }
            assertTrue("MediaStore query returned null", exportedRowExists)
        } finally {
            runCatching { compositor.release() }
            runCatching {
                context.contentResolver.delete(
                    MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
                    "${MediaStore.Video.Media.DISPLAY_NAME} = ?",
                    arrayOf(displayName),
                )
            }
            root.deleteRecursively()
        }
    }

    @Test
    fun corruptAndUnsealedStagingRecoversAsPartialPlayableMp4() {
        val root = File(context.cacheDir, "m4-recover-${UUID.randomUUID()}").apply { mkdirs() }
        val store = VideoRecordStore(context, root)
        val account = "hw-recover-${UUID.randomUUID()}"
        val session = "sess-rec"
        val qId = "q-rec"
        val compositor = GlVideoCompositor(context)
        try {
            compositor.start()
            val stageDir = store.stagingDir(account, session, qId).apply { mkdirs() }
            val recorder = VideoSegmentRecorder(compositor)
            val seg1 = File(stageDir, "seg_001_prompt_main.mp4")
            val q1 = NonBlockingPcmQueue()
            assertTrue(recorder.start(seg1, q1))
            feedAudioForDuration(
                sampleRate = 24_000,
                durationMs = 1_000,
                upsampleFn = { chunk, prev -> AudioResampler.upsample2x24kTo48k(chunk, chunk.size, prev) },
                queue = q1,
            )
            val res1 = recorder.stop()
            assertTrue("seg1 failed: ${res1.error}", res1.ok)

            // 造出坏片段 + 未封存 .part 残片
            val corruptSeg = File(stageDir, "seg_002_answer_main.mp4").apply {
                writeBytes(ByteArray(48) { 9 })
            }
            File(stageDir, ".part-seg_003_answer_rerecord.mp4").writeBytes(ByteArray(32) { 3 })

            assertTrue(
                store.writeManifest(
                    QuestionStagingManifest(
                        accountId = account,
                        sessionId = session,
                        questionId = qId,
                        questionPosition = 1,
                        roleId = "java-backend",
                        level = "intern",
                        promptPreview = "崩溃恢复验证",
                        nextSeq = 4,
                        segments = listOf(
                            StagedSegmentEntry(1, VideoSegmentKind.PROMPT_MAIN, seg1.name, res1.durationMs, res1.byteLength),
                            StagedSegmentEntry(2, VideoSegmentKind.ANSWER_MAIN, corruptSeg.name, 500L, 48L),
                        ),
                    ),
                ),
            )

            val recovered = store.recoverPendingStaging(account, VideoQuestionAssembler())
            assertEquals(1, recovered)
            val rec = store.getQuestionRecord(account, session, qId)
            assertNotNull(rec)
            assertEquals(VideoRecordStatus.PARTIAL, rec!!.status)
            assertEquals(1, rec.segmentCount)
            assertTrue(File(rec.filePath).exists())
            assertTrue(AndroidSegmentInspector().inspect(File(rec.filePath)).valid)
        } finally {
            runCatching { compositor.release() }
            store.clearAccount(account)
            root.deleteRecursively()
        }
    }

    @Test
    fun ttsPcmPlayer24kPlaybackSplitsExactPcmBytesOnDevice() {
        val root = File(context.cacheDir, "m4-tts-${UUID.randomUUID()}").apply { mkdirs() }
        val wavFile = wav24kMonoFile(File(root, "tts_24k.wav"), durationMs = 500)
        val player = TtsPcmPlayer(context)
        val latch = CountDownLatch(1)
        val chunkBytes = AtomicInteger(0)
        val errRef = AtomicReference<String?>(null)
        try {
            val started = player.play(
                file = wavFile,
                tag = "hw-tts-1",
                onPcm24kChunk = { _, len -> chunkBytes.addAndGet(len) },
                onFinished = { latch.countDown() },
                onError = { _, msg ->
                    errRef.set(msg)
                    latch.countDown()
                },
            )
            assertTrue("TtsPcmPlayer failed to start", started)
            assertTrue("TtsPcmPlayer did not finish within 6s", latch.await(6, TimeUnit.SECONDS))
            assertEquals(null, errRef.get())
            assertEquals(24_000, chunkBytes.get())
        } finally {
            player.stop()
            root.deleteRecursively()
        }
    }

    @Test
    fun videoRecordStoreAndroidKeystoreIsolationAndDeleteCleanup() {
        val root = File(context.cacheDir, "m4-iso-${UUID.randomUUID()}").apply { mkdirs() }
        val store = VideoRecordStore(context, root)
        val accA = "hw-iso-a-${UUID.randomUUID()}"
        val accB = "hw-iso-b-${UUID.randomUUID()}"
        try {
            val fileA = store.finalVideoFile(accA, "sess-1", "q-1").apply {
                parentFile?.mkdirs()
                writeBytes(ByteArray(512) { 4 })
            }
            assertTrue(
                store.upsertRecord(
                    LocalVideoRecord(
                        accountId = accA,
                        sessionId = "sess-1",
                        questionId = "q-1",
                        questionPosition = 1,
                        roleId = "java-backend",
                        level = "intern",
                        promptPreview = "隔离验证",
                        filePath = fileA.absolutePath,
                        status = VideoRecordStatus.COMPLETE,
                        durationMs = 5_000L,
                        byteLength = 512L,
                        segmentCount = 1,
                    ),
                ),
            )
            assertEquals(1, store.listForAccount(accA).size)
            assertEquals(512L, store.totalBytesForAccount(accA))
            assertTrue(store.listForAccount(accB).isEmpty())
            assertEquals(0L, store.totalBytesForAccount(accB))

            // 账号 B 删除操作不能删除账号 A 的文件
            store.deleteQuestion(accB, "sess-1", "q-1")
            assertTrue(fileA.exists())
            assertEquals(1, store.listForAccount(accA).size)

            // 账号 A 删除后磁盘释放且索引清空
            assertTrue(store.deleteQuestion(accA, "sess-1", "q-1"))
            assertFalse(fileA.exists())
            assertEquals(0L, store.totalBytesForAccount(accA))
        } finally {
            store.clearAccount(accA)
            store.clearAccount(accB)
            root.deleteRecursively()
        }
    }
}
