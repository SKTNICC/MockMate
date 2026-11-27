package com.mockmate.app.ui.screens

import android.Manifest
import android.content.pm.PackageManager
import android.graphics.SurfaceTexture
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.mockmate.app.core.audio.VoicePhase
import com.mockmate.app.core.network.InterviewDetailDto
import com.mockmate.app.core.network.InterviewTurnDto
import com.mockmate.app.core.video.SubtitleOverlayState
import com.mockmate.app.core.video.VideoRecordingCoordinator
import com.mockmate.app.core.video.digitalHumanStateFor
import com.mockmate.app.ui.AppState
import com.mockmate.app.ui.AppViewModel
import com.mockmate.app.ui.components.ConsentDialog

@Composable
internal fun VideoInterviewRoomScreen(
    vm: AppViewModel,
    state: AppState,
    sessionId: String,
    detail: InterviewDetailDto,
) {
    val controller = vm.videoStageController
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current

    var hasCameraPermission by remember(context) {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }
    var hasMicPermission by remember(context) {
        mutableStateOf(
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
                PackageManager.PERMISSION_GRANTED,
        )
    }

    val refreshPermissionsAndCamera: () -> Unit = {
        val cam = ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
        val mic = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        hasCameraPermission = cam
        hasMicPermission = mic
        if (cam) {
            controller?.bindCamera(lifecycleOwner) { avail, issue ->
                vm.updateVideoCameraStatus(avail, issue)
            }
        } else {
            controller?.unbindCamera()
            vm.updateVideoCameraStatus(false, null)
        }
    }

    val bothPermissionsLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { grants ->
        hasCameraPermission = grants[Manifest.permission.CAMERA] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED
        hasMicPermission = grants[Manifest.permission.RECORD_AUDIO] == true ||
            ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        refreshPermissionsAndCamera()
    }

    val micPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission(),
    ) { granted ->
        hasMicPermission = granted
        if (granted) vm.startVoiceRecording(sessionId) else vm.onVoicePermissionDenied()
    }

    val requestRecordOrRestart: (restartIfRecording: Boolean) -> Unit = { restart ->
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            if (restart && state.voicePhase == VoicePhase.RECORDING) {
                vm.restartVideoRecording(sessionId)
            } else {
                vm.startVoiceRecording(sessionId)
            }
        } else {
            micPermissionLauncher.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    DisposableEffect(sessionId, controller) {
        controller?.startStage()
        refreshPermissionsAndCamera()
        onDispose {
            vm.stopVoicePlayback()
            controller?.unbindCamera()
            controller?.stopStage()
        }
    }

    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        refreshPermissionsAndCamera()
    }
    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
        controller?.unbindCamera()
    }

    val turn = detail.current_turn
    val digitalHumanState = digitalHumanStateFor(state.voicePhase, detail.phase, detail.status)
    LaunchedEffect(digitalHumanState, controller) {
        controller?.setDigitalHumanState(digitalHumanState)
    }

    // 字幕纹理仅编码写入本地回看录像；实时预览画面不显示任何文字。
    val subtitleHeader = when {
        detail.status == "ended" -> "面试已收尾"
        detail.status == "paused" -> "面试已暂停"
        turn?.kind == "follow_up" -> "追问 · 第 ${turn.position} 题"
        turn != null -> "第 ${turn.position}/${detail.plan_summary.main_question_count} 题"
        else -> "面搭 AI 面试官"
    }
    val subtitleBadge = when {
        state.voicePhase == VoicePhase.PLAYING -> "播报中"
        state.voicePhase == VoicePhase.RECORDING -> "作答中 ${state.voiceRemainingSeconds}s"
        state.voicePhase == VoicePhase.TRANSCRIBING -> "转写中"
        state.voicePhase == VoicePhase.REVIEW -> "待提交"
        detail.phase == "deciding_follow_up" -> "思考中"
        detail.status == "ended" -> "已结束"
        else -> ""
    }
    val subtitleBody = when {
        turn != null -> turn.prompt
        detail.status == "ended" -> detail.closing_text ?: "本场面试已结束"
        detail.phase == "deciding_follow_up" -> "正在判断是否追问…"
        else -> detail.opening_text
    }
    LaunchedEffect(subtitleHeader, subtitleBody, subtitleBadge, controller) {
        controller?.setSubtitle(
            SubtitleOverlayState(
                header = subtitleHeader,
                body = subtitleBody,
                badge = subtitleBadge,
            ),
        )
    }

    val precheckPassed = detail.status != "active" || state.videoPrecheckPassedSessionId == sessionId
    var showSkip by rememberSaveable { mutableStateOf(false) }
    var showFinish by rememberSaveable { mutableStateOf(false) }

    LaunchedEffect(precheckPassed, detail.status, turn?.turn_id, state.voicePhase) {
        if (precheckPassed &&
            detail.status == "active" &&
            turn != null &&
            detail.phase == "awaiting_answer"
        ) {
            vm.ensureVoicePrompt(sessionId, turn.turn_id)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(Color(0xFF0A0F1A)),
    ) {
        // 1. 全屏视频舞台（数字人 + 左上角前置小窗，无实时字幕）
        FullScreenVideoStage(
            controller = controller,
            modifier = Modifier.fillMaxSize(),
        )

        // 顶部/底部柔和暗角遮罩，保证悬浮按钮在任何画面帧上清晰可见
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(140.dp)
                .align(Alignment.TopCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color(0x99050810), Color.Transparent),
                    ),
                ),
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(220.dp)
                .align(Alignment.BottomCenter)
                .background(
                    Brush.verticalGradient(
                        colors = listOf(Color.Transparent, Color(0xCC050810)),
                    ),
                ),
        )

        // 2. 顶部悬浮控制栏：返回 ｜ 题号与倒计时 ｜ 跳过 / 结束
        TopFloatingOverlayBar(
            modifier = Modifier
                .align(Alignment.TopCenter)
                .fillMaxWidth()
                .statusBarsPadding()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            detail = detail,
            turn = turn,
            voicePhase = state.voicePhase,
            remainingSeconds = state.voiceRemainingSeconds,
            onBack = { vm.back() },
            onSkip = { showSkip = true },
            onFinish = { showFinish = true },
        )

        // 3. 底部悬浮操作区：仅保留视频交互按钮（无题目文本/说明卡片）
        BottomFloatingControlDock(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 20.dp, vertical = 22.dp),
            vm = vm,
            state = state,
            sessionId = sessionId,
            detail = detail,
            turn = turn,
            precheckPassed = precheckPassed,
            hasCameraPermission = hasCameraPermission,
            hasMicPermission = hasMicPermission,
            onRequestPermissions = {
                bothPermissionsLauncher.launch(
                    arrayOf(
                        Manifest.permission.CAMERA,
                        Manifest.permission.RECORD_AUDIO,
                    ),
                )
            },
            onRecordOrRestart = requestRecordOrRestart,
        )
    }

    if (showSkip) {
        ConsentDialog(
            title = "跳过当前题？",
            body = "跳过后直接进入下一环节。",
            confirmLabel = "跳过",
            onConfirm = {
                showSkip = false
                vm.skipInterviewTurn(sessionId)
            },
            onDismiss = { showSkip = false },
        )
    }
    if (showFinish) {
        ConsentDialog(
            title = "结束本场面试？",
            body = "结束后将生成本场报告与录像。",
            confirmLabel = "结束",
            onConfirm = {
                showFinish = false
                vm.finishInterview(sessionId)
            },
            onDismiss = { showFinish = false },
        )
    }
}

