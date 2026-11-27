package com.mockmate.app

import android.view.Surface
import androidx.lifecycle.LifecycleOwner
import com.mockmate.app.core.audio.InMemoryVoiceReviewStorage
import com.mockmate.app.core.audio.InMemoryVoiceTakeStorage
import com.mockmate.app.core.audio.VoicePhase
import com.mockmate.app.core.audio.VoiceServices
import com.mockmate.app.core.network.InterviewDetailDto
import com.mockmate.app.core.network.InterviewPlanSummaryDto
import com.mockmate.app.core.network.InterviewStartReceiptDto
import com.mockmate.app.core.network.InterviewTurnDto
import com.mockmate.app.core.network.PreparationDto
import com.mockmate.app.core.network.PublicPlanDto
import com.mockmate.app.core.network.SourceCountsDto
import com.mockmate.app.core.network.SpeechAssetDto
import com.mockmate.app.core.network.StartInterviewRequest
import com.mockmate.app.core.network.TokenResponse
import com.mockmate.app.core.network.UserDto
import com.mockmate.app.core.network.VoiceConfigDto
import com.mockmate.app.core.network.VoiceDraftDto
import com.mockmate.app.core.operation.InMemoryOperationStore
import com.mockmate.app.core.session.InMemoryDraftStorage
import com.mockmate.app.core.session.InMemoryInterviewDraftStorage
import com.mockmate.app.core.session.InMemorySessionStore
import com.mockmate.app.core.video.ConcatResult
import com.mockmate.app.core.video.DigitalHumanState
import com.mockmate.app.core.video.InMemoryVideoRecordStorage
import com.mockmate.app.core.video.InspectedSegment
import com.mockmate.app.core.video.LocalVideoRecord
import com.mockmate.app.core.video.QuestionStagingManifest
import com.mockmate.app.core.video.SegmentConcatenator
import com.mockmate.app.core.video.SegmentInspector
import com.mockmate.app.core.video.StagedSegmentEntry
import com.mockmate.app.core.video.SubtitleOverlayState
import com.mockmate.app.core.video.VideoAlbumExporter
import com.mockmate.app.core.video.VideoQuestionAssembler
import com.mockmate.app.core.video.VideoQuestionContext
import com.mockmate.app.core.video.VideoRecordStatus
import com.mockmate.app.core.video.VideoRecordStorage
import com.mockmate.app.core.video.VideoRecordingCoordinator
import com.mockmate.app.core.video.VideoSegmentKind
import com.mockmate.app.ui.AppViewModel
import com.mockmate.app.ui.Screen
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.content.TextContent
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class M4VideoUiAndFlowTest {
    @get:Rule
    val temp = TemporaryFolder()

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        explicitNulls = false
    }
    private val headers = headersOf(HttpHeaders.ContentType, "application/json")

    private class FakeCoordinator(
        private val storage: VideoRecordStorage,
    ) : VideoRecordingCoordinator {
        val playedKinds = CopyOnWriteArrayList<VideoSegmentKind>()
        var interruptCalls = 0
        var stopStageCalls = 0

        override fun startStage() = Unit
        override fun stopStage() {
            stopStageCalls += 1
        }
        override fun attachPreviewSurface(surface: Surface, width: Int, height: Int) = Unit
        override fun detachPreviewSurface() = Unit
        override fun bindCamera(lifecycleOwner: LifecycleOwner, onStatus: (Boolean, String?) -> Unit) = Unit
        override fun unbindCamera() = Unit
        override fun setDigitalHumanState(state: DigitalHumanState) = Unit
        override fun setSubtitle(state: SubtitleOverlayState) = Unit
        override fun availableFreeBytes(): Long = 1024L * 1024L * 1024L

        override fun playPromptWithRecording(
            wavFile: File,
            tag: String,
            questionCtx: VideoQuestionContext,
            kind: VideoSegmentKind,
            onRecordingChanged: (Boolean, String?) -> Unit,
            onFinished: (String) -> Unit,
            onError: (String, String) -> Unit,
        ): Boolean {
            playedKinds.add(kind)
            onRecordingChanged(true, null)
            appendSyntheticSegment(questionCtx, kind)
            onRecordingChanged(false, null)
            onFinished(tag)
            return true
        }

        override fun stopPromptPlaybackAndSeal(onRecordingChanged: (Boolean, String?) -> Unit) {
            onRecordingChanged(false, null)
        }

        override fun beginAnswerSegment(
            questionCtx: VideoQuestionContext,
            kind: VideoSegmentKind,
            takeId: String?,
            onRecordingChanged: (Boolean, String?) -> Unit,
        ): String? {
            onRecordingChanged(true, null)
            appendSyntheticSegment(questionCtx, kind, takeId)
            return null
        }

        override fun feedMicPcm16k(bytes: ByteArray, length: Int) = Unit

        override fun endAnswerSegment(interrupted: Boolean, onRecordingChanged: (Boolean, String?) -> Unit) {
            onRecordingChanged(false, null)
        }

        override fun recordQuestionIssue(questionCtx: VideoQuestionContext, reason: String) {
            val base = storage.readManifest(questionCtx.accountId, questionCtx.sessionId, questionCtx.questionId)
                ?: QuestionStagingManifest(
                    accountId = questionCtx.accountId,
                    sessionId = questionCtx.sessionId,
                    questionId = questionCtx.questionId,
                    questionPosition = questionCtx.questionPosition,
                    roleId = questionCtx.roleId,
                    level = questionCtx.level,
                    promptPreview = questionCtx.promptPreview,
                )
            storage.writeManifest(
                base.copy(
                    hadFailureOrFallback = true,
                    issueNotes = (base.issueNotes + reason).distinct(),
                ),
            )
        }

        override fun interruptActiveRecording(onRecordingChanged: (Boolean, String?) -> Unit) {
            interruptCalls += 1
            onRecordingChanged(false, null)
        }

        private fun appendSyntheticSegment(
            ctx: VideoQuestionContext,
            kind: VideoSegmentKind,
            takeId: String? = null,
        ) {
            val dir = storage.stagingDir(ctx.accountId, ctx.sessionId, ctx.questionId)
            dir.mkdirs()
            val base = storage.readManifest(ctx.accountId, ctx.sessionId, ctx.questionId)
                ?: QuestionStagingManifest(
                    accountId = ctx.accountId,
                    sessionId = ctx.sessionId,
                    questionId = ctx.questionId,
                    questionPosition = ctx.questionPosition,
                    roleId = ctx.roleId,
                    level = ctx.level,
                    promptPreview = ctx.promptPreview,
                )
            val seq = base.nextSeq
            val file = File(dir, "seg_%03d.mp4".format(seq))
            file.writeBytes(byteArrayOf(1, 2, 3, 4))
            storage.writeManifest(
                base.copy(
                    nextSeq = seq + 1,
                    segments = base.segments + StagedSegmentEntry(
                        seq = seq,
                        kind = kind,
                        fileName = file.name,
                        durationMs = 3_000L,
                        byteLength = 4L,
                        takeId = takeId,
                    ),
                ),
            )
        }
    }

    private fun fakeAssembler(): VideoQuestionAssembler = VideoQuestionAssembler(
        inspector = object : SegmentInspector {
            override fun inspect(file: File): InspectedSegment =
                if (file.exists() && file.length() > 0L) {
                    InspectedSegment(valid = true, durationUs = 3_000_000L, hasVideo = true, hasAudio = true)
                } else {
                    InspectedSegment(valid = false)
                }
        },
        concatenator = object : SegmentConcatenator {
            override fun concatenate(files: List<File>, outputFile: File): ConcatResult {
                outputFile.parentFile?.mkdirs()
                val total = files.sumOf { it.length() }.coerceAtLeast(8L)
                outputFile.writeBytes(ByteArray(total.toInt()) { 7 })
                return ConcatResult(
                    ok = true,
                    durationMs = files.size * 3_000L,
                    byteLength = outputFile.length(),
                )
            }
        },
    )

    private fun TestScope.awaitState(done: () -> Boolean) {
        testScheduler.runCurrent()
        val end = System.currentTimeMillis() + 6_000
        while (!done() && System.currentTimeMillis() < end) {
            testScheduler.runCurrent()
            Thread.sleep(5)
        }
        testScheduler.runCurrent()
        assertTrue("did not reach expected state", done())
    }

    private fun planDto() = PublicPlanDto(
        id = "plan-1",
        preparation_id = "prep-1",
        input_revision = 1,
        revision = 1,
        state = "confirmed",
        role_id = "java-backend",
        level = "intern",
        main_question_count = 6,
        source_counts = SourceCountsDto(3, 3),
        resume_snapshot_id = "snap-res",
        jd_snapshot_id = "snap-jd",
        created_at = "2026-11-24T00:00:00Z",
        confirmed_at = "2026-11-24T00:01:00Z",
    )

    private fun turnDto(
        turnId: String,
        questionId: String,
        position: Int,
        kind: String = "main",
        prompt: String = "请介绍你的核心项目经历",
    ) = InterviewTurnDto(
        turn_id = turnId,
        question_id = questionId,
        position = position,
        kind = kind,
        prompt = prompt,
        status = "pending",
    )

    private fun detailDto(
        sessionId: String = "sess-1",
        mode: String = "video",
        status: String = "active",
        phase: String = "awaiting_answer",
        currentTurn: InterviewTurnDto? = turnDto("turn-1", "q-1", 1),
    ) = InterviewDetailDto(
        session_id = sessionId,
        plan_id = "plan-1",
        preparation_id = "prep-1",
        role_id = "java-backend",
        level = "intern",
        mode = mode,
        status = status,
        phase = phase,
        revision = 1,
        started_at = "2026-11-24T00:00:00Z",
        plan_summary = InterviewPlanSummaryDto(
            plan_id = "plan-1",
            main_question_count = 6,
            source_counts = SourceCountsDto(3, 3),
        ),
        opening_text = "你好，欢迎来到模拟面试。",
        current_turn = currentTurn,
        allowed_actions = if (status == "ended") emptyList() else listOf("pause", "skip", "finish"),
        transcript = listOfNotNull(currentTurn),
        report_state = if (status == "ended") "ready" else "not_requested",
    )

    @Test
    fun startVideoInterviewSendsVideoModeAndSurfacesOriginalModeNoticeOnMismatch() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        val capturedRequests = CopyOnWriteArrayList<StartInterviewRequest>()
        var serverReceiptMode = "video"

        val engine = MockEngine { req ->
            when (req.url.encodedPath) {
                "/v1/auth/login" -> respond(
                    json.encodeToString(TokenResponse("tok-1", "bearer", "2026-12-01T00:00:00Z", UserDto("acc-1", "alice"))),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/voice/config" -> respond(
                    json.encodeToString(VoiceConfigDto(true, 120, "pcm_s16le/16000/mono", "stella", "test")),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/preparations/prep-1" -> respond(
                    json.encodeToString(
                        PreparationDto(
                            id = "prep-1",
                            revision = 1,
                            role_id = "java-backend",
                            level = "intern",
                            main_question_count = 6,
                            resume_snapshot_id = "snap-res",
                            jd_snapshot_id = "snap-jd",
                            match_report_id = "match-1",
                            current_plan_id = "plan-1",
                            created_at = "2026-11-24T00:00:00Z",
                            updated_at = "2026-11-24T00:00:00Z",
                        ),
                    ),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/plans/plan-1" -> respond(json.encodeToString(planDto()), HttpStatusCode.OK, headers)
                "/v1/plans/plan-1/interviews" -> {
                    val raw = (req.body as TextContent).text
                    capturedRequests.add(json.decodeFromString<StartInterviewRequest>(raw))
                    respond(
                        json.encodeToString(InterviewStartReceiptDto("sess-1", 1, serverReceiptMode)),
                        HttpStatusCode.OK,
                        headers,
                    )
                }
                "/v1/interviews/sess-1" -> respond(
                    json.encodeToString(detailDto(sessionId = "sess-1", mode = serverReceiptMode)),
                    HttpStatusCode.OK,
                    headers,
                )
                else -> respond("""{"items":[]}""", HttpStatusCode.OK, headers)
            }
        }

        val storage = InMemoryVideoRecordStorage(temp.newFolder("storage1"))
        val coordinator = FakeCoordinator(storage)
        val vm = AppViewModel(
            sessionStore = InMemorySessionStore(),
            drafts = InMemoryDraftStorage(),
            interviewDrafts = InMemoryInterviewDraftStorage(),
            operationStore = InMemoryOperationStore(),
            httpEngine = engine,
            ioDispatcher = dispatcher,
            bootstrapOnInit = false,
            voiceServices = VoiceServices(
                takes = InMemoryVoiceTakeStorage(temp.newFolder("takes1")),
                reviews = InMemoryVoiceReviewStorage(),
                cacheRoot = temp.newFolder("cache1"),
            ),
            videoRecords = storage,
            videoAssembler = fakeAssembler(),
            videoController = coordinator,
        )
        try {
            vm.authenticate(false, "alice", "pw")
            awaitState { vm.state.value.account?.id == "acc-1" && vm.state.value.voiceConfig?.available == true }
            vm.openPlan("prep-1")
            awaitState { vm.state.value.plan?.id == "plan-1" }

            // 1. 服务端原本已是 text 场：应透出原场模式提示
            serverReceiptMode = "text"
            vm.startInterviewForPlan("prep-1", vm.state.value.plan!!, mode = "video")
            awaitState { vm.state.value.stack.lastOrNull() == Screen.InterviewRoom("sess-1") && vm.state.value.interviewDetail != null }
            assertEquals("video", capturedRequests.last().mode)
            assertTrue(capturedRequests.last().audio_processing_consent)
            assertEquals("INTERVIEW_ORIGINAL_MODE", vm.state.value.message?.code)
            assertTrue(vm.state.value.message?.text?.contains("文字") == true)

            // 2. 返回计划页再开新视频场成功
            vm.back()
            awaitState { vm.state.value.stack.lastOrNull() is Screen.PlanHub }
            serverReceiptMode = "video"
            vm.startInterviewForPlan("prep-1", vm.state.value.plan!!, mode = "video")
            awaitState {
                vm.state.value.stack.lastOrNull() == Screen.InterviewRoom("sess-1") &&
                    vm.state.value.interviewDetail?.mode == "video"
            }
        } finally {
            vm.closeForTest()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun precheckGatesAutoPlayPromptsRecordMainAndReplayAndTextFallbackMarksPartial() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        var currentDetail = detailDto(sessionId = "sess-1", mode = "video")

        val engine = MockEngine { req ->
            when (req.url.encodedPath) {
                "/v1/auth/login" -> respond(
                    json.encodeToString(TokenResponse("tok-1", "bearer", "2026-12-01T00:00:00Z", UserDto("acc-1", "alice"))),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/voice/config" -> respond(
                    json.encodeToString(VoiceConfigDto(true, 120, "pcm_s16le/16000/mono", "stella", "test")),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/interviews/sess-1" -> respond(json.encodeToString(currentDetail), HttpStatusCode.OK, headers)
                "/v1/interviews/sess-1/turns/turn-1/voice-draft" -> respond(
                    json.encodeToString(VoiceDraftDto("sess-1", "turn-1", 0)),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/interviews/sess-1/turns/turn-2/voice-draft" -> respond(
                    json.encodeToString(VoiceDraftDto("sess-1", "turn-2", 0)),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/interviews/sess-1/speech" -> respond(
                    json.encodeToString(
                        SpeechAssetDto(
                            id = "speech-1",
                            session_id = "sess-1",
                            segment = "turn",
                            turn_id = currentDetail.current_turn?.turn_id,
                            status = "ready",
                            voice_id = "stella",
                            provider = "test",
                            format = "wav/24000/mono",
                            created_at = "2026-11-24T00:00:00Z",
                            updated_at = "2026-11-24T00:00:00Z",
                        ),
                    ),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/speech-assets/speech-1/content" -> respond(
                    ByteArray(128) { 1 },
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "audio/wav"),
                )
                else -> respond("""{"items":[]}""", HttpStatusCode.OK, headers)
            }
        }

        val storage = InMemoryVideoRecordStorage(temp.newFolder("storage2"))
        val coordinator = FakeCoordinator(storage)
        val vm = AppViewModel(
            sessionStore = InMemorySessionStore(),
            drafts = InMemoryDraftStorage(),
            interviewDrafts = InMemoryInterviewDraftStorage(),
            operationStore = InMemoryOperationStore(),
            httpEngine = engine,
            ioDispatcher = dispatcher,
            bootstrapOnInit = false,
            voiceServices = VoiceServices(
                takes = InMemoryVoiceTakeStorage(temp.newFolder("takes2")),
                reviews = InMemoryVoiceReviewStorage(),
                cacheRoot = temp.newFolder("cache2"),
            ),
            videoRecords = storage,
            videoAssembler = fakeAssembler(),
            videoController = coordinator,
        )
        try {
            vm.authenticate(false, "alice", "pw")
            awaitState { vm.state.value.account?.id == "acc-1" }

            vm.openInterview("sess-1")
            awaitState { vm.state.value.interviewDetail?.session_id == "sess-1" }

            // 预检未通过前：ensureVoicePrompt 不应自动播报
            vm.ensureVoicePrompt("sess-1", "turn-1")
            testScheduler.advanceUntilIdle()
            assertTrue(coordinator.playedKinds.isEmpty())

            // 通过预检：自动播报并录制 PROMPT_MAIN
            vm.markVideoPrecheckPassed("sess-1")
            awaitState { coordinator.playedKinds.contains(VideoSegmentKind.PROMPT_MAIN) }
            assertEquals(listOf(VideoSegmentKind.PROMPT_MAIN), coordinator.playedKinds)

            // 手动重播题目：追加 PROMPT_REPLAY
            vm.playVoiceSegment("sess-1", "turn", "turn-1")
            awaitState { coordinator.playedKinds.size == 2 }
            assertEquals(
                listOf(VideoSegmentKind.PROMPT_MAIN, VideoSegmentKind.PROMPT_REPLAY),
                coordinator.playedKinds,
            )

            // 切到文字兜底：标记当前题 manifest 为 PARTIAL 问题
            vm.useVoiceTextFallback()
            val stagedQ1 = storage.readManifest("acc-1", "sess-1", "q-1")
            assertTrue(stagedQ1?.hadFailureOrFallback == true)

            // 进入 deciding_follow_up（current_turn == null）：绝不能提前结算 Q1
            currentDetail = detailDto(
                sessionId = "sess-1",
                mode = "video",
                phase = "deciding_follow_up",
                currentTurn = null,
            )
            vm.loadInterview("sess-1")
            awaitState { vm.state.value.interviewDetail?.phase == "deciding_follow_up" }
            assertNull(storage.getQuestionRecord("acc-1", "sess-1", "q-1"))

            // 进入 Q2：Q1 触发本地拼接结算并标记 PARTIAL
            currentDetail = detailDto(
                sessionId = "sess-1",
                mode = "video",
                phase = "awaiting_answer",
                currentTurn = turnDto("turn-2", "q-2", 2, prompt = "请谈谈并发控制"),
            )
            vm.loadInterview("sess-1")
            awaitState { vm.state.value.sessionVideoRecords["q-1"] != null }
            val q1Record = vm.state.value.sessionVideoRecords["q-1"]!!
            assertEquals(VideoRecordStatus.PARTIAL, q1Record.status)
            assertEquals(2, q1Record.segmentCount)
            assertTrue(File(q1Record.filePath).exists())
        } finally {
            vm.closeForTest()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun backgroundLogoutIsolatesAccountsAndDeleteQuestionUpdatesState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        var currentUser = UserDto("acc-a", "alice")

        val engine = MockEngine { req ->
            when (req.url.encodedPath) {
                "/v1/auth/login" -> respond(
                    json.encodeToString(TokenResponse("tok-${currentUser.id}", "bearer", "2026-12-01T00:00:00Z", currentUser)),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/auth/logout" -> respond("", HttpStatusCode.NoContent, headers)
                "/v1/voice/config" -> respond(
                    json.encodeToString(VoiceConfigDto(true, 120, "pcm_s16le/16000/mono", "stella", "test")),
                    HttpStatusCode.OK,
                    headers,
                )
                else -> respond("""{"items":[]}""", HttpStatusCode.OK, headers)
            }
        }

        val root = temp.newFolder("storage3")
        val storage = InMemoryVideoRecordStorage(root)
        val coordinator = FakeCoordinator(storage)
        val finalMp4 = storage.finalVideoFile("acc-a", "sess-a", "q-a").apply {
            parentFile?.mkdirs()
            writeBytes(ByteArray(256) { 5 })
        }
        storage.upsertRecord(
            LocalVideoRecord(
                accountId = "acc-a",
                sessionId = "sess-a",
                questionId = "q-a",
                questionPosition = 1,
                roleId = "java-backend",
                level = "intern",
                promptPreview = "题目A",
                filePath = finalMp4.absolutePath,
                status = VideoRecordStatus.COMPLETE,
                durationMs = 15_000L,
                byteLength = 256L,
                segmentCount = 2,
            ),
        )

        val vm = AppViewModel(
            sessionStore = InMemorySessionStore(),
            drafts = InMemoryDraftStorage(),
            interviewDrafts = InMemoryInterviewDraftStorage(),
            operationStore = InMemoryOperationStore(),
            httpEngine = engine,
            ioDispatcher = dispatcher,
            bootstrapOnInit = false,
            voiceServices = VoiceServices(
                takes = InMemoryVoiceTakeStorage(temp.newFolder("takes3")),
                reviews = InMemoryVoiceReviewStorage(),
                cacheRoot = temp.newFolder("cache3"),
            ),
            videoRecords = storage,
            videoAssembler = fakeAssembler(),
            videoController = coordinator,
        )
        try {
            vm.authenticate(false, "alice", "pw")
            awaitState { vm.state.value.account?.id == "acc-a" && vm.state.value.allLocalVideos.size == 1 }
            assertEquals(256L, vm.state.value.localVideosTotalBytes)

            // 切后台时若有活跃分段会触发中断封存
            vm.updateVideoCameraStatus(true, null)
            vm.markVideoPrecheckPassed("sess-a")
            // 触发退出登录前先切回登录态 -> 退出应释放舞台并清空可见视频列表
            vm.logout()
            awaitState { vm.state.value.account == null && vm.state.value.allLocalVideos.isEmpty() }
            assertEquals(0L, vm.state.value.localVideosTotalBytes)
            assertTrue(coordinator.stopStageCalls >= 1)

            // 登录账号 B：绝不能看到账号 A 的任何录像
            currentUser = UserDto("acc-b", "bob")
            vm.authenticate(false, "bob", "pw")
            awaitState { vm.state.value.account?.id == "acc-b" }
            vm.refreshAccountVideos()
            testScheduler.advanceUntilIdle()
            assertTrue(vm.state.value.allLocalVideos.isEmpty())
            assertEquals(0L, vm.state.value.localVideosTotalBytes)

            // 重新登录账号 A 并删除单题录像
            vm.logout()
            awaitState { vm.state.value.account == null }
            currentUser = UserDto("acc-a", "alice")
            vm.authenticate(false, "alice", "pw")
            awaitState { vm.state.value.account?.id == "acc-a" && vm.state.value.allLocalVideos.size == 1 }

            vm.deleteQuestionVideo("sess-a", "q-a")
            awaitState { vm.state.value.allLocalVideos.isEmpty() }
            assertFalse(finalMp4.exists())
            assertEquals(0L, vm.state.value.localVideosTotalBytes)
        } finally {
            vm.closeForTest()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun setAppVisibleFalseInterruptsActiveSegmentAndSessionEndAssemblesQuestion() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        var holdPlaybackOpen = true
        var currentDetail = detailDto(sessionId = "sess-end", mode = "video")

        val engine = MockEngine { req ->
            when (req.url.encodedPath) {
                "/v1/auth/login" -> respond(
                    json.encodeToString(TokenResponse("tok-1", "bearer", "2026-12-01T00:00:00Z", UserDto("acc-1", "alice"))),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/voice/config" -> respond(
                    json.encodeToString(VoiceConfigDto(true, 120, "pcm_s16le/16000/mono", "stella", "test")),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/interviews/sess-end" -> respond(json.encodeToString(currentDetail), HttpStatusCode.OK, headers)
                "/v1/interviews/sess-end/turns/turn-1/voice-draft" -> respond(
                    json.encodeToString(VoiceDraftDto("sess-end", "turn-1", 0)),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/interviews/sess-end/speech" -> respond(
                    json.encodeToString(
                        SpeechAssetDto(
                            id = "speech-end",
                            session_id = "sess-end",
                            segment = "turn",
                            turn_id = "turn-1",
                            status = "ready",
                            voice_id = "stella",
                            provider = "test",
                            format = "wav/24000/mono",
                            created_at = "2026-11-24T00:00:00Z",
                            updated_at = "2026-11-24T00:00:00Z",
                        ),
                    ),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/speech-assets/speech-end/content" -> respond(
                    ByteArray(128) { 1 },
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "audio/wav"),
                )
                else -> respond("""{"items":[]}""", HttpStatusCode.OK, headers)
            }
        }

        val storage = InMemoryVideoRecordStorage(temp.newFolder("storage4"))
        val coordinator = object : VideoRecordingCoordinator by FakeCoordinator(storage) {
            var sealOrInterruptCalls = 0
            override fun playPromptWithRecording(
                wavFile: File,
                tag: String,
                questionCtx: VideoQuestionContext,
                kind: VideoSegmentKind,
                onRecordingChanged: (Boolean, String?) -> Unit,
                onFinished: (String) -> Unit,
                onError: (String, String) -> Unit,
            ): Boolean {
                onRecordingChanged(true, null)
                val dir = storage.stagingDir(questionCtx.accountId, questionCtx.sessionId, questionCtx.questionId)
                dir.mkdirs()
                val seg = File(dir, "seg_001.mp4").apply { writeBytes(byteArrayOf(9, 8, 7, 6)) }
                storage.writeManifest(
                    QuestionStagingManifest(
                        accountId = questionCtx.accountId,
                        sessionId = questionCtx.sessionId,
                        questionId = questionCtx.questionId,
                        questionPosition = questionCtx.questionPosition,
                        roleId = questionCtx.roleId,
                        level = questionCtx.level,
                        promptPreview = questionCtx.promptPreview,
                        nextSeq = 2,
                        segments = listOf(
                            StagedSegmentEntry(1, kind, seg.name, 2_000L, 4L),
                        ),
                    ),
                )
                if (!holdPlaybackOpen) {
                    onRecordingChanged(false, null)
                    onFinished(tag)
                }
                return true
            }

            override fun stopPromptPlaybackAndSeal(onRecordingChanged: (Boolean, String?) -> Unit) {
                sealOrInterruptCalls += 1
                onRecordingChanged(false, null)
            }

            override fun interruptActiveRecording(onRecordingChanged: (Boolean, String?) -> Unit) {
                sealOrInterruptCalls += 1
                onRecordingChanged(false, null)
            }
        }

        val vm = AppViewModel(
            sessionStore = InMemorySessionStore(),
            drafts = InMemoryDraftStorage(),
            interviewDrafts = InMemoryInterviewDraftStorage(),
            operationStore = InMemoryOperationStore(),
            httpEngine = engine,
            ioDispatcher = dispatcher,
            bootstrapOnInit = false,
            voiceServices = VoiceServices(
                takes = InMemoryVoiceTakeStorage(temp.newFolder("takes4")),
                reviews = InMemoryVoiceReviewStorage(),
                cacheRoot = temp.newFolder("cache4"),
            ),
            videoRecords = storage,
            videoAssembler = fakeAssembler(),
            videoController = coordinator,
        )
        try {
            vm.authenticate(false, "alice", "pw")
            awaitState { vm.state.value.account?.id == "acc-1" }

            vm.openInterview("sess-end")
            awaitState { vm.state.value.interviewDetail?.session_id == "sess-end" }

            // 预检通过后开始播题录制（模拟播报尚未结束，处于 videoRecordingSegment = true）
            vm.markVideoPrecheckPassed("sess-end")
            awaitState { vm.state.value.videoRecordingSegment }

            // 退至后台：应中断并封存活跃录像片段
            vm.setAppVisible(false)
            awaitState {
                coordinator.sealOrInterruptCalls >= 1 &&
                    !vm.state.value.videoRecordingSegment &&
                    vm.state.value.voicePhase != VoicePhase.PLAYING
            }

            // 会话结束：应自动完成当前题的拼接与落库
            currentDetail = detailDto(
                sessionId = "sess-end",
                mode = "video",
                status = "ended",
                phase = "closed",
                currentTurn = null,
            )
            vm.setAppVisible(true)
            awaitState { vm.state.value.sessionVideoRecords["q-1"]?.status == VideoRecordStatus.COMPLETE }
            assertEquals(1, vm.state.value.allLocalVideos.size)
        } finally {
            vm.closeForTest()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun replayVideoPromptCapsManualReplaysAtTwoPerTurn() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        var currentDetail = detailDto(sessionId = "sess-cap", mode = "video")

        val engine = MockEngine { req ->
            when (req.url.encodedPath) {
                "/v1/auth/login" -> respond(
                    json.encodeToString(TokenResponse("tok-1", "bearer", "2026-12-01T00:00:00Z", UserDto("acc-1", "alice"))),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/voice/config" -> respond(
                    json.encodeToString(VoiceConfigDto(true, 120, "pcm_s16le/16000/mono", "stella", "test")),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/interviews/sess-cap" -> respond(json.encodeToString(currentDetail), HttpStatusCode.OK, headers)
                "/v1/interviews/sess-cap/turns/turn-1/voice-draft",
                "/v1/interviews/sess-cap/turns/turn-2/voice-draft" -> respond(
                    json.encodeToString(VoiceDraftDto("sess-cap", currentDetail.current_turn?.turn_id ?: "turn-1", 0)),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/interviews/sess-cap/speech" -> respond(
                    json.encodeToString(
                        SpeechAssetDto(
                            id = "speech-cap",
                            session_id = "sess-cap",
                            segment = "turn",
                            turn_id = currentDetail.current_turn?.turn_id,
                            status = "ready",
                            voice_id = "stella",
                            provider = "test",
                            format = "wav/24000/mono",
                            created_at = "2026-11-24T00:00:00Z",
                            updated_at = "2026-11-24T00:00:00Z",
                        ),
                    ),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/speech-assets/speech-cap/content" -> respond(
                    ByteArray(128) { 1 },
                    HttpStatusCode.OK,
                    headersOf(HttpHeaders.ContentType, "audio/wav"),
                )
                else -> respond("""{"items":[]}""", HttpStatusCode.OK, headers)
            }
        }

        val storage = InMemoryVideoRecordStorage(temp.newFolder("storage-cap"))
        val coordinator = FakeCoordinator(storage)
        val vm = AppViewModel(
            sessionStore = InMemorySessionStore(),
            drafts = InMemoryDraftStorage(),
            interviewDrafts = InMemoryInterviewDraftStorage(),
            operationStore = InMemoryOperationStore(),
            httpEngine = engine,
            ioDispatcher = dispatcher,
            bootstrapOnInit = false,
            voiceServices = VoiceServices(
                takes = InMemoryVoiceTakeStorage(temp.newFolder("takes-cap")),
                reviews = InMemoryVoiceReviewStorage(),
                cacheRoot = temp.newFolder("cache-cap"),
            ),
            videoRecords = storage,
            videoAssembler = fakeAssembler(),
            videoController = coordinator,
        )
        try {
            vm.authenticate(false, "alice", "pw")
            awaitState { vm.state.value.account?.id == "acc-1" }

            vm.openInterview("sess-cap")
            awaitState { vm.state.value.interviewDetail?.session_id == "sess-cap" }

            // 自动首次播题不消耗手动重播次数
            vm.markVideoPrecheckPassed("sess-cap")
            awaitState { coordinator.playedKinds.size == 1 && vm.state.value.voicePhase == VoicePhase.IDLE }
            assertEquals(2, vm.remainingVideoPromptReplays("turn-1"))

            // 第 1 次手动重播
            vm.replayVideoPrompt("sess-cap", "turn-1")
            awaitState { coordinator.playedKinds.size == 2 && vm.state.value.voicePhase == VoicePhase.IDLE }
            assertEquals(1, vm.remainingVideoPromptReplays("turn-1"))

            // 第 2 次手动重播
            vm.replayVideoPrompt("sess-cap", "turn-1")
            awaitState { coordinator.playedKinds.size == 3 && vm.state.value.voicePhase == VoicePhase.IDLE }
            assertEquals(0, vm.remainingVideoPromptReplays("turn-1"))

            // 第 3 次手动重播被限制，不会继续调用播放器
            vm.replayVideoPrompt("sess-cap", "turn-1")
            testScheduler.advanceUntilIdle()
            assertEquals(3, coordinator.playedKinds.size)
            assertEquals(0, vm.remainingVideoPromptReplays("turn-1"))

            // 切换到 turn-2 后重新拥有 2 次重播额度
            currentDetail = detailDto(
                sessionId = "sess-cap",
                mode = "video",
                phase = "awaiting_answer",
                currentTurn = turnDto("turn-2", "q-2", 2),
            )
            vm.loadInterview("sess-cap")
            awaitState { vm.state.value.interviewDetail?.current_turn?.turn_id == "turn-2" }
            assertEquals(2, vm.remainingVideoPromptReplays("turn-2"))
        } finally {
            vm.closeForTest()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun exportDisplayNameSanitizesRoleAndIncludesPositionAndTimestamp() {
        val name = VideoAlbumExporter.buildExportDisplayName(
            roleId = "java/backend intern",
            questionPosition = 3,
            timestampMs = 1_795_400_000_000L,
        )
        assertTrue(name.startsWith("MockMate_java_backend_intern_Q3_"))
        assertTrue(name.endsWith(".mp4"))
        assertFalse(name.contains('/'))
    }
}
