package com.vic.inkflow.ui

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.webkit.JavascriptInterface
import androidx.core.content.FileProvider
import com.vic.inkflow.data.FlowDocumentEntity
import com.vic.inkflow.data.repository.RoomFlowDocumentRepository
import com.vic.inkflow.data.repository.RoomFlowStrokeRepository
import com.vic.inkflow.data.repository.RoomFlowAiMessageRepository
import com.vic.inkflow.data.repository.FlowDocumentException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Flow 編輯器的 JS ↔ Kotlin 橋（M2 Android）。
 *
 * 單一入口 `call(payloadJson)`：輸入 `{"method": string, "args": [...]}`，
 * 輸出 FlowDoc JSON／FlowDoc 陣列 JSON／`{"ok": true}`／`{"error": string}`。
 * 與 JCEF 殼（M3）刻意保持同一條 JSON-RPC 通道——webui 的 `nativeBridge.ts`
 * 兩種 transport 共用同一份程式碼（D8：低頻整體式；hot path 一律不過橋）。
 *
 * 執行緒：`@JavascriptInterface` 呼叫發生在 WebView 的 JavaBridge 背景執行緒；
 * DB 一律 `Dispatchers.IO` 進去。所有業務錯誤回 `{"error": …}`，不 throw 給 WebView。
 *
 * Android 專用 method（JCEF 沒有，JS 端會先檢查 `window.flowBridge`）：
 * - `log`：把 JS 的 `debugLog` 寫進 logcat（`FlowJS` tag）——平板出事時唯一的被動證據。
 * - `exportMarkdown`：把目前編輯器內容寫成 `.md` 檔並開分享面板（WebView 的 blob 下載在
 *   Android 不會動，這條才是真的能存檔）。
 * - `appendResult`：webui 在 AI 寫入真正落庫（或失敗）後回報結果。存檔是非同步的，
 *   `evaluateJavascript` 的同步回傳只能表示「已排入」，所以成敗走這條通知。
 */
