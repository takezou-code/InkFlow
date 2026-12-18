package com.vic.inkflow.flowshell

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File
import java.time.Instant

/**
 * Flow 編輯器的 JS ↔ Kotlin 橋（M3 JCEF 殼）。
 *
 * 與 Android 的 FlowBridge 刻意同一條 JSON-RPC 線：
 *   J：{"method": string, "args": [...]}  →  K：FlowDoc JSON／FlowDoc 陣列 JSON／{"ok": true}／{"error": string}
 *
 * 分級（D8）：低頻整體式；hot path（指針/捲動/渲染）一律不過橋。
 */
class FlowRpc(
    private val repository: JdbcFlowDocumentRepository,
    private val strokes: JdbcFlowStrokeRepository,
    private val pdfs: PdfRepository,
    private val pdfStrokes: JdbcPdfStrokeRepository,
    private val library: LibraryRepository,
    private val annotations: JdbcPdfAnnotationRepository? = null,
    private val pdfOps: PdfOps? = null,
    // 所有 RPC 的 JDBC 存取都序列化在這條連線上（見 SerialDb）。
    private val db: SerialDb
) {
    /** 書庫點開文件時由殼層接管導航。 */
    var onOpenDoc: ((id: String) -> Unit)? = null
    var onOpenSettings: (() -> Unit)? = null
    var onToggleTheme: (() -> Unit)? = null
    var onOpenAi: (() -> Unit)? = null
    var onAiText: ((String) -> Unit)? = null
    var onAiReply: ((String) -> Unit)? = null
    // webui 的 AI 寫入/套用「真正結果」通知（Android 用 Toast；桌面預設沒有消費者）。
    var onAppendResult: ((id: String, ok: Boolean, message: String) -> Unit)? = null
    var onApplyResult: ((id: String, applied: Int, failed: String, index: Int, error: String?) -> Unit)? = null
    /** 文件未存檔狀態（web 回報）：docId、dirty、時間。 */
    var onDocState: ((docId: String, dirty: Boolean, at: Long) -> Unit)? = null
    // 應用層：FlowRpc 只分派 method，規則在這些 service 裡（才測試得到）。
    private val pdfPages = PdfPageService(pdfs, pdfOps, strokes, annotations)
    private val libraryService = LibraryService(library, repository, pdfs)

    /** 殼層導航用：解析 id 是 Flow 還是 PDF。 */
    fun resolveDoc(id: String): LibraryRepository.DocTarget? = libraryService.resolveDoc(id)

    private val gson = Gson()
    private val ok: String get() = JsonObject().apply { addProperty("ok", true) }.toString()

    /**
     * 所有 JS↔Kotlin 呼叫的統一入口：記錄 method、耗時、成功/失敗，
     * 讓 ~/.inkflow/webui-debug.log 足以單獨判斷是否正常運作。
     */
    fun dispatch(request: String): String {
        val started = System.currentTimeMillis()
        val method = runCatching {
            JsonParser.parseString(request).asJsonObject.get("method")?.asString
        }.getOrNull() ?: "?"
        val result = try {
            db.io { dispatchInner(request) }
        } catch (e: Exception) {
            err("橋內部錯誤：${e.message}")
        }
        val failed = runCatching {
            val o = JsonParser.parseString(result).asJsonObject
            o.has("error") || (o.has("ok") && !o.get("ok").asBoolean)
        }.getOrDefault(false)
        DebugLog.w(
            "RPC", "$method ${System.currentTimeMillis() - started}ms ${if (failed) "FAIL" else "OK"}"
        )
        if (failed) DebugLog.w("RPC", "request=$request result=$result")
        return result
    }

    private fun dispatchInner(request: String): String {
        return try {
            val root = JsonParser.parseString(request).asJsonObject
            val method = root.get("method")?.asString ?: return err("缺少 method")
            val args = root.getAsJsonArray("args") ?: JsonArray()
            when (method) {
                "list" -> gson.toJson(repository.listAlive().map { it.toJson() })
                "create" -> repository.create(args.str(0) ?: "未命名").toJson().toString()
                "load" -> {
                    val doc = args.str(0)?.let { repository.getById(it) }
                    if (doc == null) {
                        DebugLog.w("FlowRpc", "load MISS id=${args.str(0)}")
                        err("找不到文件：${args.str(0)}")
                    } else doc.toJson().toString()
                }
                "save" -> repository.save(args.str(0) ?: "", args.str(1) ?: "").toJson().toString()
                "remove" -> {
                    val id = args.str(0) ?: ""
                    repository.remove(id)
                    strokes.deleteForDoc(id)
                    JsonObject().apply { addProperty("ok", true) }.toString()
                }
                // D10/D11 筆跡：低頻整體式，一次讀寫整份文件的手寫覆蓋層。
                "listStrokes" -> gson.toJson(strokes.listJson(args.str(0) ?: ""))
                "saveStrokes" -> {
                    strokes.replaceFromJson(
                        args.str(0) ?: "",
                        args.get(1)?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
                    )
                    JsonObject().apply { addProperty("ok", true) }.toString()
                }
                // D11 增量落庫：只動送來的筆；既有列保留 rowid（z 序）與 created_at。
                "applyStrokesDelta" -> {
                    val docId = args.str(0) ?: ""
                    strokes.upsertFromJson(
                        docId,
                        args.get(1)?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
                    )
                    strokes.deleteIds(
                        docId,
                        args.get(2)?.takeIf { it.isJsonArray }?.asJsonArray
                            ?.map { it.asString } ?: emptyList()
                    )
                    JsonObject().apply { addProperty("ok", true) }.toString()
                }
                // M4a：PDF 清單与位元組（base64；JCEF 是字串訊息制，D8 低頻整體式）。
                "listPdfs" -> gson.toJson(pdfs.list().map { it.toJson() })
                "loadPdf" -> {
                    val uri = args.str(0) ?: return err("loadPdf 缺少 uri")
                    val bytes = pdfs.loadBytes(uri)
                    JsonObject().apply {
                        addProperty("uri", uri)
                        addProperty("base64", java.util.Base64.getEncoder().encodeToString(bytes))
                    }.toString()
                }
                // M4b：PDF 手寫筆跡（低頻整體式，D8）。
                "listPdfStrokes" -> gson.toJson(pdfStrokes.listJson(args.str(0) ?: ""))
                "savePdfStrokes" -> {
                    pdfStrokes.replaceFromJson(
                        args.str(0) ?: "",
                        args.get(1)?.takeIf { it.isJsonArray }?.asJsonArray ?: JsonArray()
                    )
                    JsonObject().apply { addProperty("ok", true) }.toString()
                }
                // 自我診斷：webui 把狀態寫到檔，遠端也能讀（不必猜畫面）。
                "recordDebug" -> {
                    val msg = args.str(0) ?: ""
                    File(FlowDb.inkflowDir, "webui-debug.log")
                        .appendText("[${Instant.now()}] $msg\n")
                    JsonObject().apply { addProperty("ok", true) }.toString()
                }
                // PDF 註解（文字/形狀/螢光筆/印章/書籤/圖片）——低端整份讀寫。
                "listPdfAnnotations" -> annotations?.listJson(args.str(0) ?: "") ?: "[]"
                "savePdfAnnotations" -> {
                    annotations?.replaceAll(args.str(0) ?: "", jsonArrayArg(args, 1))
                        ?: throw FlowDocumentException("註解儲存庫未初始化")
                    ok
                }
                // PDF 頁面操作（Android PageOps 對等，PDFBox 實作）——規則在 PdfPageService。
                "pdfPageCount" -> JsonObject().apply {
                    addProperty("count", pdfPages.pageCount(args.str(0) ?: ""))
                }.toString()
                "pdfInsertPage" -> JsonObject().apply {
                    addProperty("count", pdfPages.insertPage(args.str(0) ?: "", args.get(1)?.asInt ?: 0))
                }.toString()
                "pdfInsertPageSized" -> JsonObject().apply {
                    addProperty(
                        "count",
                        pdfPages.insertPageSized(
                            args.str(0) ?: "", args.get(1)?.asInt ?: 0, args.str(2) ?: "A4"
                        )
                    )
                }.toString()
                "pdfDeletePages" -> JsonObject().apply {
                    addProperty("count", pdfPages.deletePages(args.str(0) ?: "", intArray(args, 1)))
                }.toString()
                "pdfMovePage" -> JsonObject().apply {
                    addProperty(
                        "count", pdfPages.movePage(
                            args.str(0) ?: "", args.get(1)?.asInt ?: 1, args.get(2)?.asInt ?: 1
                        )
                    )
                }.toString()
                "pdfRotatePage" -> JsonObject().apply {
                    addProperty(
                        "count", pdfPages.rotatePage(
                            args.str(0) ?: "", args.get(1)?.asInt ?: 1, args.get(2)?.asInt ?: 90
                        )
                    )
                }.toString()
                "pdfExportPages" -> JsonObject().apply {
                    addProperty(
                        "uri", pdfPages.exportPages(args.str(0) ?: "", intArray(args, 1), args.str(2))
                    )
                }.toString()
                "pdfSetPageBackground" -> {
                    pdfPages.setPageBackground(
                        args.str(0) ?: throw FlowDocumentException("缺少 uri"),
                        args.get(1)?.asInt ?: 1,
                        args.str(2) ?: "BLANK"
                    )
                    ok
                }
                "pdfExtractRegion" -> {
                    val uri = args.str(0) ?: throw FlowDocumentException("缺少 uri")
                    val page = args.get(1)?.asInt ?: 1
                    val b64 = args.str(2) ?: throw FlowDocumentException("缺少圖片")
                    val png = java.util.Base64.getDecoder().decode(b64.substringAfter("base64,"))
                    JsonObject().apply {
                        addProperty("count", pdfPages.extractRegion(uri, page, png))
                    }.toString()
                }
                "pdfExportWithInk" -> {
                    val uri = args.str(0) ?: throw FlowDocumentException("缺少 uri")
                    val exported = pdfPages.exportWithInk(uri, intArray(args, 1), args.str(2))
                    JsonObject().apply { addProperty("uri", exported) }.toString()
                }
                "pdfMerge" -> JsonObject().apply {
                    val uris = args.get(0)?.takeIf { it.isJsonArray }?.asJsonArray
                        ?.map { it.asString } ?: emptyList()
                    addProperty("uri", pdfPages.merge(uris, args.str(1)))
                }.toString()
                // 書庫主畫面（與 Android 對等）——資料動作在 LibraryService，導航回呼留在這裡。
                "libraryState" -> libraryService.stateJson()
                "libraryCreateBlankPdf" -> JsonObject().apply {
                    addProperty(
                        "id", pdfPages.createBlankPdf(
                            args.str(1) ?: "A4", args.str(0) ?: "未命名筆記", args.str(2)
                        )
                    )
                }.toString()
                "libraryCreateDoc" -> {
                    val kind = args.str(0) ?: "flow"
                    val title = args.str(1) ?: "未命名"
                    val folder = args.str(2)
                    if (kind == "pdf") {
                        // ＋PDF：開本機選檔對話框 → 複製進 ~/.inkflow/documents → 註冊到書庫。
                        runCatching {
                            val file = DesktopDialogs.pickPdfFile() ?: return err("取消")
                            JsonObject().apply {
                                addProperty("id", libraryService.createPdfDoc(file, title, folder))
                            }.toString()
                        }.getOrElse { err(it.message ?: "匯入失敗") }
                    } else {
                        runCatching {
                            JsonObject().apply {
                                addProperty("id", libraryService.createFlowDoc(kind, title, folder))
                            }.toString()
                        }.getOrElse { err(it.message ?: "建立失敗") }
                    }
                }
                "libraryRenameDoc" -> { libraryService.renameDoc(args.str(0) ?: "", args.str(1) ?: ""); ok }
                "libraryMoveDoc" -> { libraryService.moveDoc(args.str(0) ?: "", args.str(1)); ok }
                "libraryFavorite" -> {
                    libraryService.toggleFavorite(args.str(0) ?: "", args.get(1)?.asBoolean ?: false); ok
                }
                "libraryTrash" -> { libraryService.trashDoc(args.str(0) ?: ""); ok }
                "libraryRestore" -> { libraryService.restoreDoc(args.str(0) ?: ""); ok }
                "libraryPurge" -> { libraryService.purgeDoc(args.str(0) ?: ""); ok }
                "libraryPurgeAll" -> { libraryService.purgeAll(); ok }
                "libraryCreateFolder" -> runCatching {
                    libraryService.createFolder(args.str(0) ?: "新資料夾")
                }.getOrElse { err(it.message ?: "建立失敗") }
                "libraryRenameFolder" -> {
                    libraryService.renameFolder(args.str(0) ?: "", args.str(1) ?: ""); ok
                }
                "libraryDeleteFolder" -> { libraryService.deleteFolder(args.str(0) ?: ""); ok }
                "libraryMoveFolder" -> {
                    libraryService.moveFolder(args.str(0) ?: "", args.get(1)?.asBoolean ?: true); ok
                }
                "libraryMoveFolderToParent" -> {
                    libraryService.moveFolderToParent(args.str(0) ?: "", args.str(1)); ok
                }
                "libraryExportDoc" -> {
                    val id = args.str(0) ?: throw FlowDocumentException("缺少文件 id")
                    val kind = args.str(1) ?: "flow"
                    val target = DesktopDialogs.pickSaveFile()
                    if (target != null) libraryService.exportDoc(id, kind, target)
                    ok
                }
                "libraryOpenDoc" -> {
                    // 由 Main 的回呼處理：把要求寫到 debug log 並回 ok（真正的導航在殼層）。
                    val id = args.str(0) ?: ""
                    DebugLog.w("libraryOpenDoc", id)
                    onOpenDoc?.invoke(id)
                    ok
                }
                "libraryOpenSettings" -> { onOpenSettings?.invoke(); ok }
                "libraryToggleTheme" -> { onToggleTheme?.invoke(); ok }
                "libraryOpenAi" -> { onOpenAi?.invoke(); ok }
                "aiReceiveText" -> { onAiText?.invoke(args.str(0) ?: ""); ok }
                "aiReceiveReply" -> { onAiReply?.invoke(args.str(0) ?: ""); ok }
                // AI 回覆引入文件（Android AiTextImport 的 Windows 對等）。
                "aiListDocs" -> {
                    val arr = com.google.gson.JsonArray()
                    for (d in repository.listAlive()) {
                        arr.add(JsonObject().apply {
                            addProperty("id", d.id)
                            addProperty("title", d.title)
                        })
                    }
                    arr.toString()
                }
                // webui 的狀態通知：桌面墨跡 UI 與頂欄都在 webui 自己身上，原生不顯示，
                // 但必須明確回 ok，不能落入「未知 method」。
                "inkState", "flowStats", "flowReady" -> ok
                // AI 寫入/套用結果：有回呼才轉發，沒有就當通知收下（與 Android Toast 對等）。
                "appendResult" -> {
                    onAppendResult?.invoke(
                        args.str(0) ?: "", args.get(1)?.takeIf { !it.isJsonNull }?.asBoolean ?: false,
                        args.str(2) ?: ""
                    )
                    ok
                }
                "docState" -> {
                    onDocState?.invoke(
                        args.str(0) ?: "",
                        args.get(1)?.takeIf { !it.isJsonNull }?.asBoolean ?: false,
                        args.get(2)?.takeIf { !it.isJsonNull }?.asLong ?: 0L
                    )
                    ok
                }
                "applyResult" -> {
                    onApplyResult?.invoke(
                        args.str(0) ?: "", args.get(1)?.takeIf { !it.isJsonNull }?.asInt ?: 0,
                        args.str(2) ?: "[]", args.get(3)?.takeIf { !it.isJsonNull }?.asInt ?: -1,
                        args.str(4)
                    )
                    ok
                }
                // Android 是 logcat；桌面落到 webui-debug.log，語義對等。
                "log" -> {
                    DebugLog.w("JS", args.str(0) ?: "")
                    ok
                }
                // 桌面沒有 WebView 的 blob 下載問題：真的存成 .md 檔（取消＝ok）。
                "exportMarkdown" -> {
                    val target = DesktopDialogs.pickSaveFile(
                        suggestedName = markdownFileName(args.str(0)), title = "匯出 Markdown"
                    )
                    if (target != null) {
                        target.writeText(args.str(1) ?: "", Charsets.UTF_8)
                        DebugLog.w("Export", "markdown -> ${target.path}")
                    }
                    ok
                }
                "aiAppendToDoc" -> {
                    val id = args.str(0) ?: throw FlowDocumentException("缺少文件 id")
                    val text = args.str(1) ?: ""
                    val doc = repository.getById(id) ?: throw FlowDocumentException("找不到文件：$id")
                    repository.save(id, doc.markdown.trimEnd() + "\n\n" + MathMlToTex.convert(text))
                    ok
                }
                else -> err("未知 method：$method")
            }
        } catch (e: FlowDocumentException) {
            err(e.message ?: "文件操作失敗")
        } catch (e: Exception) {
            System.err.println("[FlowRpc] dispatch failed: ${e.message}")
            err("橋內部錯誤：${e.message}")
        }
    }

    private fun PdfDocumentDto.toJson() = JsonObject().apply {
        addProperty("uri", uri)
        addProperty("displayName", displayName)
        addProperty("lastOpenedAt", lastOpenedAt)
    }

    private fun FlowDocument.toJson() = JsonObject().apply {
        addProperty("id", id)
        addProperty("title", title)
        addProperty("markdown", markdown)
        addProperty("version", version)
        addProperty("updatedAt", updatedAt)
    }

    private fun err(message: String): String =
        JsonObject().apply { addProperty("error", message) }.toString()

    private fun JsonArray.str(index: Int): String? =
        get(index)?.takeIf { !it.isJsonNull }?.asString

    /** 匯出 .md 的預設檔名：去掉 Windows 不接受的字元，空標題有後備。 */
    internal fun markdownFileName(title: String?): String {
        val safe = (title ?: "").trim()
            .replace(Regex("""[\\/:*?"<>|]"""), "_")
            .ifBlank { "Flow 文件" }
        return if (safe.endsWith(".md", ignoreCase = true)) safe else "$safe.md"
    }

    /**
     * webui 有些橋呼叫傳 JSON 字串（整份註解），有些傳真正的 array，這裡都收。
     *
     * 缺欄位或格式壞掉時**必須丟例外**，不能回空陣列：呼叫端是 `replaceAll`，
     * 空陣列＝把整份文件的註解靜默清空。合法的空陣列只代表「使用者真的刪光了」，
     * 只能由送來的 `[]` 表達。
     */
    private fun jsonArrayArg(args: JsonArray, index: Int): JsonArray {
        val v = args.get(index) ?: throw FlowDocumentException("缺少註解陣列參數")
        if (v.isJsonArray) return v.asJsonArray
        if (v.isJsonPrimitive) {
            val parsed = runCatching { JsonParser.parseString(v.asString) }.getOrNull()
            if (parsed != null && parsed.isJsonArray) return parsed.asJsonArray
        }
        throw FlowDocumentException("註解陣列參數格式錯誤")
    }

    private fun intArray(args: JsonArray, index: Int): List<Int> =
        args.get(index)?.takeIf { it.isJsonArray }?.asJsonArray?.map { it.asInt } ?: emptyList()
}
