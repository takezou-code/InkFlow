package com.vic.inkflow.flowshell

import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser

/**
 * PDF 頁面操作的應用層。
 *
 * `FlowRpc` 只負責 method 分派與參數解析；紙張尺寸、頁面背景註解的合併規則、
 * 匯出（含墨跡與註解）等業務邏輯集中在這裡，才測試得到。
 */
class PdfPageService(
    private val pdfs: PdfRepository,
    private val pdfOps: PdfOps?,
    private val strokes: JdbcFlowStrokeRepository,
    private val annotations: JdbcPdfAnnotationRepository?
) {

    fun pageCount(uri: String): Int = pdfOps?.pageCount(uri) ?: 0

    fun insertPage(uri: String, after: Int): Int = pdfOps?.insertBlankPage(uri, after) ?: 0

    fun insertPageSized(uri: String, after: Int, paper: String): Int {
        val (width, height) = paperSize(paper)
        return pdfOps?.insertBlankPageSized(uri, after, width, height) ?: 0
    }

    fun deletePages(uri: String, pages: List<Int>): Int = pdfOps?.deletePages(uri, pages) ?: 0

    fun movePage(uri: String, from: Int, to: Int): Int = pdfOps?.movePage(uri, from, to) ?: 0

    fun rotatePage(uri: String, page: Int, degrees: Int): Int =
        pdfOps?.rotatePage(uri, page, degrees) ?: 0

    fun exportPages(uri: String, pages: List<Int>, displayName: String?): String =
        pdfOps?.exportPages(uri, pages, displayName)
            ?: throw FlowDocumentException("PDF 操作未初始化")

    /**
     * 設定頁面背景：同一頁的舊背景註解先移除，再插入一筆 `background`。
     * 其他種類的註解原樣保留（順序不變）。
     */
    fun setPageBackground(uri: String, page: Int, style: String) {
        val list = JsonParser.parseString(annotations?.listJson(uri) ?: "[]").asJsonArray
        val kept = JsonArray()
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
    }

    fun extractRegion(uri: String, page: Int, png: ByteArray): Int =
        pdfOps?.insertImagePage(uri, page, png) ?: 0

    fun exportWithInk(uri: String, pages: List<Int>, displayName: String?): String {
        val ann = JsonParser.parseString(annotations?.listJson(uri) ?: "[]").asJsonArray
        return pdfOps?.exportWithInk(uri, pages, strokes.listJson(uri), ann, displayName)
            ?: throw FlowDocumentException("PDF 操作未初始化")
    }

    fun merge(uris: List<String>, displayName: String?): String =
        pdfOps?.mergePdfs(uris, displayName)
            ?: throw FlowDocumentException("PDF 操作未初始化")

    fun createBlankPdf(paper: String, title: String, folderId: String?): String =
        pdfOps?.createBlankPdf(paper, title, folderId)
            ?: throw FlowDocumentException("PDF 操作未初始化")

    companion object {
        /** 與 Android NewDocPaperSizeDialog 相同的三種尺寸（pt）。 */
        fun paperSize(paper: String): Pair<Float, Float> = when (paper.uppercase()) {
            "A5" -> 420f to 595f
            "LETTER" -> 612f to 792f
            else -> 595f to 842f
        }
    }
}