@Composable
private fun FullScreenVideoStage(
    controller: VideoRecordingCoordinator?,
    modifier: Modifier = Modifier,
) {
    var attachedSurface by remember { mutableStateOf<Surface?>(null) }
    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            TextureView(ctx).apply {
                isOpaque = false
                surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                    override fun onSurfaceTextureAvailable(
                        st: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) {
                        attachedSurface?.release()
                        val s = Surface(st)
                        attachedSurface = s
                        controller?.attachPreviewSurface(s, width, height)
                    }

                    override fun onSurfaceTextureSizeChanged(
                        st: SurfaceTexture,
                        width: Int,
                        height: Int,
                    ) {
                        attachedSurface?.let { s ->
                            controller?.attachPreviewSurface(s, width, height)
                        }
                    }

                    override fun onSurfaceTextureDestroyed(st: SurfaceTexture): Boolean {
                        controller?.detachPreviewSurface()
                        attachedSurface?.release()
                        attachedSurface = null
                        return true
                    }

                    override fun onSurfaceTextureUpdated(st: SurfaceTexture) = Unit
                }
            }
        },
    )
}

@Composable
private fun TopFloatingOverlayBar(
    modifier: Modifier,
    detail: InterviewDetailDto,
    turn: InterviewTurnDto?,
    voicePhase: VoicePhase,
    remainingSeconds: Int,
    onBack: () -> Unit,
    onSkip: () -> Unit,
    onFinish: () -> Unit,
) {
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FloatingGlassPill(label = "返回", onClick = onBack)

        Row(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val badge = when {
                detail.status == "ended" -> "已结束"
                detail.status == "paused" -> "已暂停"
                turn?.kind == "follow_up" -> "追问 ${turn.position}/${detail.plan_summary.main_question_count}"
                turn != null -> "${turn.position}/${detail.plan_summary.main_question_count}"
                else -> "进行中"
            }
            Surface(
                shape = RoundedCornerShape(999.dp),
                color = Color(0x880F172A),
                border = BorderStroke(1.dp, Color(0x33FFFFFF)),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        text = badge,
                        color = Color.White,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                    if (voicePhase == VoicePhase.RECORDING) {
                        Box(
                            modifier = Modifier
                                .size(7.dp)
                                .clip(CircleShape)
                                .background(Color(0xFFEF4444)),
                        )
                        Text(
                            text = "${remainingSeconds}s",
                            color = Color(0xFFFCA5A5),
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                }
            }
        }

        if (detail.status != "ended") {
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                if (detail.allowed_actions.contains("skip")) {
                    FloatingGlassPill(label = "跳过", onClick = onSkip)
                }
                if (detail.allowed_actions.contains("finish")) {
                    FloatingGlassPill(label = "结束", onClick = onFinish)
                }
            }
        } else {
            Spacer(Modifier.size(48.dp, 1.dp))
        }
    }
}

