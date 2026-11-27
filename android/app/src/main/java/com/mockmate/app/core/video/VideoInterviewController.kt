package com.mockmate.app.core.video

import android.content.Context
import android.os.StatFs
import android.view.Surface
import androidx.lifecycle.LifecycleOwner
import java.io.File
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

data class VideoQuestionContext(
    val accountId: String,
    val sessionId: String,
    val questionId: String,
    val questionPosition: Int,
    val roleId: String,
    val level: String,
    val promptPreview: String,
)

/**
 * M4 视频录制与舞台协调接口，供 VideoInterviewRoomScreen 与 AppViewModel 调用，
 * 同时保持 AppViewModel 在 JVM 单元测试下可替换为无硬件假实现。
 */
interface VideoRecordingCoordinator {
    fun startStage()
    fun stopStage()
    fun attachPreviewSurface(surface: Surface, width: Int, height: Int)
    fun detachPreviewSurface()
    fun bindCamera(lifecycleOwner: LifecycleOwner, onStatus: (Boolean, String?) -> Unit)
    fun unbindCamera()
    fun setDigitalHumanState(state: DigitalHumanState)
    fun setSubtitle(state: SubtitleOverlayState)

    fun playPromptWithRecording(
        wavFile: File,
        tag: String,
        questionCtx: VideoQuestionContext,
        kind: VideoSegmentKind,
        onRecordingChanged: (Boolean, String?) -> Unit,
        onFinished: (String) -> Unit,
        onError: (String, String) -> Unit,
    ): Boolean

    fun stopPromptPlaybackAndSeal(onRecordingChanged: (Boolean, String?) -> Unit)

    fun beginAnswerSegment(
        questionCtx: VideoQuestionContext,
        kind: VideoSegmentKind,
        takeId: String?,
        onRecordingChanged: (Boolean, String?) -> Unit,
    ): String?

    fun feedMicPcm16k(bytes: ByteArray, length: Int)

    fun endAnswerSegment(
        interrupted: Boolean,
        onRecordingChanged: (Boolean, String?) -> Unit,
    )

    fun recordQuestionIssue(questionCtx: VideoQuestionContext, reason: String)

    fun interruptActiveRecording(onRecordingChanged: (Boolean, String?) -> Unit)

    fun availableFreeBytes(): Long
}

