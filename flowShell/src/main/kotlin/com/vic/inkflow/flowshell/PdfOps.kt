package com.vic.inkflow.flowshell

import org.apache.pdfbox.Loader
import org.apache.pdfbox.pdmodel.PDDocument
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import org.apache.pdfbox.pdmodel.PDPage
import org.apache.pdfbox.pdmodel.PDPageContentStream
import org.apache.pdfbox.pdmodel.PDPageContentStream.AppendMode
import org.apache.pdfbox.pdmodel.common.PDRectangle
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject
import org.apache.pdfbox.pdmodel.font.PDType1Font
import org.apache.pdfbox.pdmodel.font.Standard14Fonts
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * PDF 頁面操作（Android PageOps 的 Windows 對等，用 PDFBox 3：legacy 已用同版、離線可用）。
 * 全部走「讀→改→寫回原檔」；已有 ink/註解用歸一化頁碼+uri，頁碼變動時由 webui 重新載入。
 */
class PdfOps(private val pdfs: PdfRepository) {

    fun pageCount(uri: String): Int = Loader.loadPDF(pdfs.resolveFile(uri)).use { it.numberOfPages }

    /** after=0 代表插在第一頁前；其餘為 1-based「在第 N 頁之後」。 */
    fun insertBlankPage(uri: String, after: Int): Int = mutate(uri) { doc ->
        val pages = doc.pages
        if (pages.count == 0) {
            doc.addPage(PDPage())
        } else {
            val ref = if (after in 1..pages.count) pages[after - 1] else pages[0]
            // PDPageTree.insertAfter 需要新頁已有 parentDict：先 addPage 讓它進頁樹，
            // 搬到定位後再移除「原本被附加在最後」的那一份（同一個 page 物件會出現兩次）。
            val blank = PDPage(ref.mediaBox)
            doc.addPage(blank)
            if (after <= 0) pages.insertBefore(pages[0], blank) else pages.insertAfter(ref, blank)
            if (pages.count > 1) pages.remove(pages.count - 1)
        }
    }

    fun deletePages(uri: String, pageNumbers: List<Int>): Int = mutate(uri) { doc ->
        val pages = doc.pages
        pageNumbers.distinct().sortedDescending().forEach { n ->
            if (n in 1..pages.count) pages.remove(n - 1)
        }
    }

    /** 在既有 PDF 插入指定尺寸的空白頁（Android 紙張選擇對等）。 */
    fun insertBlankPageSized(uri: String, after: Int, widthPt: Float, heightPt: Float): Int =
        mutate(uri) { doc ->
            val page = doc.importPage(PDPage(PDRectangle(widthPt, heightPt)))
            // importPage 已附加在最後；搬到定位後移除最後那份，避免重複。
            if (doc.numberOfPages > 1) {
                if (after <= 0) doc.pages.insertBefore(doc.pages[0], page)
                else if (after in 1..doc.numberOfPages) doc.pages.insertAfter(doc.pages[after - 1], page)
                doc.pages.remove(doc.pages.count() - 1)
            }
        }

    /** 建立指定紙張大小的空白 PDF（Android NewDocPaperSizeDialog 對等），並註冊進書庫。 */
    fun createBlankPdf(paper: String, title: String, folderId: String?): String {
        val (w, h) = when (paper.uppercase()) {
            "A5" -> 420f to 595f
            "LETTER" -> 612f to 792f
            else -> 595f to 842f // A4
        }
        val dir = File(FlowDb.inkflowDir, "documents").apply { mkdirs() }
        val dest = File(dir, "${java.util.UUID.randomUUID()}.pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage(PDRectangle(w, h)))
            doc.save(dest)
        }
        return pdfs.importFile(dest, title, folderId).uri
    }

    /** 1-based from → 1-based to（移動後的最終位置）。 */
    fun movePage(uri: String, from: Int, to: Int): Int = mutate(uri) { doc ->
        val pages = doc.pages
        if (from in 1..pages.count && to in 1..pages.count && from != to) {
            val page = pages[from - 1]
            pages.remove(page)
            // remove 會把 page 變成 orphan；重新 addPage 拿回 parentDict，再搬到目標位置。
            doc.addPage(page)
            val target = (to - 1).coerceIn(0, maxOf(0, pages.count - 1))
            if (target >= pages.count - 1) {
                // 已經在最後（ или 附加後又在最後），留在原地即可。
            } else pages.insertBefore(pages[target], page)
            // 移除因 addPage 附加而多出的一份（如果搬過位置的話）。
            if (target < pages.count - 1 && pages.count > 1) pages.remove(pages.count - 1)
        }
    }

