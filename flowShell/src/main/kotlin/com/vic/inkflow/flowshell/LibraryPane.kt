package com.vic.inkflow.flowshell

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import org.cef.browser.CefBrowser
import org.cef.browser.CefBrowserFactory
import org.cef.browser.CefMessageRouter
import org.cef.handler.CefMessageRouterHandler
import org.cef.handler.CefMessageRouterHandlerAdapter
import java.awt.BorderLayout
import java.awt.Color
import java.io.File
import javax.swing.JPanel

/**
 * 書庫主畫面（與 Android 對等）：JCEF 載 library.html，
 * 透過 FlowRpc 的 library* 方法操作文件/資料夾；點開文件時呼叫 onOpenDoc。
 */
@Composable
fun LibraryPane(
    rpc: FlowRpc,
    isDarkTheme: Boolean,
    onOpenDoc: (id: String, kind: String) -> Unit,
    onOpenSettings: () -> Unit,
    onToggleTheme: () -> Unit,
    /** 原生側欄要求的頁面（home／folders／favorites／trash）；由網頁的 inkLibraryNav 執行。 */
    nav: String? = null,
    onNavConsumed: () -> Unit = {},
    /** `inkTokensParam(scheme)`：原生主題 → 網頁 CSS 變數。 */
    tokens: String = ""
) {
    val browserHolder = remember { arrayOfNulls<CefBrowser>(1) }
    val clientHolder = remember { arrayOfNulls<org.cef.CefClient>(1) }
    val routerHolder = remember { arrayOfNulls<CefMessageRouter>(1) }

    val bundleFile = {
        val cacheDir = File(FlowDb.inkflowDir, "webcache")
        WebBundle.extract(cacheDir)
        File(cacheDir, "library.html")
    }.invoke()
    val isDark = isDarkTheme
    val navParam = System.getenv("INKFLOW_TEST_NAV")?.let { "&nav=$it" } ?: ""
    val url = "file:///${bundleFile.absolutePath.replace('\\', '/')}?theme=${if (isDark) "dark" else "light"}" +
        "$navParam&$tokens"

    // libraryOpenDoc 要轉成 Compose 回呼，不用額外橋方法。
    rpc.onOpenDoc = { id ->
        val target = rpc.resolveDoc(id)
        if (target != null) onOpenDoc(target.id, target.kind)
    }
    rpc.onOpenSettings = onOpenSettings
    rpc.onToggleTheme = onToggleTheme

    DisposableEffect(Unit) {
        onDispose {
            runCatching { browserHolder[0]?.let { it.close(true); it.setCloseAllowed() } }
            browserHolder[0] = null
            // 故意不 dispose router/client：避免 CEF native shutdown crash（見 FlowEditorPane 註解）。
            rpc.onOpenDoc = null
            rpc.onOpenSettings = null
            rpc.onToggleTheme = null
        }
    }

    // 原生側欄點擊 → 執行網頁的導航函式（browser 尚未建立時直接忽略，使用者不可能那麼快點）。
    LaunchedEffect(nav) {
        val browser = browserHolder[0]
        if (nav != null && browser != null) {
            browser.executeJavaScript("window.inkLibraryNav&&window.inkLibraryNav('$nav')", url, 0)
            onNavConsumed()
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
    SwingPanel(
        modifier = Modifier.fillMaxWidth().weight(1f),
        factory = {
            val client = CefHost.ensureStarted().createClient()
            try {
                client.addDisplayHandler(object : org.cef.handler.CefDisplayHandlerAdapter() {
                    override fun onConsoleMessage(
                        b: CefBrowser?, level: org.cef.CefSettings.LogSeverity?,
                        msg: String?, src: String?, line: Int
                    ): Boolean {
                        DebugLog.w("JS", "[library] $msg @${src}:$line")
                        return false
                    }
                })
            } catch (e: Exception) { DebugLog.w("consoleHandler", e) }
            val handler: CefMessageRouterHandler = object : CefMessageRouterHandlerAdapter() {
                override fun onQuery(
                    browser: CefBrowser, frame: org.cef.browser.CefFrame, queryId: Long,
                    request: String, persistent: Boolean, callback: org.cef.callback.CefQueryCallback
                ): Boolean {
                    callback.success(rpc.dispatch(request))
                    return true
                }
            }
            val router = CefMessageRouter.create()
            router.addHandler(handler, true)
            client.addMessageRouter(router)
            clientHolder[0] = client
            routerHolder[0] = router
            val browser = CefBrowserFactory.create(client, url, false, false, null, org.cef.CefBrowserSettings())
            browser.createImmediately()
            browserHolder[0] = browser
            DebugLog.w("LibraryPane", "url=$url")
            // 回歸測試：回報主畫面是否真的渲染卡片（一般啟動不動作）。
            if (System.getenv("INKFLOW_TEST_OPEN") == "1" || System.getenv("INKFLOW_TEST_BACK") == "1") {
                javax.swing.Timer(1800, null).apply {
                    isRepeats = false
                    addActionListener {
                        browser.executeJavaScript(
                            "console.log('TEST library rendered docs='+document.querySelectorAll('.doc-card').length)",
                            url, 0
                        )
                    }
                    start()
                }
            }
            // 回歸測試用：設 INKFLOW_TEST_OPEN=1 時自動點卡片（INKFLOW_TEST_INDEX 指定第幾張）。
            if (System.getenv("INKFLOW_TEST_OPEN") == "1") {
                val idx = System.getenv("INKFLOW_TEST_INDEX") ?: "0"
                javax.swing.Timer(2500, null).apply {
                    isRepeats = false
                    addActionListener {
                        browser.executeJavaScript(
                            "(function(){var c=document.querySelectorAll('.doc-card')[$idx];if(c)c.click();})()",
                            url, 0
                        )
                    }
                    start()
                }
            }
            // JCEF component 初次可能沒填滿 JPanel；深色背景讓漏出的部分是深色而非白。
            JPanel(BorderLayout()).apply {
                background = if (isDark) Color(0x0D, 0x11, 0x17) else Color(0xEE, 0xF1, 0xF6)
                add(browser.getUIComponent(), BorderLayout.CENTER)
            }
        }
    )
    }
}
