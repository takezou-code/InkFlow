package com.vic.inkflow.flowshell

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Print
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.awt.SwingPanel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.cef.CefClient
import org.cef.browser.CefBrowser
import org.cef.browser.CefBrowserFactory
import org.cef.browser.CefMessageRouter
import org.cef.handler.CefMessageRouterHandler
import org.cef.handler.CefMessageRouterHandlerAdapter
import java.awt.BorderLayout
import java.io.File
import javax.swing.JPanel

/**
 * Flow 編輯器（M3 JCEF）：windowed 模式 CefBrowser ＋ webui bundle（app resources 內，
 * 首啟解壓到 ~/.inkflow/webcache 後以 file:// 載入）。
 *
 * 橋接：CefMessageRouter → FlowRpc（JSON-RPC，與 Android FlowBridge 同一線格式）。
 * D8：低頻整體式；hot path 不過橋。
 */
@Composable
fun FlowEditorPane(
    docId: String,
    repository: JdbcFlowDocumentRepository,
    db: SerialDb,
    rpc: FlowRpc,
    isDarkTheme: Boolean,
    penWidth: Float = 2.5f,
    settings: AppSettings = AppSettings(),
    /** `inkTokensParam(scheme)`：原生主題 → 網頁 CSS 變數。 */
    tokens: String = "",
    onBack: () -> Unit
) {
    var title by remember { mutableStateOf("Flow 文件") }
    // 瀏覽器實例不是 Compose 狀態（factory 內寫 state 會造成 recomposition 抖動）；
    // 用一格 array 持有，返回鍵/列印/dispose 都從這裡拿。
    val browserHolder = remember { arrayOfNulls<CefBrowser>(1) }
    val clientHolder = remember { arrayOfNulls<CefClient>(1) }
    val routerHolder = remember { arrayOfNulls<CefMessageRouter>(1) }

    LaunchedEffect(docId) {
        title = withContext(Dispatchers.IO) { db.io { repository.getById(docId)?.title } } ?: "Flow 文件"
    }

    val bundleFile = remember {
        val cacheDir = File(FlowDb.inkflowDir, "webcache")
        WebBundle.extract(cacheDir) // 連 cmaps／standard_fonts 一起解（PDF.js 用相對路徑抓）
        File(cacheDir, "index.html")
    }
    val url = remember(docId, isDarkTheme, settings) {
        val base = "file:///" + bundleFile.absolutePath.replace('\\', '/')
        "$base?docId=${java.net.URLEncoder.encode(docId, Charsets.UTF_8)}&theme=${if (isDarkTheme) "dark" else "light"}&mode=write&penWidth=${settings.penWidth}&fastEraser=${settings.fastEraser}&autoSwitchBack=${settings.autoSwitchBack}&pressureTaper=${settings.pressureTaper}&fingerOffsetX=${settings.fingerOffsetX}&fingerOffsetY=${settings.fingerOffsetY}&hlColor=${java.net.URLEncoder.encode(settings.highlighterColor, Charsets.UTF_8)}&hlWidth=${settings.highlighterWidth}&accent=${java.net.URLEncoder.encode(settings.accentColor, Charsets.UTF_8)}&palette=${java.net.URLEncoder.encode(settings.paletteCsv, Charsets.UTF_8)}&velocityWidth=${settings.velocityWidth}&$tokens"
    }

    // 離開編輯器（返回書庫）→ 只關 browser。
    // 注意：不能 dispose client/router —— JCEF 在最後一個 client dispose 時會觸發
    // CefApp.N_Shutdown（native crash，見 hs_err_pid*.log），而在 windowed 模式下
    // 其他 pane 還共用同一個 CefApp。放著讓它活著，重開下一頁會重用。
    DisposableEffect(docId) {
        onDispose {
            browserHolder[0]?.let {
                runCatching {
                    it.close(true)
                    it.setCloseAllowed()
                }
            }
            browserHolder[0]?.let { InkShortcuts.uninstall(it) }
            browserHolder[0] = null
            // 故意不 dispose router/client：避免 CEF native shutdown crash。
        }
    }

    Column(modifier = Modifier.fillMaxSize()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(52.dp)
                .padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 不再放返回鍵：分頁列就是導航（關分頁＝返回）。
            Spacer(Modifier.width(4.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            // JCEF 聚焦時 Compose 收不到鍵盤事件 → 列印這種動作要用殼層按鈕觸發
            OutlinedButton(
                onClick = { browserHolder[0]?.print() }
            ) {
                Icon(Icons.Filled.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("列印")
            }
        }

        SwingPanel(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = {
                DebugLog.w("FlowEditorPane", "factory start url=$url")
                try {
                val client = CefHost.ensureStarted().createClient()
                try {
                    client.addDisplayHandler(object : org.cef.handler.CefDisplayHandlerAdapter() {
                        override fun onConsoleMessage(
                            b: CefBrowser?, level: org.cef.CefSettings.LogSeverity?,
                            msg: String?, src: String?, line: Int
                        ): Boolean {
                            DebugLog.w("JS", "[flow] $msg @${src}:$line")
                            return false
                        }
                    })
                } catch (e: Exception) { DebugLog.w("consoleHandler", e) }
                val handler: CefMessageRouterHandler = object : CefMessageRouterHandlerAdapter() {
                    override fun onQuery(
                        browser: CefBrowser,
                        frame: org.cef.browser.CefFrame,
                        queryId: Long,
                        request: String,
                        persistent: Boolean,
                        callback: org.cef.callback.CefQueryCallback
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

                val settings = org.cef.CefBrowserSettings()
                val browser = CefBrowserFactory.create(
                    client, url, /* isOffscreenRendered = */ false, /* isTransparent = */ false,
                    /* context = */ null, settings
                )
                browser.createImmediately()
                InkShortcuts.install(browser, url)
                browserHolder[0] = browser
                DebugLog.w("FlowEditorPane", "browser created, url=$url")
                // 回歸測試用：設 INKFLOW_TEST_BACK=1 時自動返回（一般啟動不動作）。
                if (System.getenv("INKFLOW_TEST_BACK") == "1") {
                    javax.swing.Timer(4000, null).apply {
                        isRepeats = false
                        addActionListener { DebugLog.w("Main", "TEST auto back"); onBack() }
                        start()
                    }
                }
                // 上方有 52dp toolbar Row，browser 建立當下 component 可能只有 14px，
                // JCEF 就把 innerHeight 設成 14 → 網頁只畫一條。延遲強迫 component resize，
                // 讓 JCEF 重新 measure（library 沒 toolbar 所以沒這問題）。
                javax.swing.Timer(700, null).apply {
                    isRepeats = false
                    addActionListener {
                        val c = browser.getUIComponent()
                        DebugLog.w("FlowEditorPane", "resize before=${c.width}x${c.height} parent=${c.parent?.width}x${c.parent?.height}")
                        c.parent?.let { c.setSize(it.width, it.height) }
                        c.revalidate(); c.repaint()
                    }
                    start()
                }

                val panel = JPanel(BorderLayout())
                panel.add(browser.getUIComponent(), BorderLayout.CENTER)
                DebugLog.w("FlowEditorPane", "panel added")
                panel
                } catch (e: Exception) {
                    DebugLog.w("FlowEditorPane", e)
                    throw e
                }
            }
        )
    }
}