    fun rotatePage(uri: String, pageNumber: Int, deltaDegrees: Int): Int = mutate(uri) { doc ->
        val pages = doc.pages
        if (pageNumber in 1..pages.count) {
            val p = pages[pageNumber - 1]
            p.setRotation((((p.rotation + deltaDegrees) % 360) + 360) % 360)
        }
    }

    /** 匯出選取頁為新 PDF，並註冊進書庫；回傳新文件的 uri。 */
    fun exportPages(uri: String, pageNumbers: List<Int>, displayName: String?): String {
        val source = pdfs.resolveFile(uri)
        val keep = pageNumbers.toSet()
        val output = File(FlowDb.inkflowDir, "documents")
        output.mkdirs()
        val dest = File(output, "${UUID.randomUUID()}.pdf")
        Loader.loadPDF(source).use { doc ->
            for (i in doc.numberOfPages downTo 1) {
                if (i !in keep) doc.pages.remove(i - 1)
            }
            doc.save(dest)
        }
        val name = displayName?.takeIf { it.isNotBlank() } ?: "選取頁面.pdf"
        return pdfs.importFile(dest, name, null).uri
    }

    /** 套索提取：把 webui 從頁面 canvas 裁出的 PNG 放進新頁（Android LassoBubble「提取」對等）。 */
    fun insertImagePage(uri: String, after: Int, png: ByteArray): Int = mutate(uri) { doc ->
        val base = if (doc.numberOfPages > 0) doc.getPage((after - 1).coerceIn(0, doc.numberOfPages - 1)) else null
        val rect = base?.mediaBox ?: PDRectangle(595f, 842f)
        val page = doc.importPage(PDPage(PDRectangle(rect.width, rect.height)))
        val img = PDImageXObject.createFromByteArray(doc, png, "lasso-region")
        PDPageContentStream(doc, page, AppendMode.APPEND, true).use { cs ->
            val scale = minOf((rect.width - 40f) / img.width, (rect.height - 40f) / img.height)
            val w = img.width * scale
            val h = img.height * scale
            cs.drawImage(img, (rect.width - w) / 2, (rect.height - h) / 2, w, h)
        }
        if (doc.numberOfPages > 1) {
            if (after <= 0) doc.pages.insertBefore(doc.pages[0], page)
            else doc.pages.insertAfter(doc.pages[after - 1], page)
            doc.pages.remove(doc.pages.count() - 1)
        }
    }

