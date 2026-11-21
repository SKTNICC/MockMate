package com.mockmate.app.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalAccessibilityManager
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import com.mockmate.app.core.network.JobDto
import com.mockmate.app.data.M1Repository
import com.mockmate.app.ui.ErrorDiagnosticsMapper
import com.mockmate.app.ui.FriendlyErrorInfo
import com.mockmate.app.ui.OngoingStatus
import com.mockmate.app.ui.UiMessage
import com.mockmate.app.ui.theme.LocalPorcelainColors
import kotlinx.coroutines.delay

@Composable
fun InfoCard(
    title: String,
    subtitle: String? = null,
    modifier: Modifier = Modifier,
    accentColor: Color? = null,
    headerTrailing: (@Composable () -> Unit)? = null,
    content: @Composable () -> Unit,
) {
    Box(
        modifier.fillMaxWidth().porcelain(
            radius = 18.dp,
            edge = accentColor?.copy(alpha = 0.36f) ?: Color.Unspecified,
        ),
    ) {
        Column(Modifier.padding(16.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                )
                headerTrailing?.invoke()
            }
            if (!subtitle.isNullOrBlank()) {
                Spacer(Modifier.height(5.dp))
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

/**
 * 准备与面试四步流程向导条：让用户清晰感知当前处于哪一步、还差什么条件解锁下一步。
 * 步骤：1=准备材料，2=匹配分析，3=生成计划，4=模拟面试
 */
@Composable
fun PreparationStepHeader(
    currentStep: Int,
    materialsReady: Boolean,
    matchReady: Boolean,
    planConfirmed: Boolean,
    modifier: Modifier = Modifier,
    onSelectStep: ((Int) -> Unit)? = null,
) {
    val steps = listOf(
        Triple(1, "准备材料", materialsReady),
        Triple(2, "匹配分析", matchReady),
        Triple(3, "面试计划", planConfirmed),
        Triple(4, "模拟面试", false),
    )
    val scheme = MaterialTheme.colorScheme
    InsetPanel(modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(5.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            steps.forEach { (stepNum, label, completed) ->
                val isCurrent = currentStep == stepNum
                val clickable = onSelectStep != null && !isCurrent && (stepNum == 1 ||
                    (stepNum == 2 && materialsReady) ||
                    (stepNum == 3 && materialsReady))
                val badgeBg = when {
                    isCurrent -> MaterialTheme.colorScheme.primary
                    completed -> MaterialTheme.colorScheme.secondaryContainer
                    else -> MaterialTheme.colorScheme.surface
                }
                val badgeFg = when {
                    isCurrent -> MaterialTheme.colorScheme.onPrimary
                    completed -> MaterialTheme.colorScheme.onSecondaryContainer
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val textColor = when {
                    isCurrent -> MaterialTheme.colorScheme.onPrimaryContainer
                    completed -> MaterialTheme.colorScheme.onSurface
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                }
                val currentSlot = if (isCurrent) {
                    Modifier.porcelain(
                        radius = 9.dp,
                        inset = true,
                        insetTint = scheme.primaryContainer,
                        edge = scheme.primary.copy(alpha = 0.38f),
                    )
                } else {
                    Modifier
                }
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterVertically),
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 58.dp)
                        .then(currentSlot)
                        .clip(RoundedCornerShape(9.dp))
                        .then(
                            if (clickable) Modifier.clickable { onSelectStep?.invoke(stepNum) }
                            else Modifier
                        )
                        .padding(horizontal = 2.dp, vertical = 2.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .sizeIn(minWidth = 24.dp, minHeight = 24.dp)
                            .background(badgeBg, CircleShape)
                            .border(1.dp, LocalPorcelainColors.current.highlight, CircleShape)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = if (completed && !isCurrent) "✓" else stepNum.toString(),
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.Bold,
                            color = badgeFg,
                        )
                    }
                    Text(
                        text = label,
                        style = MaterialTheme.typography.labelSmall,
                        textAlign = TextAlign.Center,
                        fontWeight = if (isCurrent) FontWeight.Bold else FontWeight.Normal,
                        color = textColor,
                    )
                }
            }
        }
    }
}

@Composable
fun KeyValueRow(label: String, value: String) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 5.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Text(
            label,
            modifier = Modifier.weight(0.32f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            value,
            modifier = Modifier.weight(0.68f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurface,
        )
    }
}

@Composable
fun StatusChip(text: String, color: Color = MaterialTheme.colorScheme.primary) {
    val colors = MaterialTheme.colorScheme
    val textColor = if (color == colors.primary) colors.onPrimaryContainer else color
    Surface(
        shape = RoundedCornerShape(50),
        color = color.copy(alpha = 0.14f),
        border = BorderStroke(0.5.dp, color.copy(alpha = 0.35f)),
    ) {
        Text(
            text,
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp),
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.Medium,
            color = textColor,
        )
    }
}

