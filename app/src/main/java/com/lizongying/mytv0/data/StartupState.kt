package com.lizongying.mytv0.data

enum class StartupStatus {
    PREPARING,
    FETCHING,
    PARSING,
    SUCCESS,
    FAILED,
    SKIPPED,
}

/**
 * 启动时获取直播源的过程状态，用于等待界面显示
 */
data class StartupState(
    val status: StartupStatus,
    val progress: Int,
    val channelCount: Int = 0,
    val finished: Boolean = false,
)