    /**
     * 向量匯出：把選取頁＋手寫筆跡＋文字註解直接畫進新 PDF（Android PdfExporter 對等）。
     * 點位是頁面歸一化 0..1；PDF 原點在左下，故 y 要反轉。
     */
    fun exportWithInk(
        uri: String,
        pageNumbers: List<Int>,
        strokesJson: JsonArray,
        annotationsJson: JsonArray,
        displayName: String?
    ): String {
        val keep = pageNumbers.toSet()
        val output = File(FlowDb.inkflowDir, "documents").apply { mkdirs() }
        val dest = File(output, "${java.util.UUID.randomUUID()}.pdf")
        Loader.loadPDF(pdfs.resolveFile(uri)).use { source ->
            PDDocument().use { target ->
                for (p in 1..source.numberOfPages) {
                    if (p !in keep) continue
                    // importPage 已把頁放進 target 頁樹，不要再 addPage。
                    target.importPage(source.getPage(p - 1))
                }
                val font = PDType1Font(Standard14Fonts.FontName.HELVETICA)
                for (p in keep) {
                    if (p > target.numberOfPages) continue
                    val page = target.getPage(p - 1)
                    val box = page.mediaBox
                    val w = box.width.toDouble()
                    val h = box.height.toDouble()
                    PDPageContentStream(target, page, AppendMode.APPEND, true).use { cs ->
                        for (el in strokesJson) {
                            val s = JsonParser.parseString(el.toString()).asJsonObject
                            if ((s.get("page")?.asInt ?: 0) != p) continue
                            val pts = s.getAsJsonArray("points") ?: continue
                            if (pts.size() < 2) continue
                            val rgb = parseColor(s.get("color")?.asString)
                            cs.setStrokingColor(rgb[0], rgb[1], rgb[2])
                            cs.setLineWidth((s.get("width")?.asDouble ?: 2.5).toFloat())
                            var first = true
                            for (pe in pts) {
                                val pt = pe.asJsonObject
                                val x = (pt.get("x")?.asDouble ?: 0.0) * w + box.lowerLeftX
                                val y = h - (pt.get("y")?.asDouble ?: 0.0) * h + box.lowerLeftY
                                if (first) { cs.moveTo(x.toFloat(), y.toFloat()); first = false }
                                else cs.lineTo(x.toFloat(), y.toFloat())
                            }
                            cs.stroke()
                        }
                        for (el in annotationsJson) {
                            val a = JsonParser.parseString(el.toString()).asJsonObject
                            if ((a.get("page")?.asInt ?: 0) != p) continue
                            if (a.get("kind")?.asString != "text") continue
                            val d = a.getAsJsonObject("data") ?: continue
                            val text = d.get("text")?.asString ?: continue
                            val x = (d.get("x")?.asDouble ?: 0.0) * w + box.lowerLeftX
                            val y = h - (d.get("y")?.asDouble ?: 0.0) * h + box.lowerLeftY
                            val rgb = parseColor(d.get("color")?.asString)
                            cs.setNonStrokingColor(rgb[0], rgb[1], rgb[2])
                            cs.beginText()
                            cs.setFont(font, (d.get("fontSize")?.asDouble ?: 16.0).toFloat())
                            cs.newLineAtOffset(x.toFloat(), y.toFloat())
                            cs.showText(text.take(200))
                            cs.endText()
                        }
                    }
                }
                target.save(dest)
            }
        }
        return pdfs.importFile(dest, displayName ?: "向量匯出.pdf", null).uri
    }

    private fun parseColor(hex: String?): FloatArray {
        val v = hex?.removePrefix("#") ?: return floatArrayOf(0f, 0f, 0f)
        if (v.length != 6) return floatArrayOf(0f, 0f, 0f)
        return floatArrayOf(
            v.substring(0, 2).toInt(16) / 255f,
            v.substring(2, 4).toInt(16) / 255f,
            v.substring(4, 6).toInt(16) / 255f
        )
    }

    /** 合併多份 PDF（Android 書庫的多檔合併順序對等）。 */
    fun mergePdfs(uris: List<String>, displayName: String?): String {
        if (uris.isEmpty()) throw FlowDocumentException("沒有要合併的 PDF")
        val output = File(FlowDb.inkflowDir, "documents")
        output.mkdirs()
        val dest = File(output, "${UUID.randomUUID()}.pdf")
        Loader.loadPDF(pdfs.resolveFile(uris[0])).use { doc ->
            for (uri in uris.drop(1)) {
                Loader.loadPDF(pdfs.resolveFile(uri)).use { other ->
                    // importPage 已把頁加進 doc 的頁樹（PDFBox 3），不要再 addPage 一次。
                    for (p in other.pages) doc.importPage(p)
                }
            }
            doc.save(dest)
        }
        return pdfs.importFile(dest, displayName?.takeIf { it.isNotBlank() } ?: "合併 PDF.pdf", null).uri
    }

    private fun mutate(uri: String, block: (PDDocument) -> Unit): Int {
        val file = pdfs.resolveFile(uri)
        val result = ByteArrayOutputStream()
        Loader.loadPDF(file).use { doc ->
            block(doc)
            doc.save(result)
        }
        // 先寫暫檔再替換，避免寫到一半壞掉原檔。
        val tmp = File(file.parentFile, "${file.name}.${System.nanoTime()}.tmp")
        tmp.writeBytes(result.toByteArray())
        // 原子替換：不能先 delete 原檔再 rename——rename 失敗或行程在兩步之間死掉，文件就沒了。
        try {
            Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
        } catch (e: IOException) {
            tmp.delete()
            throw FlowDocumentException("寫回 PDF 失敗:${file.path} (${e.message})")
        }
        DebugLog.w("PdfOps", "mutated ${file.name} size=${file.length()}")
        return Loader.loadPDF(file).use { it.numberOfPages }
    }
}