@Composable
private fun BottomFloatingControlDock(
    modifier: Modifier,
    vm: AppViewModel,
    state: AppState,
    sessionId: String,
    detail: InterviewDetailDto,
    turn: InterviewTurnDto?,
    precheckPassed: Boolean,
    hasCameraPermission: Boolean,
    hasMicPermission: Boolean,
    onRequestPermissions: () -> Unit,
    onRecordOrRestart: (Boolean) -> Unit,
) {
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        when {
            !precheckPassed -> {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!hasCameraPermission || !hasMicPermission) {
                        FloatingGlassPill(
                            label = "授权权限",
                            onClick = onRequestPermissions,
                        )
                    }
                    Button(
                        onClick = { vm.markVideoPrecheckPassed(sessionId) },
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF2563EB),
                            contentColor = Color.White,
                        ),
                    ) {
                        Text("开始面试", modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    }
                }
            }

            detail.status == "paused" -> {
                Button(
                    onClick = { vm.resumeInterview(sessionId) },
                    shape = RoundedCornerShape(999.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFF2563EB),
                        contentColor = Color.White,
                    ),
                ) {
                    Text("继续面试", modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                }
            }

            detail.status == "ended" -> {
                when (detail.report_state) {
                    "ready" -> Button(
                        onClick = { vm.openInterviewReport(sessionId) },
                        shape = RoundedCornerShape(999.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = Color(0xFF16A34A),
                            contentColor = Color.White,
                        ),
                    ) {
                        Text("查看报告", modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp))
                    }
                    "pending" -> FloatingGlassPill(
                        label = "刷新报告",
                        onClick = { vm.loadInterview(sessionId) },
                    )
                    "failed" -> Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        detail.report_job?.let { job ->
                            if (detail.allowed_actions.contains("retry_report")) {
                                FloatingGlassPill(
                                    label = "重试报告",
                                    onClick = { vm.retryInterviewJob(sessionId, job.id, job.attempt) },
                                )
                            }
                        }
                        if (detail.allowed_actions.contains("create_basic_report")) {
                            FloatingGlassPill(
                                label = "基础报告",
                                onClick = { vm.createBasicInterviewReport(sessionId) },
                            )
                        }
                    }
                    else -> FloatingGlassPill(
                        label = "返回",
                        onClick = { vm.back() },
                    )
                }
            }

            detail.phase == "deciding_follow_up" -> {
                val job = detail.follow_up_job
                val hasFollowUpError =
                    detail.allowed_actions.contains("retry_follow_up") ||
                        detail.allowed_actions.contains("continue_without_follow_up")
                if (hasFollowUpError && job != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                        if (detail.allowed_actions.contains("retry_follow_up")) {
                            FloatingGlassPill(
                                label = "重试",
                                onClick = { vm.retryInterviewJob(sessionId, job.id, job.attempt) },
                            )
                        }
                        if (detail.allowed_actions.contains("continue_without_follow_up")) {
                            FloatingGlassPill(
                                label = "继续",
                                onClick = { vm.continueWithoutFollowUp(sessionId) },
                            )
                        }
                    }
                } else {
                    CompactStatusBadge("思考中…")
                    LoadingStageOrb()
                }
            }

            else -> {
                val phase = state.voicePhase
                val shortStatus = when (phase) {
                    VoicePhase.TTS_LOADING -> "准备题目…"
                    VoicePhase.PLAYING -> "提问中"
                    VoicePhase.RECORDING -> "录音中"
                    VoicePhase.LOCAL_READY -> "待上传"
                    VoicePhase.UPLOADING -> "上传中…"
                    VoicePhase.TRANSCRIBING -> "转写中…"
                    VoicePhase.REVIEW -> "可提交"
                    VoicePhase.SUBMITTING -> "提交中…"
                    VoicePhase.INTERRUPTED -> "已中断"
                    VoicePhase.ERROR -> "请重试"
                    VoicePhase.LOADING -> "处理中…"
                    VoicePhase.IDLE -> null
                }
                if (shortStatus != null) {
                    CompactStatusBadge(shortStatus)
                }

                val remainingReplays = vm.remainingVideoPromptReplays(turn?.turn_id)
                val awaiting = turn != null && detail.phase == "awaiting_answer"
                val replayEnabled = awaiting && (
                    phase == VoicePhase.PLAYING ||
                        (remainingReplays > 0 && phase in setOf(
                            VoicePhase.IDLE,
                            VoicePhase.REVIEW,
                            VoicePhase.LOCAL_READY,
                            VoicePhase.INTERRUPTED,
                            VoicePhase.ERROR,
                        ))
                    )
                val rerecordEnabled = awaiting && phase in setOf(
                    VoicePhase.RECORDING,
                    VoicePhase.REVIEW,
                    VoicePhase.LOCAL_READY,
                    VoicePhase.INTERRUPTED,
                    VoicePhase.ERROR,
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    // 1. 重播题目（最多 2 次）/ 停止播放
                    CircularStageAction(
                        size = 62.dp,
                        label = if (phase == VoicePhase.PLAYING) "停止" else "重播",
                        subLabel = if (phase == VoicePhase.PLAYING) null else "$remainingReplays/2",
                        containerColor = if (phase == VoicePhase.PLAYING) Color(0xAA1E3A8A) else Color(0x880F172A),
                        enabled = replayEnabled,
                        onClick = {
                            if (phase == VoicePhase.PLAYING) {
                                vm.stopVoicePlayback()
                            } else if (turn != null) {
                                vm.replayVideoPrompt(sessionId, turn.turn_id)
                            }
                        },
                    )

                    // 2. 主动作圆钮：录音 / 停止 / 上传 / 提交 / 处理中
                    when (phase) {
                        VoicePhase.TTS_LOADING,
                        VoicePhase.LOADING,
                        VoicePhase.UPLOADING,
                        VoicePhase.TRANSCRIBING,
                        VoicePhase.SUBMITTING -> LoadingStageOrb()

                        VoicePhase.RECORDING -> CircularStageAction(
                            size = 78.dp,
                            label = "停止",
                            subLabel = null,
                            containerColor = Color(0xFFDC2626),
                            enabled = true,
                            onClick = { vm.stopVoiceRecording(sessionId) },
                        )

                        VoicePhase.REVIEW -> CircularStageAction(
                            size = 78.dp,
                            label = "提交",
                            subLabel = null,
                            containerColor = Color(0xFF16A34A),
                            enabled = awaiting && state.voiceReviewText.isNotBlank(),
                            onClick = { vm.submitVoiceReview(sessionId) },
                        )

                        VoicePhase.LOCAL_READY, VoicePhase.INTERRUPTED -> CircularStageAction(
                            size = 78.dp,
                            label = "上传",
                            subLabel = null,
                            containerColor = Color(0xFF2563EB),
                            enabled = awaiting,
                            onClick = {
                                if (state.voiceTake != null) {
                                    vm.uploadVoiceTake(sessionId)
                                } else {
                                    vm.transcribeExisting(sessionId)
                                }
                            },
                        )

                        VoicePhase.ERROR -> {
                            val (label, action) = when {
                                state.voiceConflict -> "同步" to { vm.useServerVoiceDraft(sessionId) }
                                state.voiceTake != null -> "重传" to { vm.uploadVoiceTake(sessionId) }
                                state.voiceDraft?.active_audio != null -> "重试" to {
                                    if (state.voiceDraft.asr_job?.retryable == true) {
                                        vm.retryVoiceTranscription(sessionId)
                                    } else {
                                        vm.transcribeExisting(sessionId)
                                    }
                                }
                                else -> "录音" to { onRecordOrRestart(false) }
                            }
                            CircularStageAction(
                                size = 78.dp,
                                label = label,
                                subLabel = null,
                                containerColor = Color(0xFFD97706),
                                enabled = awaiting,
                                onClick = action,
                            )
                        }

                        VoicePhase.IDLE, VoicePhase.PLAYING -> CircularStageAction(
                            size = 78.dp,
                            label = "录音",
                            subLabel = null,
                            containerColor = Color(0xFF2563EB),
                            enabled = awaiting && phase == VoicePhase.IDLE,
                            onClick = { onRecordOrRestart(false) },
                        )
                    }

                    // 3. 重新录制
                    CircularStageAction(
                        size = 62.dp,
                        label = "重录",
                        subLabel = null,
                        containerColor = Color(0x880F172A),
                        enabled = rerecordEnabled,
                        onClick = { onRecordOrRestart(true) },
                    )
                }
            }
        }
    }
}

