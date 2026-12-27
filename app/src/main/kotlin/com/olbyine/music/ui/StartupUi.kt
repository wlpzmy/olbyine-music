package com.olbyine.music.ui

import androidx.compose.runtime.staticCompositionLocalOf

/**
 * 冷启动时由 ViewModel 一次性消费出的首页落点。
 * 只有进程新建后的首次组合会拿到；Activity 重建、后台恢复时为 null，不覆盖用户正在看的页面。
 */
internal data class StartupUiRequest(
    val category: String,
    val tab: String,
    val lxSourceAvailable: Boolean,
    val onFallback: (String) -> Unit,
)

internal val LocalStartupUiRequest = staticCompositionLocalOf<StartupUiRequest?> { null }
