package com.mockmate.app.ui

import android.content.Context
import android.view.ViewTreeObserver
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.mockmate.app.core.video.VideoRecordStatus
import com.mockmate.app.ui.components.BrandMark
import com.mockmate.app.ui.components.LoadingRow
import com.mockmate.app.ui.components.MessageToast
import com.mockmate.app.ui.components.OngoingStatusBanner
import com.mockmate.app.ui.components.PorcelainBottomBar
import com.mockmate.app.ui.components.porcelain
import com.mockmate.app.ui.screens.AuthScreen
import com.mockmate.app.ui.screens.EditorScreen
import com.mockmate.app.ui.screens.InterviewHistoryScreen
import com.mockmate.app.ui.screens.InterviewReportScreen
import com.mockmate.app.ui.screens.InterviewRoomScreen
import com.mockmate.app.ui.screens.LibraryScreen
import com.mockmate.app.ui.screens.LocalVideoManagerScreen
import com.mockmate.app.ui.screens.MatchScreen
import com.mockmate.app.ui.screens.PlanHubScreen
import com.mockmate.app.ui.screens.PlanListScreen
import com.mockmate.app.ui.screens.PreparationListScreen
import com.mockmate.app.ui.screens.ProfileScreen
import com.mockmate.app.ui.screens.ReviewScreen
import com.mockmate.app.ui.screens.SetupScreen
import com.mockmate.app.ui.screens.TemplatesScreen
import com.mockmate.app.ui.screens.VideoReplayScreen
import com.mockmate.app.ui.theme.AppearanceMode
import com.mockmate.app.ui.theme.MockMateTheme

@Composable
fun AppRoot(
    vm: AppViewModel,
    onThemeApplied: ((dark: Boolean, background: Int) -> Unit)? = null,
) {
    val context = LocalContext.current.applicationContext
    val preferences = remember(context) { context.getSharedPreferences("mockmate_appearance", Context.MODE_PRIVATE) }
    var appearance by remember(preferences) {
        val stored = preferences.getString("mode", null)
        mutableStateOf(AppearanceMode.entries.firstOrNull { it.name == stored } ?: AppearanceMode.System)
    }
    val dark = when (appearance) {
        AppearanceMode.System -> isSystemInDarkTheme()
        AppearanceMode.Light -> false
        AppearanceMode.Dark -> true
    }

    MockMateTheme(darkTheme = dark) {
        val background = MaterialTheme.colorScheme.background.toArgb()
        SideEffect { onThemeApplied?.invoke(dark, background) }
        AppContent(vm, appearance) { mode ->
            appearance = mode
            preferences.edit().putString("mode", mode.name).apply()
        }
    }
}

@Composable
private fun AppContent(
    vm: AppViewModel,
    appearance: AppearanceMode,
    onAppearanceChange: (AppearanceMode) -> Unit,
) {
    val state by vm.state
    val top = state.stack.last()
    val keyboardVisible = keyboardVisible()
    val inFullScreenVideo = top is Screen.InterviewRoom && state.interviewDetail?.mode == "video"
    val selectedTab = top.mainTab?.takeUnless { state.booting || keyboardVisible || inFullScreenVideo }
    BackHandler(enabled = state.stack.size > 1) { vm.back() }

    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Box(Modifier.fillMaxSize()) {
            Scaffold(
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
                bottomBar = {
                    if (selectedTab != null) {
                        PorcelainBottomBar(selectedTab, enabled = !state.loading, onSelect = vm::selectMainTab)
                    }
                },
            ) { padding ->
                Box(Modifier.fillMaxSize().padding(padding).consumeWindowInsets(padding)) {
                    when (top) {
                        is Screen.Auth -> AuthScreen(vm, state)
                        is Screen.PreparationList -> PreparationListScreen(vm, state)
                        is Screen.Setup -> SetupScreen(vm, state, top.preparationId)
                        is Screen.Library -> LibraryScreen(vm, state, top.kind, top.preparationId)
                        is Screen.Editor -> EditorScreen(vm, state, top.kind, top.materialId, top.preparationId)
                        is Screen.Review -> ReviewScreen(vm, state, top.materialId, top.preparationId)
                        is Screen.Templates -> TemplatesScreen(vm, state, top.preparationId)
                        is Screen.Match -> MatchScreen(vm, state, top.preparationId)
                        Screen.PlanList -> PlanListScreen(vm, state)
                        is Screen.PlanHub -> PlanHubScreen(vm, state, top.preparationId)
                        is Screen.InterviewHistory -> InterviewHistoryScreen(vm, state)
                        Screen.Profile -> state.account?.let { account ->
                            LaunchedEffect(account.id) {
                                vm.refreshAccountVideos()
                            }
                            val playableCount = remember(state.allLocalVideos) {
                                state.allLocalVideos.count {
                                    it.status == VideoRecordStatus.COMPLETE || it.status == VideoRecordStatus.PARTIAL
                                }
                            }
                            ProfileScreen(
                                account = account,
                                appearance = appearance,
                                onAppearanceChange = onAppearanceChange,
                                onSignOut = vm::logout,
                                onError = { vm.notify(it) },
                                localVideoCount = playableCount,
                                localVideoBytes = state.localVideosTotalBytes,
                                onOpenLocalVideos = vm::openLocalVideoManager,
                            )
                        }
                        is Screen.InterviewRoom -> InterviewRoomScreen(vm, state, top.sessionId)
                        is Screen.InterviewReport -> InterviewReportScreen(vm, state, top.sessionId)
                        is Screen.VideoReplay -> VideoReplayScreen(vm, state, top.sessionId, top.questionId)
                        Screen.LocalVideoManager -> LocalVideoManagerScreen(vm, state)
                    }
                    if (state.message != null || state.ongoingStatus != null) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .safeDrawingPadding()
                                .padding(horizontal = 16.dp, vertical = 16.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            state.message?.let { message ->
                                MessageToast(
                                    message = message,
                                    onTimeout = { vm.dismissMessage(message) },
                                )
                            }
                            state.ongoingStatus?.let { status ->
                                OngoingStatusBanner(status = status)
                            }
                        }
                    }
                }
            }
            if (state.booting) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                    Column(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        BrandMark(Modifier.size(92.dp))
                        CircularProgressIndicator(modifier = Modifier.padding(top = 20.dp).size(28.dp))
                        Text("正在恢复会话…", modifier = Modifier.padding(top = 12.dp))
                    }
                }
            }
            if (state.loading) {
                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.scrim.copy(alpha = 0.35f),
                ) {
                    Column(
                        Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally,
                    ) {
                        Box(Modifier.porcelain(18.dp).padding(20.dp)) {
                            LoadingRow(state.busyLabel ?: "处理中…")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun keyboardVisible(): Boolean {
    val view = LocalView.current
    var windowImeVisible by remember(view) { mutableStateOf(false) }
    DisposableEffect(view) {
        // 部分设备在 adjustResize 时只将键盘状态保留在根窗口。
        val listener = ViewTreeObserver.OnGlobalLayoutListener {
            windowImeVisible = ViewCompat.getRootWindowInsets(view)?.isVisible(WindowInsetsCompat.Type.ime()) == true
        }
        val observer = view.viewTreeObserver
        observer.addOnGlobalLayoutListener(listener)
        listener.onGlobalLayout()
        onDispose {
            if (observer.isAlive) observer.removeOnGlobalLayoutListener(listener)
        }
    }
    return windowImeVisible || WindowInsets.ime.getBottom(LocalDensity.current) > 0
}