/**
 * 双层报错的「第二层：开发者诊断面板」。
 * 展示错误码、HTTP状态、任务上下文、原始消息及此前被丢弃的 details 列表，并支持一键复制。
 */
@Composable
fun DeveloperDiagnosticPanel(
    info: FriendlyErrorInfo,
    modifier: Modifier = Modifier,
    defaultExpanded: Boolean = false,
) {
    var expanded by rememberSaveable(info.code, info.rawServerMessage) { mutableStateOf(defaultExpanded) }
    var copied by remember { mutableStateOf(false) }
    val clipboard = LocalClipboardManager.current

    Column(modifier = modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            TextButton(
                onClick = { expanded = !expanded },
                contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 2.dp),
            ) {
                Text(
                    text = if (expanded) "收起开发者诊断 ▴" else "</> 开发者诊断详情 ▾",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (expanded) {
                TextButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(info.formatDiagnosticText()))
                        copied = true
                    },
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 8.dp, vertical = 2.dp),
                ) {
                    Text(
                        text = if (copied) "✓ 已复制诊断信息" else "复制诊断信息",
                        style = MaterialTheme.typography.labelSmall,
                    )
                }
            }
        }
        if (expanded) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.background,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
            ) {
                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "🔧 开发者诊断详情 (Debug Info)",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                    )
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    DiagnosticRow(
                        label = "ErrorCode",
                        value = buildString {
                            append(info.code ?: "NONE")
                            info.httpStatus?.let { append(" (HTTP $it)") }
                            append(" · retryable=${info.retryable}")
                        },
                        highlight = true,
                    )
                    if (!info.diagnosticContext.isNullOrBlank()) {
                        DiagnosticRow(label = "Context", value = info.diagnosticContext)
                    }
                    if (info.rawServerMessage.isNotBlank()) {
                        DiagnosticRow(label = "RawMsg", value = info.rawServerMessage)
                    }
                    if (info.details.isNotEmpty()) {
                        Text(
                            text = "Details (${info.details.size}):",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        info.details.forEachIndexed { idx, detail ->
                            Surface(
                                shape = RoundedCornerShape(6.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant,
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Text(
                                    text = "[${idx + 1}] $detail",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                )
                            }
                        }
                    } else {
                        DiagnosticRow(label = "Details", value = "[] (无附加字段)")
                    }
                }
            }
        }
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String, highlight: Boolean = false) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
        Text(
            text = "$label: ",
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.width(74.dp),
        )
        Text(
            text = value,
            style = MaterialTheme.typography.labelSmall,
            fontFamily = FontFamily.Monospace,
            fontWeight = if (highlight) FontWeight.SemiBold else FontWeight.Normal,
            color = if (highlight) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface,
        )
    }
}

/**
 * 持续性后台任务状态条：显示在原底部 Toast 位置，只弹出一次并持续到任务结束，
 * 不自动超时消失，避免轮询期间反复弹出。
 */
@Composable
internal fun OngoingStatusBanner(
    status: OngoingStatus,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)

    Surface(
        modifier = modifier
            .padding(horizontal = 4.dp)
            .widthIn(max = 420.dp)
            .shadow(4.dp, shape)
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = shape,
        color = colors.inverseSurface,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            CircularProgressIndicator(
                modifier = Modifier.size(16.dp),
                strokeWidth = 2.dp,
                color = colors.inversePrimary,
            )
            Text(
                text = status.text,
                style = MaterialTheme.typography.bodyMedium,
                color = colors.inverseOnSurface,
            )
        }
    }
}