@Composable
private fun FloatingGlassPill(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = Color(0x880F172A),
        border = BorderStroke(1.dp, Color(0x33FFFFFF)),
        modifier = Modifier.clip(RoundedCornerShape(999.dp)).clickable(onClick = onClick),
    ) {
        Text(
            text = label,
            color = Color.White,
            style = MaterialTheme.typography.labelLarge,
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp),
        )
    }
}

@Composable
private fun CompactStatusBadge(text: String) {
    Surface(
        shape = RoundedCornerShape(999.dp),
        color = Color(0x770F172A),
        border = BorderStroke(1.dp, Color(0x28FFFFFF)),
    ) {
        Text(
            text = text,
            color = Color(0xFFE2E8F0),
            style = MaterialTheme.typography.labelMedium,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp),
        )
    }
}

@Composable
private fun LoadingStageOrb() {
    Surface(
        modifier = Modifier.size(78.dp),
        shape = CircleShape,
        color = Color(0x990F172A),
        border = BorderStroke(1.5.dp, Color(0x44FFFFFF)),
    ) {
        Box(contentAlignment = Alignment.Center) {
            CircularProgressIndicator(
                modifier = Modifier.size(28.dp),
                color = Color.White,
                strokeWidth = 3.dp,
            )
        }
    }
}

@Composable
private fun CircularStageAction(
    size: Dp,
    label: String,
    subLabel: String?,
    containerColor: Color,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Surface(
        modifier = Modifier
            .size(size)
            .alpha(if (enabled) 1f else 0.38f)
            .clip(CircleShape)
            .clickable(enabled = enabled, onClick = onClick),
        shape = CircleShape,
        color = containerColor,
        border = BorderStroke(1.5.dp, Color(0x55FFFFFF)),
    ) {
        Column(
            modifier = Modifier.fillMaxSize(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = label,
                color = Color.White,
                fontSize = if (size >= 74.dp) 16.sp else 14.sp,
                fontWeight = FontWeight.SemiBold,
            )
            if (subLabel != null) {
                Text(
                    text = subLabel,
                    color = Color(0xFFCBD5E1),
                    fontSize = 10.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
        }
    }
}
