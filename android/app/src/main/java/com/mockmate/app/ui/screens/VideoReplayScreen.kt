package com.mockmate.app.ui.screens

import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import com.mockmate.app.core.video.VideoAlbumExporter
import com.mockmate.app.core.video.VideoRecordStatus
import com.mockmate.app.ui.AppState
import com.mockmate.app.ui.AppViewModel
import com.mockmate.app.ui.components.ConsentDialog
import com.mockmate.app.ui.components.EmptyHint
import com.mockmate.app.ui.components.InfoCard
import com.mockmate.app.ui.components.KeyValueRow
import com.mockmate.app.ui.components.PorcelainTopBar
import com.mockmate.app.ui.components.PrimaryAction
import com.mockmate.app.ui.components.SecondaryAction
import com.mockmate.app.ui.components.StatusChip
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun VideoReplayScreen(
    vm: AppViewModel,
    state: AppState,
    sessionId: String,
    questionId: String,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val record = state.sessionVideoRecords[questionId]
        ?: state.allLocalVideos.firstOrNull { it.sessionId == sessionId && it.questionId == questionId }
    val videoFile = record?.let { rec -> File(rec.filePath).takeIf { it.exists() && it.length() > 0L } }
    val statusPlayable = record != null &&
        (record.status == VideoRecordStatus.COMPLETE || record.status == VideoRecordStatus.PARTIAL)

    var exporting by remember { mutableStateOf(false) }
    var showExportConfirm by rememberSaveable { mutableStateOf(false) }
    var showDeleteConfirm by rememberSaveable { mutableStateOf(false) }
    var pendingExportName by remember { mutableStateOf("MockMate_replay.mp4") }

    val safExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("video/mp4"),
    ) { targetUri ->
        val file = videoFile ?: return@rememberLauncherForActivityResult
        if (targetUri == null) return@rememberLauncherForActivityResult
        exporting = true
        scope.launch {
            val result = withContext(Dispatchers.IO) {
                VideoAlbumExporter.exportToDocumentUri(
                    context = context,
                    sourceFile = file,
                    targetUri = targetUri,
                    displayName = pendingExportName,
                )
            }
            exporting = false
            vm.notify(result.message, isError = !result.ok)
        }
    }

    Scaffold(
        topBar = {
            PorcelainTopBar(
                title = { Text(if (record != null) "第 ${record.questionPosition} 题回看" else "录像回看") },
                navigationIcon = { TextButton(onClick = { vm.back() }) { Text("返回") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (record == null || videoFile == null || !statusPlayable) {
                item {
                    EmptyHint(
                        "本地视频不可用（${record?.issueReason ?: "未录制、已删除或不在当前设备"}）",
                    )
                }
            } else {
                item {
                    val player = remember(videoFile.absolutePath) {
                        ExoPlayer.Builder(context).build().apply {
                            setMediaItem(MediaItem.fromUri(Uri.fromFile(videoFile)))
                            prepare()
                            playWhenReady = true
                        }
                    }
                    LifecycleEventEffect(Lifecycle.Event.ON_PAUSE) {
                        player.pause()
                    }
                    LifecycleEventEffect(Lifecycle.Event.ON_STOP) {
                        player.pause()
                    }
                    DisposableEffect(player) {
                        onDispose {
                            player.stop()
                            player.release()
                        }
                    }
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(420.dp)
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xFF0F172A)),
                        contentAlignment = Alignment.Center,
                    ) {
                        AndroidView(
                            modifier = Modifier.fillMaxHeight().aspectRatio(9f / 16f),
                            factory = { ctx ->
                                PlayerView(ctx).apply {
                                    this.player = player
                                    useController = true
                                }
                            },
                            update = { view ->
                                if (view.player !== player) {
                                    view.player = player
                                }
                            },
                        )
                    }
                }

                item {
                    InfoCard(
                        title = "第 ${record.questionPosition} 题 · ${record.roleId}",
                        subtitle = record.promptPreview,
                    ) {
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            StatusChip(
                                if (record.status == VideoRecordStatus.COMPLETE) "完整录像" else "部分片段",
                                if (record.status == VideoRecordStatus.COMPLETE) {
                                    MaterialTheme.colorScheme.secondary
                                } else {
                                    MaterialTheme.colorScheme.error
                                },
                            )
                            StatusChip("仅存本机", MaterialTheme.colorScheme.primary)
                        }
                        Spacer(Modifier.height(8.dp))
                        KeyValueRow("时长", formatVideoDurationMmSs(record.durationMs))
                        KeyValueRow("大小", formatVideoSizeMb(record.byteLength))
                        KeyValueRow("拼接分段", "${record.segmentCount} 段")
                        record.issueReason?.let { reason ->
                            Spacer(Modifier.height(6.dp))
                            Text(
                                "片段说明：$reason",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                            )
                        }
                        Spacer(Modifier.height(6.dp))
                        Text(
                            "本视频仅保存在当前账号应用私有目录，不会上传服务端，也不参与 AI 评分。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                item {
                    PrimaryAction(
                        text = if (exporting) "正在导出…" else "导出到系统相册",
                        enabled = !exporting,
                        onClick = { showExportConfirm = true },
                    )
                    Spacer(Modifier.height(8.dp))
                    SecondaryAction(
                        text = "删除本题录像",
                        enabled = !exporting,
                        onClick = { showDeleteConfirm = true },
                    )
                }
            }
        }
    }

    if (showExportConfirm && record != null && videoFile != null) {
        ConsentDialog(
            title = "导出录像到系统相册？",
            body = "导出后视频将以明文副本保存到系统相册（Movies/MockMate），脱离本应用账号隔离保护，其他具备相册权限的应用也可能访问。\n\n" +
                "注意：后续在本应用内删除录像或退出账号，不会删除已导出到系统相册的副本。",
            confirmLabel = "确认导出",
            onConfirm = {
                showExportConfirm = false
                val name = VideoAlbumExporter.buildExportDisplayName(
                    roleId = record.roleId,
                    questionPosition = record.questionPosition,
                )
                pendingExportName = name
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    exporting = true
                    scope.launch {
                        val result = withContext(Dispatchers.IO) {
                            VideoAlbumExporter.exportToSystemGallery(
                                context = context,
                                sourceFile = videoFile,
                                displayName = name,
                            )
                        }
                        exporting = false
                        vm.notify(result.message, isError = !result.ok)
                    }
                } else {
                    safExportLauncher.launch(name)
                }
            },
            onDismiss = { showExportConfirm = false },
        )
    }

    if (showDeleteConfirm) {
        ConsentDialog(
            title = "删除本题本地录像？",
            body = "仅删除本机应用私有目录中的 MP4 录像文件；云端面试报告、文字转写和已导出到系统相册的副本均不受影响。",
            confirmLabel = "确认删除",
            onConfirm = {
                showDeleteConfirm = false
                vm.deleteQuestionVideo(sessionId, questionId)
                vm.back()
            },
            onDismiss = { showDeleteConfirm = false },
        )
    }
}
