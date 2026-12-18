package com.vic.inkflow.flowshell

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.cef.browser.CefBrowser
import org.cef.browser.CefBrowserFactory
import java.awt.BorderLayout
import javax.swing.JPanel

private data class AiProvider(val label: String, val url: String)

private val AI_PROVIDERS = listOf(
    AiProvider("Gemini", "https://gemini.google.com/app"),
    AiProvider("ChatGPT", "https://chatgpt.com/"),
    AiProvider("Claude", "https://claude.ai/new"),
    AiProvider("DeepSeek", "https://chat.deepseek.com/"),
    AiProvider("Grok", "https://grok.com/"),
    AiProvider("Kimi", "https://kimi.moonshot.cn/"),
    AiProvider("Qwen", "https://chat.qwen.ai/"),
)

/**
 * AI 面板（Android AiWebPanel 的 Windows 對等）：JCEF 內嵌各家 AI 網頁，
 * 使用者登入 cookie 留在殼層；Compose 輸入框嘗試填入常見 textarea 並送出。
 * 不做 API key——與 Android 一樣走網頁登入。
 */
@Composable
fun AiPanel(
    onBack: () -> Unit,
    initialPrompt: String = "",
    reply: String = "",
    rpc: FlowRpc? = null,
    modifier: Modifier = Modifier
) {
    var provider by remember { mutableStateOf(AI_PROVIDERS[0]) }
    var prompt by remember { mutableStateOf(initialPrompt) }
    var nonce by remember { mutableStateOf(0) }
    var importInfo by remember { mutableStateOf("") }
    var docs by remember { mutableStateOf(listOf<Pair<String, String>>()) }
    val custom = remember { SettingsStore().load() }
    val providers = remember(custom) {
        if (custom.customAiUrl.isNotBlank()) {
            AI_PROVIDERS + AiProvider(custom.customAiName, custom.customAiUrl)
        } else AI_PROVIDERS
    }
    val browserHolder = remember { arrayOfNulls<CefBrowser>(1) }

    DisposableEffect(Unit) {
        onDispose {
            browserHolder[0]?.let { runCatching { it.close(true); it.setCloseAllowed() } }
            browserHolder[0] = null
        }
    }

    fun sendPrompt() {
        val text = prompt.replace("\\", "\\\\").replace("'", "\\'").replace("\n", "\\n")
        val js = """
            (function(){
              var el=document.querySelector('textarea,[contenteditable="true"],[role="textbox"]');
              if(!el){console.log('AI panel: no input');return;}
              el.focus();
              if('value' in el){el.value='$text';el.dispatchEvent(new Event('input',{bubbles:true}));}
              else{el.textContent='$text';}
              setTimeout(function(){
                var b=Array.from(document.querySelectorAll('button')).find(function(x){return /send|送出|傳送/i.test(x.getAttribute('aria-label')||x.title||x.textContent||'');});
                if(b){b.click();}else{var e=new KeyboardEvent('keydown',{key:'Enter',keyCode:13,bubbles:true});el.dispatchEvent(e);}
              },300);
              console.log('AI panel: prompt sent');
            })()
        """.trimIndent()
        browserHolder[0]?.executeJavaScript(js, provider.url, 0)
        DebugLog.w("AiPanel", "prompt sent to ${provider.label} len=${prompt.length}")
        prompt = ""
    }

    fun grabReply() {
        browserHolder[0]?.executeJavaScript(
            "(function(){var t=window.getSelection()?window.getSelection().toString():'';" +
                "if(t&&window.cefQuery){window.cefQuery({request:JSON.stringify({method:'aiReceiveReply',args:[t.slice(0,20000)]})," +
                "onSuccess:function(){},onFailure:function(){}});}})()",
            provider.url, 0
        )
        DebugLog.w("AiPanel", "reply grab requested")
    }

    Column(
        modifier = modifier
            .fillMaxHeight()
            .padding(12.dp)
    ) {
        // ── 標頭 ──────────────────────────────────────────────
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text(
                "AI",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onBack) {
                Icon(Icons.Filled.Close, contentDescription = "關閉 AI 面板")
            }
        }

        // ── 供應商 ────────────────────────────────────────────
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            verticalAlignment = Alignment.CenterVertically
        ) {
            for (p in providers) {
                val selected = p == provider
                val onClick: () -> Unit = { provider = p; nonce++ }
                if (selected) {
                    Button(
                        onClick = onClick,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.height(26.dp).padding(end = 4.dp)
                    ) { Text(p.label, style = MaterialTheme.typography.labelSmall) }
                } else {
                    OutlinedButton(
                        onClick = onClick,
                        contentPadding = PaddingValues(horizontal = 10.dp),
                        modifier = Modifier.height(26.dp).padding(end = 4.dp)
                    ) { Text(p.label, style = MaterialTheme.typography.labelSmall) }
                }
            }
        }
        Spacer(Modifier.height(6.dp))

        // ── 快捷提示 ──────────────────────────────────────────
        Row {
            for ((label, full) in listOf(
                "解釋" to "請解釋這段內容",
                "總結" to "請總結這段內容",
                "翻譯" to "請翻譯這段內容為中文"
            )) {
                OutlinedButton(
                    onClick = { prompt = full },
                    contentPadding = PaddingValues(horizontal = 10.dp),
                    modifier = Modifier.height(26.dp).padding(end = 4.dp)
                ) { Text(label, style = MaterialTheme.typography.labelSmall) }
            }
        }
        Spacer(Modifier.height(6.dp))

        // ── 提示輸入 ──────────────────────────────────────────
        OutlinedTextField(
            value = prompt,
            onValueChange = { prompt = it },
            placeholder = { Text("對 ${provider.label} 說…", style = MaterialTheme.typography.bodySmall) },
            textStyle = MaterialTheme.typography.bodySmall,
            maxLines = 4,
            shape = RoundedCornerShape(10.dp),
            trailingIcon = {
                IconButton(enabled = prompt.isNotBlank(), onClick = { sendPrompt() }) {
                    Icon(Icons.AutoMirrored.Filled.Send, contentDescription = "送出")
                }
            },
            modifier = Modifier.fillMaxWidth()
        )
        Row(verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = { grabReply() }) { Text("抓取選取的回覆", style = MaterialTheme.typography.labelSmall) }
            Spacer(Modifier.weight(1f))
            Text(
                "登入狀態留在本機",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }

        // ── 抓到的回覆 ────────────────────────────────────────
        if (reply.isNotBlank()) {
            Surface(
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(Modifier.padding(10.dp)) {
                    Text("抓取到的回覆", style = MaterialTheme.typography.labelSmall)
                    Text(
                        reply.take(600),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(vertical = 6.dp)
                    )
                    val rpcClient = rpc
                    Row {
                        TextButton(onClick = {
                            val clip = java.awt.Toolkit.getDefaultToolkit().systemClipboard
                            clip.setContents(java.awt.datatransfer.StringSelection(reply), null)
                        }) { Text("複製", style = MaterialTheme.typography.labelSmall) }
                        if (rpcClient != null) {
                            TextButton(onClick = {
                                val raw = rpcClient.dispatch("""{"method":"aiListDocs","args":[]}""")
                                docs = runCatching {
                                    com.google.gson.JsonParser.parseString(raw).asJsonArray.map {
                                        val o = it.asJsonObject
                                        o.get("id").asString to o.get("title").asString
                                    }
                                }.getOrDefault(emptyList())
                                importInfo = "選一份文件寫入"
                            }) { Text("引入到 Flow 文件", style = MaterialTheme.typography.labelSmall) }
                        }
                    }
                    if (importInfo.isNotBlank()) {
                        Text(importInfo, style = MaterialTheme.typography.labelSmall)
                    }
                    for ((id, title) in docs.take(8)) {
                        OutlinedButton(
                            onClick = {
                                val client = rpcClient ?: return@OutlinedButton
                                val req = com.google.gson.JsonObject().apply {
                                    addProperty("method", "aiAppendToDoc")
                                    add("args", com.google.gson.JsonArray().apply {
                                        add(id); add(reply.take(20000))
                                    })
                                }.toString()
                                val result = com.google.gson.JsonParser.parseString(client.dispatch(req)).asJsonObject
                                importInfo = if (result.has("ok")) "已寫入「$title」"
                                else "寫入失敗：${result.get("error")?.asString}"
                            },
                            modifier = Modifier.padding(end = 6.dp, top = 4.dp)
                        ) { Text(title.take(14), style = MaterialTheme.typography.labelSmall) }
                    }
                }
            }
            Spacer(Modifier.height(6.dp))
        }

        // ── AI 網頁 ──────────────────────────────────────────
        Surface(
            modifier = Modifier.weight(1f).fillMaxWidth(),
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
            color = MaterialTheme.colorScheme.background
        ) {
            key(nonce) {
                SwingPanel(
                    modifier = Modifier.fillMaxWidth().fillMaxHeight(),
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
                        JPanel(BorderLayout()).apply { add(browser.getUIComponent(), BorderLayout.CENTER) }
                    }
                )
            }
        }
    }
}
