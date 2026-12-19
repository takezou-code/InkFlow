package com.vic.inkflow.flowshell

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import org.cef.browser.CefBrowser
import org.cef.browser.CefBrowserFactory
import java.awt.BorderLayout
import javax.swing.JPanel

/**
 * AI 分頁：整個面板只放 AI 網頁，不放任何原生按鈕。
 *
 * - 要換預設 AI 網站 → 設定 → AI。
 * - 提示詞直接打在那個網站自己的輸入框（它就是完整的網頁）。
 *
 * 舊版的「原生提示詞 → 注入網頁 textarea／按送出」本質上是猜 DOM：
 * 網站一改就壞，使用者也不知道字到底送到哪裡。已移除。
 */
@Composable
fun AiPanel(modifier: Modifier = Modifier) {
    val provider = remember { SettingsStore().load().resolveAiProvider() }
    val browserHolder = remember { arrayOfNulls<CefBrowser>(1) }

    DisposableEffect(Unit) {
        onDispose {
            browserHolder[0]?.let { runCatching { it.close(true); it.setCloseAllowed() } }
            browserHolder[0] = null
        }
    }

    SwingPanel(
        modifier = modifier.fillMaxSize(),
        factory = {
            val client = CefHost.ensureStarted().createClient()
            client.addDisplayHandler(object : org.cef.handler.CefDisplayHandlerAdapter() {
                override fun onConsoleMessage(
                    b: CefBrowser?, level: org.cef.CefSettings.LogSeverity?,
                    msg: String?, src: String?, line: Int
                ): Boolean {
                    DebugLog.w("JS", "[ai] $msg @${src}:$line")
                    return false
                }
            })
            val browser = CefBrowserFactory.create(
                client, provider.url, false, false, null, org.cef.CefBrowserSettings()
            )
            browser.createImmediately()
            browserHolder[0] = browser
            DebugLog.w("AiPanel", "url=${provider.url}")
            JPanel(BorderLayout()).apply { add(browser.getUIComponent(), BorderLayout.CENTER) }
        }
    )
}
