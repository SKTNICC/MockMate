package com.mockmate.app.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.mockmate.app.core.video.LocalVideoRecord
import com.mockmate.app.core.video.VideoRecordStatus
import com.mockmate.app.ui.AppState
import com.mockmate.app.ui.AppViewModel
import com.mockmate.app.ui.components.ConsentDialog
import com.mockmate.app.ui.components.EmptyHint
import com.mockmate.app.ui.components.InfoCard
import com.mockmate.app.ui.components.InsetPanel
import com.mockmate.app.ui.components.KeyValueRow
import com.mockmate.app.ui.components.PorcelainTopBar
import com.mockmate.app.ui.components.SecondaryAction
import com.mockmate.app.ui.components.StatusChip
import java.io.File

private sealed interface DeleteTarget {
    data class Question(val sessionId: String, val questionId: String, val position: Int) : DeleteTarget
    data class Session(val sessionId: String, val roleId: String) : DeleteTarget
    data object AccountAll : DeleteTarget
}

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun LocalVideoManagerScreen(vm: AppViewModel, state: AppState) {
    val videos = state.allLocalVideos
    val grouped = remember(videos) {
        videos.groupBy { it.sessionId }.entries.toList()
    }
    val playableCount = remember(videos) {
        videos.count {
            (it.status == VideoRecordStatus.COMPLETE || it.status == VideoRecordStatus.PARTIAL) &&
                File(it.filePath).let { f -> f.exists() && f.length() > 0L }
        }
    }
    var pendingDelete by remember { mutableStateOf<DeleteTarget?>(null) }

    Scaffold(
        topBar = {
            PorcelainTopBar(
                title = { Text("本地录像管理") },
                navigationIcon = { TextButton(onClick = { vm.back() }) { Text("返回") } },
                actions = { TextButton(onClick = { vm.refreshAccountVideos() }) { Text("刷新") } },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 12.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item {
                InfoCard(
                    title = "当前账号存储概览",
                    subtitle = state.account?.username ?: "",
                ) {
                    KeyValueRow("已保存题目录像", "$playableCount 段（共 ${videos.size} 条记录）")
                    KeyValueRow("占用空间", formatVideoSizeMb(state.localVideosTotalBytes))
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "所有录像仅存当前账号本机私有目录，不上传服务端，不进入 Android 云备份或换机迁移；切换账号后他人不可见。",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (videos.isNotEmpty()) {
                        Spacer(Modifier.height(10.dp))
                        SecondaryAction(
                            text = "清空当前账号全部本地录像",
                            onClick = { pendingDelete = DeleteTarget.AccountAll },
                        )
                    }
                }
            }

            if (grouped.isEmpty()) {
                item {
                    EmptyHint("当前账号暂无本地录像。")
                }
            } else {
                items(grouped, key = { it.key }) { (sessionId, items) ->
                    SessionVideoGroupCard(
                        sessionId = sessionId,
                        records = items.sortedBy { it.questionPosition },
                        onWatch = { qId -> vm.openVideoReplay(sessionId, qId) },
                        onDeleteQuestion = { rec ->
                            pendingDelete = DeleteTarget.Question(sessionId, rec.questionId, rec.questionPosition)
                        },
                        onDeleteSession = { roleId ->
                            pendingDelete = DeleteTarget.Session(sessionId, roleId)
                        },
                    )
                }
            }
        }
    }

    when (val target = pendingDelete) {
        is DeleteTarget.Question -> ConsentDialog(
            title = "删除第 ${target.position} 题本地录像？",
            body = "仅删除本机私有 MP4 文件；云端面试报告、文字转写和已导出到系统相册的副本不受影响。",
            confirmLabel = "确认删除",
            onConfirm = {
                pendingDelete = null
                vm.deleteQuestionVideo(target.sessionId, target.questionId)
            },
            onDismiss = { pendingDelete = null },
        )
        is DeleteTarget.Session -> ConsentDialog(
            title = "删除整场本地录像？",
            body = "将删除 ${target.roleId} 场次（${target.sessionId.take(8)}…）的所有本机 MP4 文件；云端报告和已导出相册副本不受影响。",
            confirmLabel = "确认删除",
            onConfirm = {
                pendingDelete = null
                vm.deleteSessionVideos(target.sessionId)
            },
            onDismiss = { pendingDelete = null },
        )
        DeleteTarget.AccountAll -> ConsentDialog(
            title = "清空当前账号全部本地录像？",
            body = "将永久删除当前账号在本机的所有面试录像与暂存片段；云端面试报告和已导出到系统相册的副本不受影响。",
            confirmLabel = "全部清空",
            onConfirm = {
                pendingDelete = null
                vm.clearAllAccountVideos()
            },
            onDismiss = { pendingDelete = null },
        )
        null -> Unit
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SessionVideoGroupCard(
    sessionId: String,
    records: List<LocalVideoRecord>,
    onWatch: (String) -> Unit,
    onDeleteQuestion: (LocalVideoRecord) -> Unit,
    onDeleteSession: (String) -> Unit,
) {
    val first = records.first()
    val totalBytes = remember(records) {
        records.sumOf {
            if (it.status == VideoRecordStatus.COMPLETE || it.status == VideoRecordStatus.PARTIAL) {
                File(it.filePath).takeIf { f -> f.exists() }?.length() ?: 0L
            } else 0L
        }
    }
    InfoCard(
        title = "${first.roleId} · ${first.level}",
        subtitle = "场次 ${sessionId.take(8)}… · ${records.size} 题 · ${formatVideoSizeMb(totalBytes)}",
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            records.forEach { rec ->
                val playable = (rec.status == VideoRecordStatus.COMPLETE || rec.status == VideoRecordStatus.PARTIAL) &&
                    File(rec.filePath).let { it.exists() && it.length() > 0L }
                InsetPanel(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            "第 ${rec.questionPosition} 题 · ${rec.promptPreview}",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            StatusChip(
                                when {
                                    rec.status == VideoRecordStatus.COMPLETE && playable -> "完整"
                                    rec.status == VideoRecordStatus.PARTIAL && playable -> "部分片段"
                                    else -> "不可用"
                                },
                                when {
                                    rec.status == VideoRecordStatus.COMPLETE && playable ->
                                        MaterialTheme.colorScheme.secondary
                                    rec.status == VideoRecordStatus.PARTIAL && playable ->
                                        MaterialTheme.colorScheme.error
                                    else -> MaterialTheme.colorScheme.tertiary
                                },
                            )
                            if (playable) {
                                StatusChip("${formatVideoDurationMmSs(rec.durationMs)} · ${formatVideoSizeMb(rec.byteLength)}")
                            }
                        }
                        rec.issueReason?.let { reason ->
                            Text(
                                reason,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            if (playable) {
                                TextButton(onClick = { onWatch(rec.questionId) }) { Text("回看与导出") }
                            }
                            TextButton(onClick = { onDeleteQuestion(rec) }) { Text("删除") }
                        }
                    }
                }
            }
            SecondaryAction(
                text = "删除整场本地录像",
                onClick = { onDeleteSession(first.roleId) },
            )
        }
    }
}
