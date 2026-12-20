package com.vic.inkflow.flowshell

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import org.cef.browser.CefBrowser
import org.cef.browser.CefBrowserFactory
import org.cef.browser.CefMessageRouter
import org.cef.handler.CefMessageRouterHandler
import org.cef.handler.CefMessageRouterHandlerAdapter
import java.awt.BorderLayout
import java.io.File
import javax.swing.JPanel

/**
 * M4a：PDF 檢視器（JCEF windowed）。載入 webui 的 pdf.html，PDF 位元組由 FlowRpc.loadPdf 提供。
 * 與 FlowEditorPane 共用同一條 JSON-RPC 橋；差別只在 bundle 檔名與 ?docUri 參數。
 */
@Composable
fun PdfEditorPane(
    docUri: String,
    rpc: FlowRpc,
    isDarkTheme: Boolean,
    penWidth: Float = 2.5f,
    settings: AppSettings = AppSettings(),
    /** `inkTokensParam(scheme)`：原生主題 → 網頁 CSS 變數。 */
    tokens: String = "",
    onBack: () -> Unit,
    onOpenCalc: () -> Unit = {}
) {
    val displayName = docUri.substringAfterLast('/').ifBlank { "PDF" }
    val browserHolder = remember { arrayOfNulls<CefBrowser>(1) }
    val clientHolder = remember { arrayOfNulls<org.cef.CefClient>(1) }
    val routerHolder = remember { arrayOfNulls<CefMessageRouter>(1) }
    val jpxWarnCount = remember { intArrayOf(0) }

    // bundle 由 ShellApp 在背景解好（WebBundle.extract），這裡只讀。
    val bundleFile = remember { File(File(FlowDb.inkflowDir, "webcache"), "pdf.html") }
    val url = remember(docUri, isDarkTheme, settings) {
        val base = "file:///" + bundleFile.absolutePath.replace('\\', '/')
        "$base?docUri=${java.net.URLEncoder.encode(docUri, Charsets.UTF_8)}&theme=${if (isDarkTheme) "dark" else "light"}&penWidth=${settings.penWidth}&fastEraser=${settings.fastEraser}&autoSwitchBack=${settings.autoSwitchBack}&pressureTaper=${settings.pressureTaper}&fingerOffsetX=${settings.fingerOffsetX}&fingerOffsetY=${settings.fingerOffsetY}&hlColor=${java.net.URLEncoder.encode(settings.highlighterColor, Charsets.UTF_8)}&hlWidth=${settings.highlighterWidth}&accent=${java.net.URLEncoder.encode(settings.accentColor, Charsets.UTF_8)}&palette=${java.net.URLEncoder.encode(settings.paletteCsv, Charsets.UTF_8)}&velocityWidth=${settings.velocityWidth}&$tokens"
    }

    DisposableEffect(docUri) {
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
            modifier = Modifier.fillMaxWidth().height(40.dp).padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            // 不再放返回鍵：分頁列就是導航（關分頁＝返回）。
            Spacer(Modifier.width(4.dp))
            Text(
                text = displayName,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            InkButton(
                onClick = { browserHolder[0]?.executeJavaScript("window.sendPageToAi&&window.sendPageToAi()", url, 0) },
                kind = InkButtonKind.Ghost
            ) { Text("送 AI") }
            Spacer(Modifier.width(6.dp))
            InkButton(onClick = onOpenCalc, kind = InkButtonKind.Ghost) { Text("計算機") }
            Spacer(Modifier.width(6.dp))
            InkButton(onClick = { browserHolder[0]?.print() }, kind = InkButtonKind.Ghost) {
                Icon(Icons.Filled.Print, contentDescription = null, modifier = Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text("列印")
            }
        }

        SwingPanel(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            factory = {
                val client = CefHost.ensureStarted().createClient()
                try {
                    client.addDisplayHandler(object : org.cef.handler.CefDisplayHandlerAdapter() {
                        override fun onConsoleMessage(
                            b: CefBrowser?, level: org.cef.CefSettings.LogSeverity?,
                            msg: String?, src: String?, line: Int
                        ): Boolean {
                            if (msg.isNullOrBlank()) return false
                            // 1389 頁的舊 PDF 會刷數百行同樣的 JPX 警告，把真正的錯誤洗掉。
                            // 只留前 2 行代表「這個 PDF 有 JPX 圖片解不了」，其餘丟棄。
                            if (msg.contains("Dependent image isn't ready yet")) return false
                            if (msg.contains("JpxError") || msg.contains("OpenJPEG")) {
                                if (jpxWarnCount[0] >= 2) return false
                                jpxWarnCount[0]++
                            }
                            DebugLog.w("JS", "[pdf] $msg @${src}:$line")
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

                val browser = CefBrowserFactory.create(
                    client, url, false, false, null, org.cef.CefBrowserSettings()
                )
                browser.createImmediately()
                InkShortcuts.install(browser, url)
                // 回歸測試：自動打開頁面網格，驗證縮圖與多選面板。
                if (System.getenv("INKFLOW_TEST_GRID") == "1") {
                    javax.swing.Timer(22000, null).apply {
                        isRepeats = false
                        addActionListener {
                            browser.executeJavaScript(
                                "(function(){var b=Array.from(document.querySelectorAll('.pdf-ann-btn')).find(x=>x.textContent==='頁面網格');if(b){b.click();console.log('TEST grid opened');}else console.log('TEST grid no button');})()",
                                url, 0
                            )
                        }
                        start()
                    }
                }
                // 回歸測試：自動放一個印章註解，驗證註解橋與 DB 持久化。
                if (System.getenv("INKFLOW_TEST_ANNO") == "1") {
                    javax.swing.Timer(22000, null).apply {
                        isRepeats = false
                        addActionListener {
                            browser.executeJavaScript(
                                "(function(){var b=Array.from(document.querySelectorAll('.pdf-ann-btn')).find(x=>x.textContent==='印章');if(!b){console.log('TEST anno no button');return;}b.click();var p=document.querySelector('.pdf-page');if(!p){console.log('TEST anno no page');return;}var r=p.getBoundingClientRect();p.dispatchEvent(new PointerEvent('pointerdown',{bubbles:true,cancelable:true,pointerId:1,pointerType:'mouse',button:0,buttons:1,clientX:r.left+r.width*0.4,clientY:r.top+r.height*0.4}));console.log('TEST anno placed');})()",
                                url, 0
                            )
                        }
                        start()
                    }
                }
                javax.swing.Timer(700, null).apply {
                    isRepeats = false
                    addActionListener {
                        val c = browser.getUIComponent()
                        DebugLog.w("PdfEditorPane", "resize before=${c.width}x${c.height} parent=${c.parent?.width}x${c.parent?.height}")
                        c.parent?.let { c.setSize(it.width, it.height) }
                        c.revalidate(); c.repaint()
                    }
                    start()
                }
                browserHolder[0] = browser

                JPanel(BorderLayout()).apply {
                    add(browser.getUIComponent(), BorderLayout.CENTER)
                }
            }
        )
    }
}


