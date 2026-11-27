package com.mockmate.app.core.video

import com.mockmate.app.R
import com.mockmate.app.core.audio.VoicePhase

enum class DigitalHumanState {
    LISTENING,
    THINKING,
    SPEAKING,
}

/**
 * 预置数字人资源映射。聆听、思考和说话的正式单段素材均随 APK 打包，
 * 并作为独立的视频源解码。
 */
object DigitalHumanCatalog {
    const val SPEAKING_USING_THINKING_FALLBACK = false

    fun rawResId(state: DigitalHumanState): Int = when (state) {
        DigitalHumanState.LISTENING -> R.raw.digital_human_listening
        DigitalHumanState.THINKING -> R.raw.digital_human_thinking
        DigitalHumanState.SPEAKING -> R.raw.digital_human_speaking
    }

    fun activeDecodedStates(): List<DigitalHumanState> =
        if (SPEAKING_USING_THINKING_FALLBACK) {
            listOf(DigitalHumanState.LISTENING, DigitalHumanState.THINKING)
        } else {
            DigitalHumanState.entries
        }
}

/** 根据真实业务音视频与回合状态决定数字人画面，不以动画进度驱动业务状态。 */
fun digitalHumanStateFor(
    voicePhase: VoicePhase,
    interviewPhase: String,
    interviewStatus: String,
): DigitalHumanState {
    if (interviewStatus == "ended" || interviewStatus == "paused" || interviewPhase == "deciding_follow_up") {
        return DigitalHumanState.THINKING
    }
    return when (voicePhase) {
        VoicePhase.PLAYING -> DigitalHumanState.SPEAKING
        VoicePhase.TTS_LOADING,
        VoicePhase.LOADING,
        VoicePhase.UPLOADING,
        VoicePhase.TRANSCRIBING,
        VoicePhase.SUBMITTING -> DigitalHumanState.THINKING
        VoicePhase.IDLE,
        VoicePhase.RECORDING,
        VoicePhase.LOCAL_READY,
        VoicePhase.REVIEW,
        VoicePhase.INTERRUPTED,
        VoicePhase.ERROR -> DigitalHumanState.LISTENING
    }
}
