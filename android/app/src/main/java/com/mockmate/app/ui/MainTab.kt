package com.mockmate.app.ui

internal enum class MainTab(val label: String) {
    Preparation("准备"),
    Materials("材料"),
    Plan("计划"),
    History("记录"),
    Profile("我的"),
}

internal val Screen.mainTab: MainTab?
    get() = when (this) {
        Screen.Auth, is Screen.VideoReplay, Screen.LocalVideoManager -> null
        Screen.PreparationList, is Screen.Setup -> MainTab.Preparation
        is Screen.Library, is Screen.Editor, is Screen.Review, is Screen.Templates -> MainTab.Materials
        Screen.PlanList, is Screen.Match, is Screen.PlanHub, is Screen.InterviewRoom -> MainTab.Plan
        Screen.InterviewHistory, is Screen.InterviewReport -> MainTab.History
        Screen.Profile -> MainTab.Profile
    }
