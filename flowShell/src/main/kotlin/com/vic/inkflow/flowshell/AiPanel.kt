package com.vic.inkflow.flowshell

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.awt.SwingPanel
import androidx.compose.ui.unit.dp
import org.cef.browser.CefBrowser
import org.cef.browser.CefBrowserFactory
import java.awt.BorderLayout
import java.net.URLEncoder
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
 * 使用者登入 cookie 留在殼層；Compose 輸入框 attempt 填入常見 textarea 並送出。
 * 不做 API key——與 Android 一樣走網頁登入。
 */
@Composable
fun AiPanel(onBack: () -> Unit, initialPrompt: String = "", reply: String = "", rpc: FlowRpc? = null) {
    var provider by remember { mutableStateOf(AI_PROVIDERS[0]) }
    var prompt by remember { mutableStateOf(initialPrompt) }
    var nonce by remember { mutableStateOf(0) }
    var importInfo by remember { mutableStateOf("") }
    val custom = remember { SettingsStore().load() }
    val providers = if (custom.customAiUrl.isNotBlank()) {
        AI_PROVIDERS + AiProvider(custom.customAiName, custom.customAiUrl)
    } else AI_PROVIDERS
    val browserHolder = remember { arrayOfNulls<CefBrowser>(1) }

    DisposableEffect(Unit) {
        onDispose {
            browserHolder[0]?.let { runCatching { it.close(true); it.setCloseAllowed() } }
            browserHolder[0] = null
        }
    }

    Column(modifier = Modifier.fillMaxSize().padding(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            IconButton(onClick = onBack) { Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "返回") }
            Text("AI 面板", style = MaterialTheme.typography.titleMedium)
            Spacer(Modifier.height(8.dp))
        }
        Row(modifier = Modifier.fillMaxWidth()) {
            providers.forEach { p ->
                Button(
                    onClick = { provider = p; nonce++ },
                    modifier = Modifier.padding(end = 6.dp)
                ) { Text(p.label) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(modifier = Modifier.fillMaxWidth()) {
            for (quick in listOf("請解釋這段內容", "請總結這段內容", "請翻譯這段內容為中文")) {
                OutlinedButton(onClick = { prompt = quick }, modifier = Modifier.padding(end = 6.dp)) {
                    Text(quick.take(6))
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            OutlinedTextField(
                value = prompt, onValueChange = { prompt = it },
                label = { Text("提示（送出到 ${provider.label}）") },
                modifier = Modifier.weight(1f)
            )
            Button(onClick = {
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
            }) { Text("送出") }
            Spacer(Modifier.padding(6.dp))
            Button(onClick = {
                browserHolder[0]?.executeJavaScript(
                    "(function(){var t=window.getSelection()?window.getSelection().toString():'';if(t&&window.cefQuery){window.cefQuery({request:JSON.stringify({method:'aiReceiveReply',args:[t.slice(0,20000)]}),onSuccess:function(){},onFailure:function(){}});}})()",
                    provider.url, 0
                )
                DebugLog.w("AiPanel", "reply grab requested")
            }) { Text("抓取回覆") }
        }
        if (reply.isNotBlank()) {
            Spacer(Modifier.height(8.dp))
            Text("抓取到的回覆：", style = MaterialTheme.typography.titleSmall)
            Text(reply.take(800), style = MaterialTheme.typography.bodySmall)
            Button(onClick = {
                val clip = java.awt.Toolkit.getDefaultToolkit().systemClipboard
                clip.setContents(java.awt.datatransfer.StringSelection(reply), null)
            }) { Text("複製回覆") }
            if (rpc != null) {
                var docs by remember { mutableStateOf(listOf<Pair<String, String>>()) }
                Spacer(Modifier.height(8.dp))
                Text("引入回覆到 Flow 文件", style = MaterialTheme.typography.titleSmall)
                Row(modifier = Modifier.fillMaxWidth()) {
                    Button(onClick = {
                        val raw = rpc.dispatch("""{"method":"aiListDocs","args":[]}""")
                        docs = runCatching {
                            com.google.gson.JsonParser.parseString(raw).asJsonArray.map {
                                val o = it.asJsonObject
                                o.get("id").asString to o.get("title").asString
                            }
                        }.getOrDefault(emptyList())
                        importInfo = "選取目標文件後按下方按鈕寫入"
                    }) { Text("列出文件") }
                    Spacer(Modifier.padding(6.dp))
                    Text(importInfo, style = MaterialTheme.typography.bodySmall)
                }
                for ((id, title) in docs.take(8)) {
                    OutlinedButton(onClick = {
                        val req = com.google.gson.JsonObject().apply {
                            addProperty("method", "aiAppendToDoc")
                            add("args", com.google.gson.JsonArray().apply {
                                add(id); add(reply.take(20000))
                            })
                        }.toString()
                        val result = com.google.gson.JsonParser.parseString(rpc.dispatch(req)).asJsonObject
                        importInfo = if (result.has("ok")) "已寫入「$title」" else "寫入失敗：${result.get("error")?.asString}"
                    }, modifier = Modifier.padding(end = 6.dp)) { Text(title.take(12)) }
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        androidx.compose.runtime.key(nonce) {
        SwingPanel(
            modifier = Modifier.weight(1f).fillMaxWidth(),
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