class FlowBridge(
    private val context: Context,
    private val repository: RoomFlowDocumentRepository,
    private val strokes: RoomFlowStrokeRepository,
    private val aiMessages: RoomFlowAiMessageRepository? = null,
    private val onAppendResult: (requestId: String, ok: Boolean, message: String) -> Unit =
        { _, _, _ -> },
    private val onFlowStats: (
        chars: Int,
        warnings: Int,
        saveState: String,
        error: String?
    ) -> Unit = { _, _, _, _ -> },
    private val onInkState: (
        write: Boolean,
        tool: String,
        hand: Boolean,
        color: String,
        canUndo: Boolean,
        canRedo: Boolean,
        penWidth: Float
    ) -> Unit = { _, _, _, _, _, _, _ -> },
    private val onFlowReady: () -> Unit = {},
    private val onApplyResult: (
        requestId: String,
        applied: Int,
        failedJson: String,
        length: Int,
        error: String?
    ) -> Unit = { _, _, _, _, _ -> },
    private val onAiPreviewDone: (
        applied: Int,
        failedJson: String,
        length: Int,
        error: String?
    ) -> Unit = { _, _, _, _ -> }
) {

    @JavascriptInterface
    fun call(payloadJson: String): String {
        return try {
            val root = JSONObject(payloadJson)
            val method = root.optString("method")
            val args = root.optJSONArray("args") ?: JSONArray()
            when (method) {
                "list" -> JSONArray(runBlocking(Dispatchers.IO) { repository.getAliveSync() }.map { it.toJson() }).toString()
                "create" -> runBlocking(Dispatchers.IO) { repository.create(args.optString(0, "未命名")) }.toJson().toString()
                "load" -> {
                    val doc = runBlocking(Dispatchers.IO) { repository.getById(args.optString(0)) }
                    if (doc == null || doc.deletedAt != null) err("找不到文件：${args.optString(0)}")
                    else doc.toJson().toString()
                }
                "save" -> runBlocking(Dispatchers.IO) { repository.save(args.optString(0), args.optString(1)) }.toJson().toString()
                "remove" -> {
                    val id = args.optString(0)
                    runBlocking(Dispatchers.IO) {
                        repository.remove(id)
                        strokes.deleteForDoc(id)
                        aiMessages?.deleteForDoc(id)
                    }
                    ok()
                }
                // D10/D11 筆跡：低頻整體式，一次讀寫整份文件的手寫覆蓋層。
                "listStrokes" -> runBlocking(Dispatchers.IO) { strokes.listJson(args.optString(0)) }.toString()
                "saveStrokes" -> {
                    runBlocking(Dispatchers.IO) {
                        strokes.replaceFromJson(args.optString(0), args.optJSONArray(1) ?: JSONArray())
                    }
                    ok()
                }
                // D11 增量落庫：只動送來的筆；既有列保留 rowid（z 序）與 created_at。
                "applyStrokesDelta" -> {
                    runBlocking(Dispatchers.IO) {
                        val docId = args.optString(0)
                        strokes.upsertFromJson(docId, args.optJSONArray(1) ?: JSONArray())
                        val deleted = args.optJSONArray(2) ?: JSONArray()
                        strokes.deleteIds(docId, List(deleted.length()) { deleted.optString(it) })
                    }
                    ok()
                }
                // Android 專用：JS 的 debugLog → logcat。
                "log" -> {
                    Log.i(TAG_JS, args.optString(0))
                    ok()
                }
                // Android 專用：真正的 .md 匯出（blob 下載在 WebView 不會動）。
                "exportMarkdown" -> {
                    exportMarkdown(args.optString(0), args.optString(1))
                    ok()
                }
                // webui → 原生：AI 寫入的「真正存檔結果」（非同步，所以走通知而不是回傳）。
                "appendResult" -> {
                    onAppendResult(
                        args.optString(0),
                        args.optBoolean(1, false),
                        args.optString(2)
                    )
                    ok()
                }
                // webui → 原生：頂欄要顯示的字數／公式警告／存檔狀態。
                "flowStats" -> {
                    val error = args.optText(3)
                    // 存檔錯誤只出現在這條通道；沒有這行，logcat 完全看不到原因。
                    if (error != null) Log.w(TAG, "flowStats save error: $error")
                    onFlowStats(
                        args.optInt(0, 0),
                        args.optInt(1, 0),
                        args.optString(2, "saved"),
                        error
                    )
                    ok()
                }
                // webui → 原生：手寫工具狀態（模式、工具、手勢、顏色、復原/重做）。
                "inkState" -> {
                    onInkState(
                        args.optBoolean(0, true),
                        args.optString(1, "pen"),
                        args.optBoolean(2, false),
                        args.optString(3, ""),
                        args.optBoolean(4, false),
                        args.optBoolean(5, false),
                        args.optDouble(6, 3.0).toFloat()
                    )
                    ok()
                }
                // webui → 原生：編輯器與初始文件都載入完成，可以開工具。
                "flowReady" -> {
                    onFlowReady()
                    ok()
                }
                // webui → 原生：AI 搜尋／取代套用結果（applied 段數、失敗清單 JSON）。
                "applyResult" -> {
                    onApplyResult(
                        args.optString(0),
                        args.optInt(1, 0),
                        args.optString(2, "[]"),
                        args.optInt(3, -1),
                        args.optText(4)
                    )
                    ok()
                }
                // webui → 原生：inline diff 預覽結束（逐段決策完／全部套用／放棄）。
                "aiPreviewDone" -> {
                    onAiPreviewDone(
                        args.optInt(0, 0),
                        args.optString(1, "[]"),
                        args.optInt(2, -1),
                        args.optText(3)
                    )
                    ok()
                }
                else -> err("未知 method：$method")
            }
        } catch (e: FlowDocumentException) {
            err(e.message ?: "文件操作失敗")
        } catch (e: Exception) {
            Log.e(TAG, "call failed", e)
            err("橋內部錯誤：${e.message}")
        }
    }

    /**
     * 寫到 `cache/shared/<title>.md`（FileProvider 已宣告這個目錄），再開系統分享面板。
     * 用 ACTION_SEND 而不是 SAF：平板使用者要的是「丟到 Drive／檔案／其他 App」，
     * 不需要再過一層資料夾選擇；檔名仍是 `.md`，對方拿到的就是檔案。
     */
    private fun exportMarkdown(title: String, markdown: String) {
        val safeTitle = sanitizeFileName(title).ifBlank { "Flow 文件" }
        val dir = File(context.cacheDir, "shared").apply { mkdirs() }
        val file = File(dir, "$safeTitle.md")
        try {
            file.writeText(markdown, Charsets.UTF_8)
        } catch (e: Exception) {
            Log.e(TAG, "export write failed", e)
            return
        }
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
        val send = Intent(Intent.ACTION_SEND).apply {
            type = "text/markdown"
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, "$safeTitle.md")
            // 有些接收端（聊天軟體）只讀 EXTRA_TEXT；附上前 20k 字，檔案仍是完整版。
            putExtra(Intent.EXTRA_TEXT, markdown.take(20_000))
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(send, "匯出 $safeTitle.md").apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        Handler(Looper.getMainLooper()).post {
            runCatching {
                if (context !is android.app.Activity) {
                    chooser.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(chooser)
            }.onFailure { Log.e(TAG, "export chooser failed", it) }
        }
    }

    private fun sanitizeFileName(raw: String): String =
        raw.trim()
            .replace(Regex("[\\\\/:*?\"<>|\\p{Cntrl}]"), "_")
            .trim('.', ' ')
            .take(60)

    private fun FlowDocumentEntity.toJson(): JSONObject = JSONObject()
        .put("id", id)
        .put("title", title)
        .put("markdown", markdown)
        .put("version", version)
        .put("updatedAt", updatedAt)

    /**
     * JS 的 `null` 經 `optString` 會變成字串 `"null"`（org.json 的 JSONObject.NULL.toString()）。
     * 不濾掉的話，「沒有錯誤」會被當成「錯誤內容是 null」——正常存檔也會顯示存檔失敗。
     */
    private fun JSONArray.optText(index: Int): String? =
        if (isNull(index)) null else optString(index).takeIf { it.isNotBlank() }

    private fun ok(): String = JSONObject().put("ok", true).toString()

    private fun err(message: String): String = JSONObject().put("error", message).toString()

    private companion object {
        const val TAG = "FlowBridge"
        const val TAG_JS = "FlowJS"
    }
}
