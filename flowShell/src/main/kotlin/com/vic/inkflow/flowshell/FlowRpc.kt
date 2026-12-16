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
    private val pdfOps: PdfOps? = null
) {
    /** 書庫點開文件時由殼層接管導航。 */
    var onOpenDoc: ((id: String) -> Unit)? = null
    var onOpenSettings: (() -> Unit)? = null
    var onToggleTheme: (() -> Unit)? = null
    var onOpenAi: (() -> Unit)? = null
    var onAiText: ((String) -> Unit)? = null
    var onAiReply: ((String) -> Unit)? = null
    val libraryRepo: LibraryRepository get() = library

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
        val result = dispatchInner(request)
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
                // PDF 頁面操作（Android PageOps 對等，PDFBox 實作）。
                "pdfPageCount" -> JsonObject().apply {
                    addProperty("count", pdfOps?.pageCount(args.str(0) ?: "") ?: 0)
                }.toString()
                "pdfInsertPage" -> JsonObject().apply {
                    addProperty(
                        "count", pdfOps?.insertBlankPage(args.str(0) ?: "", args.get(1)?.asInt ?: 0) ?: 0
                    )
                }.toString()
                "pdfInsertPageSized" -> {
                    val paper = args.str(2) ?: "A4"
                    val size = when (paper.uppercase()) {
                        "A5" -> 420f to 595f
                        "LETTER" -> 612f to 792f
                        else -> 595f to 842f
                    }
                    JsonObject().apply {
                        addProperty(
                            "count", pdfOps?.insertBlankPageSized(
                                args.str(0) ?: "", args.get(1)?.asInt ?: 0, size.first, size.second
                            ) ?: 0
                        )
                    }.toString()
                }
                "pdfDeletePages" -> JsonObject().apply {
                    addProperty(
                        "count", pdfOps?.deletePages(args.str(0) ?: "", intArray(args, 1)) ?: 0
                    )
                }.toString()
                "pdfMovePage" -> JsonObject().apply {
                    addProperty(
                        "count", pdfOps?.movePage(
                            args.str(0) ?: "", args.get(1)?.asInt ?: 1, args.get(2)?.asInt ?: 1
                        ) ?: 0
                    )
                }.toString()
                "pdfRotatePage" -> JsonObject().apply {
                    addProperty(
                        "count", pdfOps?.rotatePage(
                            args.str(0) ?: "", args.get(1)?.asInt ?: 1, args.get(2)?.asInt ?: 90
                        ) ?: 0
                    )
                }.toString()
                "pdfExportPages" -> JsonObject().apply {
                    addProperty(
                        "uri", pdfOps?.exportPages(args.str(0) ?: "", intArray(args, 1), args.str(2))
                            ?: throw FlowDocumentException("PDF 操作未初始化")
                    )
                }.toString()
                "pdfSetPageBackground" -> {
                    val uri = args.str(0) ?: throw FlowDocumentException("缺少 uri")
                    val page = args.get(1)?.asInt ?: 1
                    val style = args.str(2) ?: "BLANK"
                    val list = JsonParser.parseString(annotations?.listJson(uri) ?: "[]").asJsonArray
                    val kept = com.google.gson.JsonArray()
                    for (el in list) {
                        val o = el.asJsonObject
                        if (o.get("kind")?.asString == "background" && o.get("page")?.asInt == page) continue
                        kept.add(o)
                    }
                    kept.add(JsonObject().apply {
                        addProperty("id", "bg-$page")
                        addProperty("page", page)
                        addProperty("kind", "background")
                        add("data", JsonObject().apply { addProperty("style", style) })
                    })
                    annotations?.replaceAll(uri, kept)
                    ok
                }
                "pdfExtractRegion" -> {
                    val uri = args.str(0) ?: throw FlowDocumentException("缺少 uri")
                    val page = args.get(1)?.asInt ?: 1
                    val b64 = args.str(2) ?: throw FlowDocumentException("缺少圖片")
                    val png = java.util.Base64.getDecoder().decode(b64.substringAfter("base64,"))
                    JsonObject().apply {
                        addProperty("count", pdfOps?.insertImagePage(uri, page, png) ?: 0)
                    }.toString()
                }
                "pdfExportWithInk" -> {
                    val uri = args.str(0) ?: throw FlowDocumentException("缺少 uri")
                    val pages = intArray(args, 1)
                    val exported = pdfOps?.exportWithInk(
                        uri, pages, strokes.listJson(uri),
                        JsonParser.parseString(annotations?.listJson(uri) ?: "[]").asJsonArray,
                        args.str(2)
                    ) ?: throw FlowDocumentException("PDF 操作未初始化")
                    JsonObject().apply { addProperty("uri", exported) }.toString()
                }
                "pdfMerge" -> JsonObject().apply {
                    val uris = args.get(0)?.takeIf { it.isJsonArray }?.asJsonArray
                        ?.map { it.asString } ?: emptyList()
                    addProperty(
                        "uri", pdfOps?.mergePdfs(uris, args.str(1))
                            ?: throw FlowDocumentException("PDF 操作未初始化")
                    )
                }.toString()
                // 書庫主畫面（與 Android 對等）
                "libraryState" -> JsonParser.parseString(library.stateJson()).asJsonObject.toString()
                "libraryCreateBlankPdf" -> {
                    val title = args.str(0) ?: "未命名筆記"
                    val paper = args.str(1) ?: "A4"
                    val folder = args.str(2)
                    val r = JsonObject().apply {
                        addProperty(
                            "id", pdfOps?.createBlankPdf(paper, title, folder)
                                ?: throw FlowDocumentException("PDF 操作未初始化")
                        )
                    }
                    r.toString()
                }
                "libraryCreateDoc" -> {
                    val kind = args.str(0) ?: "flow"
                    val title = args.str(1) ?: "未命名"
                    val folder = args.str(2)
                    if (kind == "pdf") {
                        // ＋PDF：開本機選檔對話框 → 複製進 ~/.inkflow/documents → 註冊到書庫。
                        runCatching {
                            val file = pickPdfFile() ?: return err("取消")
                            val dto = pdfs.importFile(file, title, folder)
                            JsonObject().apply { addProperty("id", dto.uri) }.toString()
                        }.getOrElse { err(it.message ?: "匯入失敗") }
                    } else {
                        runCatching {
                            JsonObject().apply { addProperty("id", library.createDoc(kind, title, folder)) }.toString()
                        }.getOrElse { err(it.message ?: "建立失敗") }
                    }
                }
                "libraryRenameDoc" -> { library.renameDoc(args.str(0) ?: "", args.str(1) ?: ""); ok }
                "libraryMoveDoc" -> { library.moveDoc(args.str(0) ?: "", args.str(1)); ok }
                "libraryFavorite" -> { library.toggleFavorite(args.str(0) ?: "", args.get(1)?.asBoolean ?: false); ok }
                "libraryTrash" -> { library.trashDoc(args.str(0) ?: ""); ok }
                "libraryRestore" -> { library.restoreDoc(args.str(0) ?: ""); ok }
                "libraryPurge" -> { library.purgeDoc(args.str(0) ?: ""); ok }
                "libraryPurgeAll" -> { library.purgeAll(); ok }
                "libraryCreateFolder" -> runCatching {
                    JsonObject().apply {
                        addProperty("id", library.createFolder(args.str(0) ?: "新資料夾"))
                        addProperty("name", args.str(0) ?: "新資料夾")
                        addProperty("sortOrder", 0); addProperty("color", "#7c8cff")
                    }.toString()
                }.getOrElse { err(it.message ?: "建立失敗") }
                "libraryRenameFolder" -> { library.renameFolder(args.str(0) ?: "", args.str(1) ?: ""); ok }
                "libraryDeleteFolder" -> { library.deleteFolder(args.str(0) ?: ""); ok }
                "libraryMoveFolder" -> { library.moveFolder(args.str(0) ?: "", args.get(1)?.asBoolean ?: true); ok }
                "libraryMoveFolderToParent" -> {
                    library.moveFolderToParent(args.str(0) ?: "", args.str(1)); ok
                }
                "libraryExportDoc" -> {
                    val id = args.str(0) ?: throw FlowDocumentException("缺少文件 id")
                    val kind = args.str(1) ?: "flow"
                    val target = pickSaveFile()
                    if (target != null) {
                        if (kind == "pdf") pdfs.resolveFile(id).copyTo(target, overwrite = true)
                        else target.writeText(repository.getById(id)?.markdown ?: "")
                        DebugLog.w("libraryExportDoc", "$id -> ${target.path}")
                    }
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

    /** 必須在 EDT 開 Swing 選檔對話框；JCEF 的 JS 橋呼叫發生在非 EDT。 */
    private fun pickPdfFile(): File? {
        var chosen: File? = null
        val show = Runnable {
            val chooser = javax.swing.JFileChooser().apply {
                dialogTitle = "選擇要匯入的 PDF"
                fileSelectionMode = javax.swing.JFileChooser.FILES_ONLY
                fileFilter = javax.swing.filechooser.FileNameExtensionFilter("PDF 檔案 (*.pdf)", "pdf")
                isMultiSelectionEnabled = false
            }
            if (chooser.showOpenDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                chosen = chooser.selectedFile
            }
        }
        if (javax.swing.SwingUtilities.isEventDispatchThread()) show.run()
        else javax.swing.SwingUtilities.invokeAndWait(show)
        return chosen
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

    /** 必須在 EDT 開存檔對話框；JCEF 橋呼叫不在 EDT。 */
    private fun pickSaveFile(): java.io.File? {
        var chosen: java.io.File? = null
        val show = Runnable {
            val chooser = javax.swing.JFileChooser().apply { dialogTitle = "匯出／分享文件" }
            if (chooser.showSaveDialog(null) == javax.swing.JFileChooser.APPROVE_OPTION) {
                chosen = chooser.selectedFile
            }
        }
        if (javax.swing.SwingUtilities.isEventDispatchThread()) show.run()
        else javax.swing.SwingUtilities.invokeAndWait(show)
        return chosen
    }

    /** webui 有些橋呼叫傳 JSON 字串（整份註解），有些傳真正的 array，這裡都收。 */
    private fun jsonArrayArg(args: JsonArray, index: Int): JsonArray {
        val v = args.get(index) ?: return JsonArray()
        if (v.isJsonArray) return v.asJsonArray
        if (v.isJsonPrimitive) {
            runCatching { return JsonParser.parseString(v.asString).asJsonArray }
        }
        return JsonArray()
    }

    private fun intArray(args: JsonArray, index: Int): List<Int> =
        args.get(index)?.takeIf { it.isJsonArray }?.asJsonArray?.map { it.asInt } ?: emptyList()
}
