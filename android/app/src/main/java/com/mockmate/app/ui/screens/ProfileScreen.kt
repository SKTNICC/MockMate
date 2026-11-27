package com.mockmate.app.ui.screens

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import com.mockmate.app.BuildConfig
import com.mockmate.app.ui.Account
import com.mockmate.app.ui.components.BrandMark
import com.mockmate.app.ui.components.ConsentDialog
import com.mockmate.app.ui.components.InfoCard
import com.mockmate.app.ui.components.KeyValueRow
import com.mockmate.app.ui.components.PorcelainButton
import com.mockmate.app.ui.components.PorcelainChoiceChip
import com.mockmate.app.ui.components.PorcelainDialog
import com.mockmate.app.ui.components.PorcelainTopBar
import com.mockmate.app.ui.components.SecondaryAction
import com.mockmate.app.ui.components.StatusChip
import com.mockmate.app.ui.theme.AppearanceMode

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun ProfileScreen(
    account: Account,
    appearance: AppearanceMode,
    onAppearanceChange: (AppearanceMode) -> Unit,
    onSignOut: () -> Unit,
    onError: (String) -> Unit,
    localVideoCount: Int = 0,
    localVideoBytes: Long = 0L,
    onOpenLocalVideos: () -> Unit = {},
) {
    var showPrivacy by rememberSaveable { mutableStateOf(false) }
    var confirmSignOut by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val readMicrophonePermission = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }
    val readCameraPermission = {
        ContextCompat.checkSelfPermission(context, Manifest.permission.CAMERA) ==
            PackageManager.PERMISSION_GRANTED
    }
    var microphoneAllowed by remember(context) { mutableStateOf(readMicrophonePermission()) }
    var cameraAllowed by remember(context) { mutableStateOf(readCameraPermission()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        microphoneAllowed = readMicrophonePermission()
        cameraAllowed = readCameraPermission()
    }

    Scaffold(topBar = { PorcelainTopBar(title = { Text("我的") }) }) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding).padding(horizontal = 16.dp),
            contentPadding = PaddingValues(top = 16.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item {
                InfoCard(title = "账号") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        BrandMark(Modifier.size(56.dp))
                        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("当前用户名", style = MaterialTheme.typography.labelMedium)
                            Text(account.username, style = MaterialTheme.typography.titleMedium)
                        }
                    }
                    Spacer(Modifier.height(12.dp))
                    SecondaryAction("退出登录", onClick = { confirmSignOut = true })
                }
            }
            item {
                InfoCard(title = "应用外观", subtitle = "为这台设备选择界面主题。") {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        AppearanceMode.entries.forEach { mode ->
                            PorcelainChoiceChip(
                                selected = appearance == mode,
                                onClick = { onAppearanceChange(mode) },
                                label = mode.label,
                            )
                        }
                    }
                }
            }
            item {
                InfoCard(
                    title = "隐私与权限",
                    subtitle = "麦克风用于语音与视频面试录音；前置摄像头仅用于视频面试本地合成。权限由 Android 系统管理。",
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        StatusChip(if (microphoneAllowed) "麦克风已允许" else "麦克风未允许")
                        StatusChip(if (cameraAllowed) "摄像头已允许" else "摄像头未允许")
                    }
                    Spacer(Modifier.height(10.dp))
                    SecondaryAction("打开系统权限设置", onClick = {
                        try {
                            context.startActivity(
                                Intent(
                                    Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                                    Uri.fromParts("package", context.packageName, null),
                                ),
                            )
                        } catch (_: ActivityNotFoundException) {
                            onError("无法打开系统应用设置，请从手机设置中进入面搭。")
                        }
                    })
                    Spacer(Modifier.height(8.dp))
                    SecondaryAction("数据与授权说明", onClick = { showPrivacy = true })
                }
            }
            item {
                InfoCard(
                    title = "本地录像",
                    subtitle = "仅当前账号可见；不上传服务端，不进入系统备份或换机迁移。",
                ) {
                    KeyValueRow("已保存题目", "$localVideoCount 段")
                    KeyValueRow("占用空间", formatVideoSizeMb(localVideoBytes))
                    Spacer(Modifier.height(8.dp))
                    SecondaryAction("管理本地录像", onClick = onOpenLocalVideos)
                }
            }
            item {
                InfoCard(title = "关于面搭") {
                    KeyValueRow("当前版本", BuildConfig.VERSION_NAME)
                }
            }
        }
    }

    if (showPrivacy) {
        DataAuthorizationDialog(onDismiss = { showPrivacy = false })
    }
    if (confirmSignOut) {
        ConsentDialog(
            title = "退出登录？",
            body = "重新登录同一账号后，可以继续查看你的材料、准备和面试记录。",
            confirmLabel = "确认退出",
            onConfirm = {
                confirmSignOut = false
                onSignOut()
            },
            onDismiss = { confirmSignOut = false },
        )
    }
}

@Composable
internal fun DataAuthorizationDialog(onDismiss: () -> Unit) {
    PorcelainDialog(
        onDismissRequest = onDismiss,
        title = { Text("数据与授权说明") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("账号、材料、面试计划和记录由面搭服务保存。草稿和待转写录音也可能暂存在设备上。")
                Text("你确认使用分析、生成或面试功能后，所需的材料文本或答案会发送给配置的模型服务。")
                Text("语音与视频面试使用麦克风录音；确认上传转写后录音发送给语音服务，核对并提交转写文本后才进入后续追问和评分。")
                Text("视频面试使用前置摄像头与本地预置数字人实时合成回看录像，仅保存在当前账号的本机私有目录，绝不上传服务端，也不对表情、视线或仪态评分；若手动导出到系统相册，导出副本将脱离账号隔离，应用内删除录像不会删除相册副本。")
            }
        },
        confirmButton = { PorcelainButton("我知道了", onClick = onDismiss) },
        dismissButton = {},
    )
}
