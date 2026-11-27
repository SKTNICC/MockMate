package com.mockmate.app

import com.mockmate.app.core.network.PreparationDto
import com.mockmate.app.core.network.TokenResponse
import com.mockmate.app.core.network.UserDto
import com.mockmate.app.core.network.VoiceConfigDto
import com.mockmate.app.core.operation.InMemoryOperationStore
import com.mockmate.app.core.session.InMemoryDraftStorage
import com.mockmate.app.core.session.InMemoryInterviewDraftStorage
import com.mockmate.app.core.session.InMemorySessionStore
import com.mockmate.app.core.session.StoredSession
import com.mockmate.app.ui.AppViewModel
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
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
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * W00 回归：冷启恢复登录态时 MainActivity.onStart() 可能早于 bootstrap() 完成，
 * 须由 bootstrap() 恢复后及 openPlan() 兜底刷新 voiceConfig，避免误报未配置。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class M4ColdStartVoiceConfigTest {
    private val json = Json { encodeDefaults = true; explicitNulls = false }
    private val headers = headersOf(HttpHeaders.ContentType, "application/json")

    private fun TestScope.awaitState(done: () -> Boolean) {
        testScheduler.runCurrent()
        val end = System.currentTimeMillis() + 5_000
        while (!done() && System.currentTimeMillis() < end) {
            testScheduler.runCurrent()
            Thread.sleep(5)
        }
        testScheduler.runCurrent()
        assertTrue("did not reach expected state", done())
    }

    @Test
    fun coldStartLoadsVoiceConfigAfterBootstrapRestoresSession() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        var voiceCalls = 0
        val engine = MockEngine { req ->
            when (req.url.encodedPath) {
                "/v1/me" -> respond(
                    json.encodeToString(UserDto("acc-1", "alice")),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/voice/config" -> {
                    voiceCalls += 1
                    respond(
                        json.encodeToString(
                            VoiceConfigDto(
                                available = true,
                                max_answer_seconds = 120,
                                format = "pcm_s16le/16000/mono",
                                tts_voice_id = "stella",
                                speech_provider = "test",
                            ),
                        ),
                        HttpStatusCode.OK,
                        headers,
                    )
                }
                else -> respond("""{"items":[]}""", HttpStatusCode.OK, headers)
            }
        }
        val vm = AppViewModel(
            sessionStore = InMemorySessionStore(StoredSession("acc-1", "alice", "tok-1")),
            drafts = InMemoryDraftStorage(),
            interviewDrafts = InMemoryInterviewDraftStorage(),
            operationStore = InMemoryOperationStore(),
            httpEngine = engine,
            ioDispatcher = dispatcher,
            bootstrapOnInit = true,
        )
        try {
            // 模拟 MainActivity.onStart() 在 bootstrap() 完成前触发。
            vm.setAppVisible(true)
            awaitState { !vm.state.value.booting && vm.state.value.voiceConfig != null }
            assertEquals("acc-1", vm.state.value.account?.id)
            assertEquals(true, vm.state.value.voiceConfig?.available)
            assertTrue(voiceCalls >= 1)
        } finally {
            vm.closeForTest()
            Dispatchers.resetMain()
        }
    }

    @Test
    fun openPlanRetriesVoiceConfigWhenInitiallyNull() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        var voiceCalls = 0
        val engine = MockEngine { req ->
            when (req.url.encodedPath) {
                "/v1/auth/login" -> respond(
                    json.encodeToString(
                        TokenResponse("tok-1", "bearer", "2026-12-01T00:00:00Z", UserDto("acc-1", "alice")),
                    ),
                    HttpStatusCode.OK,
                    headers,
                )
                "/v1/voice/config" -> {
                    voiceCalls += 1
                    if (voiceCalls == 1) {
                        respond(
                            """{"error":{"code":"SPEECH_NOT_CONFIGURED","message":"unavailable","request_id":"req-1","retryable":false}}""",
                            HttpStatusCode.ServiceUnavailable,
                            headers,
                        )
                    } else {
                        respond(
                            json.encodeToString(
                                VoiceConfigDto(
                                    available = true,
                                    max_answer_seconds = 120,
                                    format = "pcm_s16le/16000/mono",
                                    tts_voice_id = "stella",
                                    speech_provider = "test",
                                ),
                            ),
                            HttpStatusCode.OK,
                            headers,
                        )
                    }
                }
                "/v1/preparations/prep-1" -> respond(
                    json.encodeToString(
                        PreparationDto(
                            id = "prep-1",
                            revision = 1,
                            role_id = "java-backend",
                            level = "intern",
                            main_question_count = 6,
                            created_at = "2026-11-24T00:00:00Z",
                            updated_at = "2026-11-24T00:00:00Z",
                        ),
                    ),
                    HttpStatusCode.OK,
                    headers,
                )
                else -> respond("""{"items":[]}""", HttpStatusCode.OK, headers)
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
        )
        try {
            vm.authenticate(false, "alice", "pw")
            awaitState { vm.state.value.account != null && voiceCalls >= 1 }
            // authenticate() 触发的第 1 次 /voice/config 返回 503，因此初始为 null。
            assertNull(vm.state.value.voiceConfig)

            vm.openPlan("prep-1")
            awaitState { vm.state.value.voiceConfig?.available == true }
            assertEquals(true, vm.state.value.voiceConfig?.available)
            assertTrue(voiceCalls >= 2)
        } finally {
            vm.closeForTest()
            Dispatchers.resetMain()
        }
    }
}
