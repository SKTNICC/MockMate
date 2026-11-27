package com.mockmate.app

import com.mockmate.app.core.network.InterviewDetailDto
import com.mockmate.app.core.network.InterviewHistoryItemDto
import com.mockmate.app.core.network.InterviewReportDto
import com.mockmate.app.core.network.InterviewStartReceiptDto
import com.mockmate.app.core.network.StartInterviewRequest
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class M4VideoDtoTest {
    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
        encodeDefaults = true
    }

    @Test
    fun videoModeRequestsAndReceiptsRoundTrip() {
        val req = StartInterviewRequest(
            plan_revision = 2,
            external_processing_consent = true,
            mode = "video",
            audio_processing_consent = true,
        )
        val decodedReq = json.decodeFromString<StartInterviewRequest>(json.encodeToString(req))
        assertEquals("video", decodedReq.mode)
        assertEquals(true, decodedReq.audio_processing_consent)

        val receipt = json.decodeFromString<InterviewStartReceiptDto>(
            """{"session_id":"s1","revision":1,"mode":"video"}""",
        )
        assertEquals("video", receipt.mode)

        val detail = json.decodeFromString<InterviewDetailDto>(
            """
            {
              "session_id":"s1","plan_id":"p1","preparation_id":"pr1",
              "role_id":"java-backend","level":"intern","mode":"video",
              "status":"active","phase":"awaiting_answer","revision":1,
              "started_at":"2026-11-24T00:00:00Z",
              "plan_summary":{"plan_id":"p1","main_question_count":6,"source_counts":{"bank":3,"generated":3}},
              "opening_text":"opening","report_state":"not_requested"
            }
            """.trimIndent(),
        )
        assertEquals("video", detail.mode)

        val historyItem = json.decodeFromString<InterviewHistoryItemDto>(
            """
            {
              "session_id":"s1","plan_id":"p1","preparation_id":"pr1",
              "role_id":"java-backend","level":"intern","mode":"video",
              "status":"ended","started_at":"2026-11-24T00:00:00Z",
              "main_question_count":6,"answered_main_count":6,"report_state":"ready"
            }
            """.trimIndent(),
        )
        assertEquals("video", historyItem.mode)
    }

    @Test
    fun interviewReportSupportsVideoAndLegacyDefaultMode() {
        val videoReport = json.decodeFromString<InterviewReportDto>(
            """
            {
              "report_id":"r1","session_id":"s1","role_id":"java-backend","level":"intern",
              "mode":"video","quality":"full","rubric_policy_version":"m2-rubric-policy-v1",
              "created_at":"2026-11-24T00:00:00Z","end_reason":"completed",
              "coverage":{
                "planned":6,"presented":6,"answered":6,"skipped":0,"unanswered":0,"not_reached":0,
                "scored":6,"bank_planned":3,"bank_answered":3,"generated_planned":3,"generated_answered":3,
                "follow_up_presented":0,"follow_up_answered":0
              }
            }
            """.trimIndent(),
        )
        assertEquals("video", videoReport.mode)

        val legacyReport = json.decodeFromString<InterviewReportDto>(
            """
            {
              "report_id":"r2","session_id":"s2","role_id":"java-backend","level":"intern",
              "quality":"full","rubric_policy_version":"m2-rubric-policy-v1",
              "created_at":"2026-11-20T00:00:00Z","end_reason":"completed",
              "coverage":{
                "planned":6,"presented":6,"answered":6,"skipped":0,"unanswered":0,"not_reached":0,
                "scored":6,"bank_planned":3,"bank_answered":3,"generated_planned":3,"generated_answered":3,
                "follow_up_presented":0,"follow_up_answered":0
              }
            }
            """.trimIndent(),
        )
        assertEquals("text", legacyReport.mode)
    }
}
