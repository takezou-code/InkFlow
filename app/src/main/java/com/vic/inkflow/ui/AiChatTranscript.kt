package com.vic.inkflow.ui

import android.annotation.SuppressLint
import android.graphics.Color
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.compose.ui.viewinterop.AndroidView
import org.json.JSONObject

/**
 * AI 逐字稿的 WebView（重用 webui 的 `markdown-it + KaTeX`）。
 *
 * 為什麼不用 Compose 自己畫 Markdown：專案沒有 Compose 的 Markdown/LaTeX 渲染器，
 * 而 AI 回覆幾乎一定會帶公式；重用文件預覽同一套渲染，才不會「AI 寫得對、畫面看不懂」。
 *
 * 原生 → JS：`window.aiChat.setAll/upsert`（WebView ready 前先排隊）。
 * JS → 原生：`AiChatBridge.action/copy/ready`。
 */
internal class AiChatController(
    private val onAction: (id: String, action: String) -> Unit,
    private val onCopy: (text: String) -> Unit
) {
    private var webView: WebView? = null
    private var ready = false
    private var pendingAll: String? = null
    private var pendingHint: String? = null

    fun attach(view: WebView) {
        webView = view
    }

    fun markReady() {
        ready = true
        pendingHint?.let { hint ->
            evaluate("window.aiChat&&window.aiChat.setEmptyHint(${JSONObject.quote(hint)})")
            pendingHint = null
        }
        pendingAll?.let { json ->
            evaluate("window.aiChat&&window.aiChat.setAll(${JSONObject.quote(json)})")
            pendingAll = null
        }
    }

    fun setAll(json: String) {
        if (ready) evaluate("window.aiChat&&window.aiChat.setAll(${JSONObject.quote(json)})")
        else pendingAll = json
    }

    fun upsert(json: String) {
        if (ready) evaluate("window.aiChat&&window.aiChat.upsert(${JSONObject.quote(json)})")
    }

    fun setEmptyHint(text: String) {
        if (ready) evaluate("window.aiChat&&window.aiChat.setEmptyHint(${JSONObject.quote(text)})")
        else pendingHint = text
    }

    fun dispatchAction(id: String, action: String) = onAction(id, action)

    fun dispatchCopy(text: String) = onCopy(text)

    fun release() {
        ready = false
        pendingAll = null
        runCatching { webView?.destroy() }
        webView = null
    }

    private fun evaluate(script: String) {
        val view = webView ?: return
        Handler(Looper.getMainLooper()).post {
            runCatching { view.evaluateJavascript(script, null) }
                .onFailure { Log.w(TAG, "evaluate failed", it) }
        }
    }

    private companion object {
        const val TAG = "AiChat"
    }
}

/** JS → 原生：只做三件低頻事（ready／動作／複製），不碰文件。 */
internal class AiChatBridge(private val controller: AiChatController) {

    @JavascriptInterface
    fun ready() {
        Handler(Looper.getMainLooper()).post { controller.markReady() }
    }

    @JavascriptInterface
    fun action(id: String, action: String) {
        controller.dispatchAction(id, action)
    }

    @JavascriptInterface
    @Suppress("UNUSED_PARAMETER")
    fun copy(text: String) {
        controller.dispatchCopy(text)
    }
}

@SuppressLint("SetJavaScriptEnabled")
@Composable
internal fun AiChatTranscript(
    messages: List<LocalChatMessage>,
    isDarkTheme: Boolean,
    onAction: (id: String, action: String) -> Unit,
    onCopy: (text: String) -> Unit,
    modifier: Modifier = Modifier,
    /** 自動壓縮的前情提要；非空時以合成訊息呈現在逐字稿頂端（不落庫、不可刪）。 */
    summary: String? = null,
    /** 主題重點色（#RRGGBB）：使用者氣泡與執行中指示跟 app 同一個變數。 */
    accentHex: String? = null
) {
    val actionState = rememberUpdatedState(onAction)
    val copyState = rememberUpdatedState(onCopy)
    val controller = remember {
        AiChatController(
            onAction = { id, action -> actionState.value(id, action) },
            onCopy = { text -> copyState.value(text) }
        )
    }

    val accent = accentHex?.trim()?.removePrefix("#")?.takeIf { it.length == 6 } ?: ""
    val url = remember(isDarkTheme, accent) {
        "file:///android_asset/webui/ai.html?chrome=native&theme=" +
            (if (isDarkTheme) "dark" else "light") +
            (if (accent.isNotEmpty()) "&accent=$accent" else "")
    }

    AndroidView(
        modifier = modifier,
        factory = { ctx ->
            WebView(ctx).apply {
                settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    allowFileAccess = true
                    useWideViewPort = true
                    loadWithOverviewMode = false
                    setSupportZoom(false)
                    builtInZoomControls = false
                    displayZoomControls = false
                    textZoom = 100
                    @Suppress("DEPRECATION")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        forceDark = WebSettings.FORCE_DARK_OFF
                    }
                }
                overScrollMode = WebView.OVER_SCROLL_NEVER
                setBackgroundColor(Color.TRANSPARENT)
                webViewClient = object : WebViewClient() {
                    override fun onPageFinished(view: WebView?, loadedUrl: String?) {
                        Log.i(TAG, "ai page finished")
                    }

                    override fun onReceivedError(
                        view: WebView?,
                        request: WebResourceRequest?,
                        error: WebResourceError?
                    ) {
                        if (request?.isForMainFrame == true) {
                            Log.e(TAG, "ai main frame error ${request.url} ${error?.errorCode}")
                        }
                    }
                }
                addJavascriptInterface(AiChatBridge(controller), "aiChatBridge")
                controller.attach(this)
                tag = url
                loadUrl(url)
            }
        },
        update = { view ->
            if (view.tag != url) {
                view.tag = url
                view.loadUrl(url)
            }
        }
    )

    // 摘要以固定 id 的合成訊息排在頂端；id 穩定才不會在每次重送時被 WebView 當新訊息。
    val transcriptMessages = if (summary.isNullOrBlank()) {
        messages
    } else {
        buildList {
            add(
                LocalChatMessage(
                    role = "assistant",
                    content = summary,
                    id = SUMMARY_PSEUDO_ID,
                    kind = "summary"
                )
            )
            addAll(messages)
        }
    }
    val last = transcriptMessages.lastOrNull()
    // applied 變化可能發生在非最後一則（例如撤回較早的提案），所以整批重送的 key
    // 要包含所有訊息的 applied，否則畫面會停在舊的「已套用」狀態。
    // summary 也要在 key 裡：壓縮完成後摘要內容變了，頂端的卡片要跟著更新。
    LaunchedEffect(
        transcriptMessages.size,
        last?.dbId,
        transcriptMessages.map { it.applied },
        summary?.length
    ) {
        controller.setAll(transcriptMessages.toChatJson())
    }
    LaunchedEffect(
        last?.id,
        last?.content?.length,
        last?.reasoning?.length,
        last?.streaming,
        last?.applied,
        last?.error
    ) {
        last?.let { controller.upsert(it.toChatJson().toString()) }
    }

    DisposableEffect(Unit) {
        onDispose { controller.release() }
    }
}

private const val TAG = "AiChat"

/** 逐字稿頂端「前情提要」合成訊息的 id（不落庫，固定值讓 WebView 對得起來）。 */
private const val SUMMARY_PSEUDO_ID = -7L