class AndroidVideoInterviewController(
    context: Context,
    private val storage: VideoRecordStorage,
) : VideoRecordingCoordinator {
    private class ActiveSegment(
        val token: Long,
        val ctx: VideoQuestionContext,
        val kind: VideoSegmentKind,
        val seq: Int,
        val takeId: String?,
        val file: File,
        val queue: NonBlockingPcmQueue,
        val encoderStarted: Boolean,
    )

    private val appContext = context.applicationContext
    private val stageLock = Any()
    private val captureLock = Any()
    private val recorderOpLock = ReentrantLock()

    private var compositor: GlVideoCompositor? = null
    private var cameraSource: CameraPreviewSource? = null
    private var ttsPlayer: TtsPcmPlayer? = null
    private var segmentRecorder: VideoSegmentRecorder? = null
    private var stageStarted = false

    private var segmentGen = 0L
    private var activePrompt: ActiveSegment? = null
    private var activeAnswer: ActiveSegment? = null

    @Volatile
    private var micCaptureQueue: NonBlockingPcmQueue? = null
    private var prevMicSample: Short? = null

    private fun ensureComponentsLocked(): Quad {
        val comp = compositor ?: GlVideoCompositor(appContext).also { compositor = it }
        val cam = cameraSource ?: CameraPreviewSource(appContext).also { cameraSource = it }
        val tts = ttsPlayer ?: TtsPcmPlayer(appContext).also { ttsPlayer = it }
        val rec = segmentRecorder ?: VideoSegmentRecorder(comp).also { segmentRecorder = it }
        return Quad(comp, cam, tts, rec)
    }

    private data class Quad(
        val compositor: GlVideoCompositor,
        val camera: CameraPreviewSource,
        val tts: TtsPcmPlayer,
        val recorder: VideoSegmentRecorder,
    )

    override fun startStage() {
        val comp = synchronized(stageLock) {
            val components = ensureComponentsLocked()
            if (!stageStarted) {
                stageStarted = true
                components.compositor
            } else {
                null
            }
        }
        comp?.start()
    }

    override fun stopStage() {
        interruptActiveRecording { _, _ -> }
        val (comp, cam, tts) = synchronized(stageLock) {
            stageStarted = false
            val c = compositor
            val ca = cameraSource
            val t = ttsPlayer
            compositor = null
            cameraSource = null
            ttsPlayer = null
            segmentRecorder = null
            Triple(c, ca, t)
        }
        runCatching { tts?.stop() }
        if (comp != null) {
            runCatching { cam?.unbind(comp) }
            runCatching { comp.detachPreview() }
            runCatching { comp.release() }
        }
    }

    override fun attachPreviewSurface(surface: Surface, width: Int, height: Int) {
        val comp = synchronized(stageLock) {
            val c = ensureComponentsLocked().compositor
            if (!stageStarted) {
                stageStarted = true
                c.start()
            }
            c
        }
        comp.attachPreview(surface, width, height)
    }

    override fun detachPreviewSurface() {
        val comp = synchronized(stageLock) { compositor } ?: return
        comp.detachPreview()
    }

    override fun bindCamera(lifecycleOwner: LifecycleOwner, onStatus: (Boolean, String?) -> Unit) {
        val (comp, cam) = synchronized(stageLock) {
            val c = ensureComponentsLocked()
            if (!stageStarted) {
                stageStarted = true
                c.compositor.start()
            }
            c.compositor to c.camera
        }
        cam.bind(lifecycleOwner, comp, onStatus)
    }

    override fun unbindCamera() {
        val (comp, cam) = synchronized(stageLock) { compositor to cameraSource }
        if (comp != null && cam != null) {
            cam.unbind(comp)
        }
    }

    override fun setDigitalHumanState(state: DigitalHumanState) {
        val comp = synchronized(stageLock) { compositor } ?: return
        comp.setDigitalHumanState(state)
    }

    override fun setSubtitle(state: SubtitleOverlayState) {
        val comp = synchronized(stageLock) { compositor } ?: return
        comp.setSubtitle(state)
    }

    override fun availableFreeBytes(): Long = runCatching {
        StatFs(appContext.filesDir.absolutePath).availableBytes
    }.getOrDefault(Long.MAX_VALUE)

    override fun playPromptWithRecording(
        wavFile: File,
        tag: String,
        questionCtx: VideoQuestionContext,
        kind: VideoSegmentKind,
        onRecordingChanged: (Boolean, String?) -> Unit,
        onFinished: (String) -> Unit,
        onError: (String, String) -> Unit,
    ): Boolean {
        stopPromptPlaybackAndSeal(onRecordingChanged)
        val (comp, tts, rec) = synchronized(stageLock) {
            val c = ensureComponentsLocked()
            if (!stageStarted) {
                stageStarted = true
                c.compositor.start()
            }
            Triple(c.compositor, c.tts, c.recorder)
        }
        comp.setDigitalHumanState(DigitalHumanState.SPEAKING)

        val (active, notice) = prepareAndStartSegment(
            rec = rec,
            ctx = questionCtx,
            kind = kind,
            takeId = null,
            asPrompt = true,
        )
        onRecordingChanged(active.encoderStarted, notice)

        var prevTtsSample: Short? = null
        val started = tts.play(
            file = wavFile,
            tag = tag,
            onPcm24kChunk = { chunk, len ->
                if (active.encoderStarted) {
                    val res = AudioResampler.upsample2x24kTo48k(chunk, len, prevTtsSample)
                    prevTtsSample = res.lastSample
                    active.queue.offer(res.bytes)
                }
            },
            onFinished = { finishedTag ->
                sealPromptByToken(
                    token = active.token,
                    failedReason = null,
                    interrupted = false,
                    onRecordingChanged = onRecordingChanged,
                )
                onFinished(finishedTag)
            },
            onError = { errTag, msg ->
                sealPromptByToken(
                    token = active.token,
                    failedReason = msg,
                    interrupted = false,
                    onRecordingChanged = onRecordingChanged,
                )
                onError(errTag, msg)
            },
        )
        if (!started) {
            sealPromptByToken(
                token = active.token,
                failedReason = "播题启动失败",
                interrupted = true,
                onRecordingChanged = onRecordingChanged,
            )
        }
        return started
    }

    override fun stopPromptPlaybackAndSeal(onRecordingChanged: (Boolean, String?) -> Unit) {
        val tts = synchronized(stageLock) { ttsPlayer }
        val promptToken = synchronized(captureLock) { activePrompt?.token }
        tts?.stop()
        if (promptToken != null) {
            sealPromptByToken(
                token = promptToken,
                failedReason = null,
                interrupted = false,
                onRecordingChanged = onRecordingChanged,
            )
        }
    }

    override fun beginAnswerSegment(
        questionCtx: VideoQuestionContext,
        kind: VideoSegmentKind,
        takeId: String?,
        onRecordingChanged: (Boolean, String?) -> Unit,
    ): String? {
        endAnswerSegment(interrupted = true, onRecordingChanged = onRecordingChanged)
        val rec = synchronized(stageLock) {
            val c = ensureComponentsLocked()
            if (!stageStarted) {
                stageStarted = true
                c.compositor.start()
            }
            c.compositor.setDigitalHumanState(DigitalHumanState.LISTENING)
            c.recorder
        }
        val (active, notice) = prepareAndStartSegment(
            rec = rec,
            ctx = questionCtx,
            kind = kind,
            takeId = takeId,
            asPrompt = false,
        )
        prevMicSample = null
        micCaptureQueue = if (active.encoderStarted) active.queue else null
        onRecordingChanged(active.encoderStarted, notice)
        return notice
    }

    override fun feedMicPcm16k(bytes: ByteArray, length: Int) {
        val queue = micCaptureQueue ?: return
        val res = AudioResampler.upsample3x16kTo48k(bytes, length, prevMicSample)
        prevMicSample = res.lastSample
        queue.offer(res.bytes)
    }

    override fun endAnswerSegment(
        interrupted: Boolean,
        onRecordingChanged: (Boolean, String?) -> Unit,
    ) {
        micCaptureQueue = null
        val active = synchronized(captureLock) {
            val current = activeAnswer
            activeAnswer = null
            current
        } ?: return
        sealSegment(
            active = active,
            failedReason = if (interrupted) "作答录制因离开页面或切后台而中断" else null,
            interrupted = interrupted,
            onRecordingChanged = onRecordingChanged,
        )
    }

    override fun recordQuestionIssue(questionCtx: VideoQuestionContext, reason: String) {
        if (reason.isBlank()) return
        synchronized(captureLock) {
            val existing = storage.readManifest(
                questionCtx.accountId,
                questionCtx.sessionId,
                questionCtx.questionId,
            )
            val base = existing ?: newManifest(questionCtx)
            storage.writeManifest(
                base.copy(
                    hadFailureOrFallback = true,
                    issueNotes = (base.issueNotes + reason).distinct(),
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
    }

    override fun interruptActiveRecording(onRecordingChanged: (Boolean, String?) -> Unit) {
        val tts = synchronized(stageLock) { ttsPlayer }
        val promptToken = synchronized(captureLock) { activePrompt?.token }
        tts?.stop()
        if (promptToken != null) {
            sealPromptByToken(
                token = promptToken,
                failedReason = "播题录制因切换页面或退到后台而中断",
                interrupted = true,
                onRecordingChanged = onRecordingChanged,
            )
        }
        endAnswerSegment(interrupted = true, onRecordingChanged = onRecordingChanged)
    }

    private fun newManifest(ctx: VideoQuestionContext) = QuestionStagingManifest(
        accountId = ctx.accountId,
        sessionId = ctx.sessionId,
        questionId = ctx.questionId,
        questionPosition = ctx.questionPosition,
        roleId = ctx.roleId,
        level = ctx.level,
        promptPreview = ctx.promptPreview.take(120),
    )

    private fun prepareAndStartSegment(
        rec: VideoSegmentRecorder,
        ctx: VideoQuestionContext,
        kind: VideoSegmentKind,
        takeId: String?,
        asPrompt: Boolean,
    ): Pair<ActiveSegment, String?> = recorderOpLock.withLock {
        val manifest = synchronized(captureLock) {
            storage.readManifest(ctx.accountId, ctx.sessionId, ctx.questionId) ?: newManifest(ctx)
        }
        val accumBytes = manifest.segments.sumOf { it.byteLength }
        val accumDuration = manifest.segments.sumOf { it.durationMs }
        val quota = VideoQuotaPolicy.checkCanRecordSegment(
            accumulatedBytes = accumBytes,
            accumulatedDurationMs = accumDuration,
            availableFreeBytes = availableFreeBytes(),
        )
        val token = synchronized(captureLock) { ++segmentGen }
        val queue = NonBlockingPcmQueue()
        val stagingDir = storage.stagingDir(ctx.accountId, ctx.sessionId, ctx.questionId)
        stagingDir.mkdirs()

        if (!quota.allowed) {
            val reason = quota.reason ?: "已达到本地录像上限"
            synchronized(captureLock) {
                storage.writeManifest(
                    manifest.copy(
                        hadFailureOrFallback = true,
                        issueNotes = (manifest.issueNotes + reason).distinct(),
                        updatedAt = System.currentTimeMillis(),
                    ),
                )
            }
            val dummy = ActiveSegment(
                token = token,
                ctx = ctx,
                kind = kind,
                seq = manifest.nextSeq,
                takeId = takeId,
                file = File(stagingDir, "skipped.mp4"),
                queue = queue,
                encoderStarted = false,
            )
            synchronized(captureLock) {
                if (asPrompt) activePrompt = dummy else activeAnswer = dummy
            }
            return dummy to reason
        }

        val seq = manifest.nextSeq
        val segFile = File(stagingDir, "seg_%03d_%s.mp4".format(seq, kind.name.lowercase()))
        synchronized(captureLock) {
            storage.writeManifest(
                manifest.copy(
                    nextSeq = seq + 1,
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }

        val started = runCatching { rec.start(segFile, queue) }.getOrDefault(false)
        val notice = if (!started) {
            val errMsg = "视频编码器启动失败，本段仅保留语音问答"
            recordQuestionIssue(ctx, errMsg)
            errMsg
        } else {
            null
        }
        val seg = ActiveSegment(
            token = token,
            ctx = ctx,
            kind = kind,
            seq = seq,
            takeId = takeId,
            file = segFile,
            queue = queue,
            encoderStarted = started,
        )
        synchronized(captureLock) {
            if (asPrompt) activePrompt = seg else activeAnswer = seg
        }
        seg to notice
    }

    private fun sealPromptByToken(
        token: Long,
        failedReason: String?,
        interrupted: Boolean,
        onRecordingChanged: (Boolean, String?) -> Unit,
    ) {
        val active = synchronized(captureLock) {
            val current = activePrompt
            if (current == null || current.token != token) {
                null
            } else {
                activePrompt = null
                current
            }
        } ?: return
        sealSegment(active, failedReason, interrupted, onRecordingChanged)
    }

    private fun sealSegment(
        active: ActiveSegment,
        failedReason: String?,
        interrupted: Boolean,
        onRecordingChanged: (Boolean, String?) -> Unit,
    ) {
        if (!active.encoderStarted) {
            if (failedReason != null) {
                recordQuestionIssue(active.ctx, failedReason)
            }
            onRecordingChanged(false, null)
            return
        }
        val rec = synchronized(stageLock) { segmentRecorder }
        val result = if (rec != null) {
            recorderOpLock.withLock {
                if (rec.isRecording) rec.stop()
                else SegmentCaptureResult(false, null, 0L, 0L, "编码器已停止")
            }
        } else {
            SegmentCaptureResult(false, null, 0L, 0L, "录制舞台已释放")
        }

        var notice: String? = null
        synchronized(captureLock) {
            val existing = storage.readManifest(
                active.ctx.accountId,
                active.ctx.sessionId,
                active.ctx.questionId,
            ) ?: newManifest(active.ctx)
            val notes = existing.issueNotes.toMutableList()
            var partial = existing.hadFailureOrFallback
            val updatedSegments = existing.segments.toMutableList()

            if (result.ok && result.file != null && result.byteLength > 0L) {
                updatedSegments.add(
                    StagedSegmentEntry(
                        seq = active.seq,
                        kind = active.kind,
                        fileName = result.file.name,
                        durationMs = result.durationMs,
                        byteLength = result.byteLength,
                        takeId = active.takeId,
                    ),
                )
            } else {
                partial = true
                val errNote = result.error ?: "视频分段封存失败"
                notes.add(errNote)
                notice = "$errNote（语音问答不受影响）"
            }

            if (failedReason != null) {
                partial = true
                notes.add(failedReason)
            } else if (interrupted) {
                partial = true
                notes.add("录制曾中断")
            }

            storage.writeManifest(
                existing.copy(
                    segments = updatedSegments,
                    hadFailureOrFallback = partial,
                    issueNotes = notes.distinct(),
                    updatedAt = System.currentTimeMillis(),
                ),
            )
        }
        onRecordingChanged(false, notice)
    }
}
