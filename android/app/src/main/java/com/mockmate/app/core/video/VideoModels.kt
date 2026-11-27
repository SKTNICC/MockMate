package com.mockmate.app.core.video

import kotlinx.serialization.Serializable

@Serializable
enum class VideoSegmentKind {
    PROMPT_MAIN,
    ANSWER_MAIN,
    PROMPT_REPLAY,
    ANSWER_RERECORD,
    PROMPT_FOLLOW_UP,
    ANSWER_FOLLOW_UP,
}

@Serializable
enum class VideoRecordStatus {
    RECORDING,
    ASSEMBLING,
    COMPLETE,
    PARTIAL,
    FAILED,
    UNAVAILABLE,
}

@Serializable
data class StagedSegmentEntry(
    val seq: Int,
    val kind: VideoSegmentKind,
    val fileName: String,
    val durationMs: Long,
    val byteLength: Long,
    val takeId: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
)

@Serializable
data class QuestionStagingManifest(
    val accountId: String,
    val sessionId: String,
    val questionId: String,
    val questionPosition: Int,
    val roleId: String,
    val level: String,
    val promptPreview: String,
    val nextSeq: Int = 1,
    val segments: List<StagedSegmentEntry> = emptyList(),
    val hadFailureOrFallback: Boolean = false,
    val issueNotes: List<String> = emptyList(),
    val updatedAt: Long = System.currentTimeMillis(),
)

@Serializable
data class LocalVideoRecord(
    val accountId: String,
    val sessionId: String,
    val questionId: String,
    val questionPosition: Int,
    val roleId: String,
    val level: String,
    val promptPreview: String,
    val filePath: String,
    val status: VideoRecordStatus,
    val durationMs: Long = 0L,
    val byteLength: Long = 0L,
    val segmentCount: Int = 0,
    val issueReason: String? = null,
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis(),
)

data class QuotaCheck(
    val allowed: Boolean,
    val reason: String? = null,
)

/**
 * 本地单题分段拼接保护阈值：防止多次重播/重录无限撑爆手机存储，同时确保语音问答不中断。
 */
object VideoQuotaPolicy {
    const val MAX_QUESTION_BYTES = 300L * 1024L * 1024L
    const val MAX_QUESTION_DURATION_MS = 15L * 60L * 1000L
    const val MIN_FREE_STORAGE_BYTES = 200L * 1024L * 1024L

    fun checkCanRecordSegment(
        accumulatedBytes: Long,
        accumulatedDurationMs: Long,
        availableFreeBytes: Long,
    ): QuotaCheck {
        if (availableFreeBytes < MIN_FREE_STORAGE_BYTES) {
            return QuotaCheck(
                allowed = false,
                reason = "设备剩余存储不足 200 MB，已停止追加录像；语音问答可正常继续",
            )
        }
        if (accumulatedBytes >= MAX_QUESTION_BYTES) {
            return QuotaCheck(
                allowed = false,
                reason = "本题累计录像已达 300 MB 上限，后续重播/重录仅保留语音问答",
            )
        }
        if (accumulatedDurationMs >= MAX_QUESTION_DURATION_MS) {
            return QuotaCheck(
                allowed = false,
                reason = "本题累计录像已达 15 分钟上限，后续重播/重录仅保留语音问答",
            )
        }
        return QuotaCheck(allowed = true)
    }
}