@Composable
internal fun MessageToast(message: UiMessage, onTimeout: () -> Unit, modifier: Modifier = Modifier) {
    val accessibilityManager = LocalAccessibilityManager.current
    var showDevDetails by remember(message) { mutableStateOf(false) }

    LaunchedEffect(message, accessibilityManager, showDevDetails) {
        // 如果开发者展开了诊断详情，延长停留时间以便查看和复制
        val duration = when {
            showDevDetails -> 30_000L
            message.isError -> 8_000L
            else -> 4_000L
        }
        delay(
            accessibilityManager?.calculateRecommendedTimeoutMillis(
                originalTimeoutMillis = duration,
                containsText = true,
            ) ?: duration,
        )
        onTimeout()
    }

    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)

    if (!message.isError) {
        Surface(
            modifier = modifier
                .padding(horizontal = 4.dp)
                .widthIn(max = 420.dp)
                .shadow(4.dp, shape)
                .semantics { liveRegion = LiveRegionMode.Polite },
            shape = shape,
            color = colors.inverseSurface,
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 11.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = "✓",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold,
                    color = colors.inversePrimary,
                )
                Text(
                    text = message.code?.let { "${message.text}（$it）" } ?: message.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.inverseOnSurface,
                )
            }
        }
        return
    }

    val friendly = remember(message) { ErrorDiagnosticsMapper.fromMessage(message) }
    val rawFormatted = message.code?.let { "${message.text}（$it）" } ?: message.text

    Surface(
        modifier = modifier
            .widthIn(max = 440.dp)
            .fillMaxWidth()
            .shadow(6.dp, shape)
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = shape,
        color = colors.surface,
        border = BorderStroke(1.5.dp, colors.error),
    ) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = "⚠️ ${friendly.userTitle}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = colors.error,
                    modifier = Modifier.weight(1f),
                )
                TextButton(
                    onClick = onTimeout,
                    contentPadding = androidx.compose.foundation.layout.PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                ) {
                    Text("关闭", style = MaterialTheme.typography.labelSmall)
                }
            }
            Text(
                text = if (friendly.userExplanation != message.text) friendly.userExplanation else rawFormatted,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurface,
                maxLines = 2,
            )
            if (friendly.userExplanation != message.text) {
                Text(
                    text = rawFormatted,
                    style = MaterialTheme.typography.labelSmall,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

@Composable
fun ConsentDialog(
    title: String,
    body: String,
    confirmLabel: String = "同意并继续",
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    PorcelainDialog(
        onDismissRequest = onDismiss,
        title = { Text(title, fontWeight = FontWeight.SemiBold) },
        text = { Text(body, style = MaterialTheme.typography.bodyMedium) },
        confirmButton = { PorcelainButton(confirmLabel, onClick = onConfirm) },
        dismissButton = { TextButton(onClick = onDismiss) { Text("取消") } },
    )
}

@Composable
fun PrimaryAction(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    PorcelainButton(text, onClick, modifier.fillMaxWidth(), enabled)
}

@Composable
fun SecondaryAction(
    text: String,
    onClick: () -> Unit,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
) {
    PorcelainButton(text, onClick, modifier.fillMaxWidth(), enabled, primary = false)
}

@Composable
internal fun PorcelainButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    primary: Boolean = true,
) {
    val decoration = if (enabled) modifier.porcelain(13.dp, depth = if (primary) 3.5.dp else 2.4.dp, blue = primary) else modifier
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = decoration.heightIn(min = 48.dp),
        shape = RoundedCornerShape(13.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = Color.Transparent,
            contentColor = if (primary) Color.White else MaterialTheme.colorScheme.onSurface,
            disabledContainerColor = MaterialTheme.colorScheme.surfaceContainerHighest,
            disabledContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        ),
    ) {
        Text(text, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

object JobRecoveryPolicy {
    fun retryButtonText(job: JobDto): String = when (job.kind) {
        "parse" -> "重试 AI 解析"
        "match" -> "重试匹配分析（会再次调用模型）"
        "plan" -> "重试生成计划（会再次调用模型）"
        else -> "明确重试该任务（可能产生新的模型调用）"
    }
}

@Composable
fun JobRecoveryActions(
    job: JobDto?,
    onQuery: () -> Unit,
    onRetry: () -> Unit,
) {
    if (job == null || job.state == "succeeded") return
    val isRunning = job.state == "queued" || job.state == "running"
    val isError = job.state == "failed" || job.state == "interrupted"
    val accent = when {
        isRunning -> MaterialTheme.colorScheme.primary
        isError -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.tertiary
    }
    val friendly = remember(job) { ErrorDiagnosticsMapper.fromJob(job) }

    InfoCard(
        title = "任务状态：${M1Repository.stateLabel(job.state)}",
        subtitle = when {
            isRunning -> "任务正在后台执行，离开页面不会丢失进度"
            job.state == "superseded" -> "当前设置或材料已更新，旧任务自动作废"
            else -> friendly.userTitle
        },
        accentColor = accent,
    ) {
        if (isRunning) {
            LoadingRow("正在等待服务端完成处理…")
            Spacer(Modifier.height(8.dp))
        } else if (isError) {
            Text(
                text = friendly.userExplanation,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurface,
            )
            friendly.suggestion?.let { suggestion ->
                Spacer(Modifier.height(4.dp))
                Text(
                    text = "💡 $suggestion",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
            Spacer(Modifier.height(4.dp))
        }
        job.error?.let {
            val safeCode = ErrorDiagnosticsMapper.sanitizeErrorCode(it.code) ?: "INTERNAL_ERROR"
            Text(
                "${friendly.rawServerMessage}（$safeCode）",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(Modifier.height(8.dp))
        SecondaryAction(text = "只读查询最新状态", onClick = onQuery)
        if (job.retryable) {
            Spacer(Modifier.height(6.dp))
            PrimaryAction(
                text = JobRecoveryPolicy.retryButtonText(job),
                onClick = onRetry,
            )
        }
        if (!isRunning) {
            Spacer(Modifier.height(4.dp))
            DeveloperDiagnosticPanel(info = friendly)
        }
    }
}

@Composable
fun LoadingRow(label: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.Center) {
        CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp)
        Spacer(Modifier.width(10.dp))
        Text(label, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
fun EmptyHint(text: String) {
    Box(Modifier.fillMaxWidth().padding(vertical = 6.dp).porcelain(18.dp)) {
        Text(
            text,
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 24.dp),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}
