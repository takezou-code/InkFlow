package com.vic.inkflow.ui

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import kotlinx.coroutines.delay

/**
 * 進場淡入的統一做法：畫面內容準備好（[ready]）才顯示，一次 200ms 淡入。
 *
 * - App 冷啟動的整棵樹進場由 `AppNav` 的 intro 負責；這個元件管「進入某個畫面」。
 * - [ready] 預設 true：原生畫面（PDF 編輯器）直接淡入；WebView 畫面傳自己的
 *   載入完成訊號（Flow 編輯器即 flowReady）。
 * - 2 秒保險：ready 永遠不來（載入失敗）也要看得到畫面。
 * - 只做 alpha，不畫背景：背景由呼叫端決定（淡入時才不會透出視窗底色）。
 */
@Composable
internal fun ReadyFade(
    ready: Boolean = true,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit
) {
    var fallback by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        delay(2_000)
        fallback = true
    }
    val alpha by animateFloatAsState(
        targetValue = if (ready || fallback) 1f else 0f,
        animationSpec = tween(200),
        label = "readyFade"
    )
    Box(modifier.fillMaxSize().alpha(alpha)) { content() }
}
