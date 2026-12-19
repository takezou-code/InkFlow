package com.vic.inkflow.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.media.ExifInterface
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.vic.inkflow.data.ProjectChunkEntity
import com.vic.inkflow.data.ProjectSourceEntity
import com.vic.inkflow.data.repository.InkFlowRepositories
import com.vic.inkflow.util.PdfManager
import java.io.File
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Project 講義匯入管線：SAF Uri → 內部儲存複本 → 抽取 → 切塊 → 落庫。
 *
 * - 全部 withContext(IO)；呼叫端（UI）只 launch。
 * - 大小/頁數上限在這裡擋，超過明確 fail（列上看得到原因），不靜默截斷。
 * - status 流轉與重跑都以 DB 列為真相，App 重啟掃 pending 續跑。
 */
class ProjectIngester(
    private val context: Context,
    private val repos: InkFlowRepositories
) {
    companion object {
        const val MAX_BYTES = 100L * 1024 * 1024
        const val MAX_PAGES = 500
        const val OCR_MIN_CHARS_PER_PAGE = 50
        /** 渲染給 OCR 的長邊像素：約 A4 250dpi，字夠清楚又不會一次吃掉幾十 MB。 */
        const val OCR_RENDER_LONG_EDGE = 2_000
    }

    /** 同一份來源同時只跑一條管線（UI 連點／resume 與手動重試撞在一起時自我保護）。 */
    private val inFlight: MutableSet<Long> = java.util.Collections.synchronizedSet(mutableSetOf())

    /** 匯入完成（READY）時檢查該專案概覽是否過期、該跑就交給背景 runner。 */
    private val overviewGenerator by lazy {
        ProjectOverviewGenerator(repos, context.getSharedPreferences("inkflow_settings", 0))
    }

    private data class UriMeta(val name: String, val size: Long, val mime: String?)

    private fun queryMeta(uri: Uri): UriMeta {
        var name: String? = null
        var size = -1L
        var mime: String? = null
        runCatching { mime = context.contentResolver.getType(uri) }
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { c ->
                if (c.moveToFirst()) {
                    name = c.getString(0)
                    if (!c.isNull(1)) size = c.getLong(1)
                }
            }
        }
        return UriMeta(name ?: uri.lastPathSegment ?: "未命名", size, mime)
    }

    private fun kindOf(meta: UriMeta): String {
        val ext = meta.name.substringAfterLast('.', "").lowercase()
        return when {
            ext == "pdf" || meta.mime == "application/pdf" -> ProjectSourceEntity.KIND_PDF
            ext == "md" || ext == "markdown" -> ProjectSourceEntity.KIND_MD
            ext == "txt" || (meta.mime?.startsWith("text/") == true) -> ProjectSourceEntity.KIND_TXT
            meta.mime?.startsWith("image/") == true -> ProjectSourceEntity.KIND_IMAGE
            else -> "unknown"
        }
    }

    /** 匯入一批 Uri 到某個資料夾（= project）。逐份處理，一份失敗不擋其他份。 */
    suspend fun importUris(folderId: String, uris: List<Uri>) = withContext(Dispatchers.IO) {
        for (uri in uris) {
            runCatching { importOne(folderId, uri) }
                .onFailure { e ->
                    if (e is CancellationException) throw e
                    android.util.Log.w("ProjectIngest", "import failed: ${e.message}", e)
                }
        }
    }

    private suspend fun importOne(folderId: String, uri: Uri) {
        val meta = queryMeta(uri)
        val kind = kindOf(meta)
        val ext = meta.name.substringAfterLast('.', "").lowercase().takeIf { it.isNotBlank() }
            ?: when (kind) {
                ProjectSourceEntity.KIND_PDF -> "pdf"
                ProjectSourceEntity.KIND_MD -> "md"
                ProjectSourceEntity.KIND_IMAGE -> "jpg"
                else -> "txt"
            }
        val safeFolder = folderId.replace(Regex("[^A-Za-z0-9_-]"), "_")
        val relPath = "projects/$safeFolder/${UUID.randomUUID()}.$ext"
        val title = meta.name.substringBeforeLast('.', meta.name).ifBlank { meta.name }

        val sourceId = repos.projectSources.addPending(
            ProjectSourceEntity(
                folderId = folderId,
                title = title,
                kind = kind,
                ext = ext,
                sizeBytes = meta.size.coerceAtLeast(0),
                internalPath = relPath
            )
        )
        try {
            if (kind == "unknown") {
                repos.projectSources.fail(sourceId, "不支援的檔案類型（需要 PDF / MD / TXT / 圖片）")
                return
            }
            val dest = File(context.filesDir, relPath)
            dest.parentFile?.mkdirs()
            val copied = context.contentResolver.openInputStream(uri)?.use { input ->
                dest.outputStream().use { out -> input.copyTo(out) }
                dest.length()
            } ?: throw IllegalStateException("無法讀取檔案")
            if (copied > MAX_BYTES) {
                dest.delete()
                repos.projectSources.fail(sourceId, "檔案超過 100MB 上限")
                return
            }
            process(sourceId)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            runCatching { repos.projectSources.fail(sourceId, (e.message ?: e.javaClass.simpleName).take(200)) }
            throw e
        }
    }

    /** 重跑一列（pending/extracting 續跑、failed 重試、補做 OCR 都走這裡）。 */
    suspend fun process(sourceId: Long) = withContext(Dispatchers.IO) {
        if (!inFlight.add(sourceId)) return@withContext
        try {
            runPipeline(sourceId)
        } finally {
            inFlight.remove(sourceId)
        }
    }

    private suspend fun runPipeline(sourceId: Long) {
        val source = repos.projectSources.getById(sourceId) ?: return
        val file = File(context.filesDir, source.internalPath)
        if (!file.exists()) {
            repos.projectSources.fail(sourceId, "原始檔案遺失（內部儲存不存在）")
            return
        }
        repos.projectSources.markExtracting(sourceId)
        try {
            val (pages, needsOcrPages) = extract(source, file)
            val hash = sha256Hex(file)
            val totalChars = pages.sumOf { it.text.length }
            // 內容被改寫（例如這次 OCR 補進文字）→ 舊摘要不再代表這份文件。
            val staleSummary = source.summaryMd != null && source.charCount != totalChars
            if (totalChars == 0) {
                repos.projectSources.completeExtraction(
                    id = sourceId,
                    status = ProjectSourceEntity.STATUS_NEEDS_OCR,
                    pageCount = pages.size.coerceAtLeast(if (source.kind == ProjectSourceEntity.KIND_IMAGE) 1 else 0),
                    charCount = 0,
                    needsOcrPages = if (source.kind == ProjectSourceEntity.KIND_IMAGE) 1 else needsOcrPages,
                    contentHash = hash,
                    newChunks = emptyList(),
                    clearSummary = staleSummary
                )
                return
            }
            val drafts = ProjectChunks.chunk(pages)
            val entities = drafts.mapIndexed { idx, d ->
                ProjectChunkEntity(
                    sourceId = sourceId,
                    folderId = source.folderId,
                    chunkIndex = idx,
                    pageStart = d.pageStart,
                    pageEnd = d.pageEnd,
                    heading = d.heading,
                    text = d.text,
                    charCount = d.text.length
                )
            }
            repos.projectSources.completeExtraction(
                id = sourceId,
                status = ProjectSourceEntity.STATUS_READY,
                pageCount = pages.size,
                charCount = totalChars,
                needsOcrPages = needsOcrPages,
                contentHash = hash,
                newChunks = entities,
                clearSummary = staleSummary
            )
            // 來源集合變了 → 概覽過期。觸發點放在管線完成這裡（而不是等使用者回到
            // 書庫畫面）：人不在書庫、甚至 App 重啟後 resumePending 續跑完成，概覽
            // 都會在背景接著補。已在跑時 runner.start 是 no-op，多份完成也不重複。
            ProjectOverviewRunner.autoStartIfStale(source.folderId, overviewGenerator)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            repos.projectSources.fail(sourceId, (e.message ?: e.javaClass.simpleName).take(200))
        }
    }

    /** App 啟動時呼叫：把上次被中斷的 pending/extracting 續跑完。 */
    suspend fun resumePending() = withContext(Dispatchers.IO) {
        val pending = repos.projectSources.listPending()
        for (s in pending) {
            try {
                process(s.id)
            } catch (e: CancellationException) {
                throw e
            }
        }
    }

    /** 刪一份來源（DB 列＋chunks＋內部檔案）。 */
    suspend fun deleteSource(sourceId: Long) = withContext(Dispatchers.IO) {
        val removed = repos.projectSources.deleteSource(sourceId)
        removed?.internalPath?.let { rel ->
            runCatching { File(context.filesDir, rel).delete() }
        }
    }

    private data class Extracted(val pages: List<PageText>, val needsOcrPages: Int)

    /**
     * 取文字層；文字不足的頁（含整張圖片）再用 ML Kit 中文 OCR 補。
     *
     * OCR 失敗不讓整份匯入失敗：保留原本的文字層、needs_ocr_pages 照實記，
     * 使用者之後可以再按一次「OCR」。
     */
    private suspend fun extract(source: ProjectSourceEntity, file: File): Extracted {
        val textLayer = when (source.kind) {
            ProjectSourceEntity.KIND_PDF -> extractPdf(file)
            ProjectSourceEntity.KIND_IMAGE -> listOf(PageText(1, ""))
            else -> listOf(PageText(1, withContext(Dispatchers.IO) { decodeText(file.readBytes()) }))
        }
        val deficient = ProjectOcr.pagesNeedingOcr(textLayer, OCR_MIN_CHARS_PER_PAGE)
        if (deficient.isEmpty()) return Extracted(textLayer, 0)
        val recognized = try {
            ocrPages(source, file, deficient)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            android.util.Log.w("ProjectIngest", "OCR failed: ${e.message}", e)
            emptyMap()
        }
        val merged = ProjectOcr.mergeRecognized(textLayer, recognized)
        return Extracted(
            pages = merged,
            needsOcrPages = ProjectOcr.pagesNeedingOcr(merged, OCR_MIN_CHARS_PER_PAGE).size
        )
    }

    private suspend fun ocrPages(
        source: ProjectSourceEntity,
        file: File,
        pages: List<Int>
    ): Map<Int, String> {
        val engine = MlKitOcrEngine()
        try {
            return when (source.kind) {
                ProjectSourceEntity.KIND_PDF -> ocrPdfPages(file, pages, engine)
                ProjectSourceEntity.KIND_IMAGE -> {
                    val bitmap = decodeImage(file) ?: return emptyMap()
                    try {
                        mapOf(1 to engine.recognize(bitmap))
                    } finally {
                        bitmap.recycle()
                    }
                }
                else -> emptyMap()
            }
        } finally {
            engine.close()
        }
    }

    private suspend fun ocrPdfPages(
        file: File,
        pages: List<Int>,
        engine: MlKitOcrEngine
    ): Map<Int, String> {
        val wanted = pages.toHashSet()
        val out = HashMap<Int, String>()
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            // PdfRenderer 只認得「可列印」的 PDF；加密或壞檔會丟例外，交給呼叫端保留文字層。
            PdfRenderer(pfd).use { renderer ->
                for (index in 0 until renderer.pageCount) {
                    val pageNo = index + 1
                    if (pageNo !in wanted) continue
                    renderer.openPage(index).use { page ->
                        // PDF 頁寬高是 72dpi 的「點」，必須放大到長邊上限，否則 OCR 看不清小字。
                        val (width, height) = ProjectOcr.renderSize(
                            page.width,
                            page.height,
                            OCR_RENDER_LONG_EDGE
                        )
                        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
                        // PDF 頁面預設透明，先鋪白底才不會把黑字認成一片黑。
                        bitmap.eraseColor(Color.WHITE)
                        page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
                        try {
                            out[pageNo] = engine.recognize(bitmap)
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }
        }
        return out
    }

    /** 圖片先縮到 OCR 需要的尺寸（inSampleSize＋等比縮放），再依 EXIF 轉正。 */
    private fun decodeImage(file: File): Bitmap? {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null
        val (targetW, targetH) =
            ProjectOcr.fitWithin(bounds.outWidth, bounds.outHeight, OCR_RENDER_LONG_EDGE)
        val options = BitmapFactory.Options().apply {
            inSampleSize =
                ProjectOcr.sampleSizeFor(bounds.outWidth, bounds.outHeight, targetW, targetH)
        }
        var bitmap = BitmapFactory.decodeFile(file.absolutePath, options) ?: return null
        if (maxOf(bitmap.width, bitmap.height) > OCR_RENDER_LONG_EDGE) {
            val (w, h) = ProjectOcr.fitWithin(bitmap.width, bitmap.height, OCR_RENDER_LONG_EDGE)
            val scaled = Bitmap.createScaledBitmap(bitmap, w, h, true)
            if (scaled !== bitmap) {
                bitmap.recycle()
                bitmap = scaled
            }
        }
        val upright = applyExifRotation(file, bitmap)
        if (upright !== bitmap) bitmap.recycle()
        return upright
    }

    private fun applyExifRotation(file: File, bitmap: Bitmap): Bitmap {
        val orientation = runCatching {
            ExifInterface(file.absolutePath)
                .getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        }.getOrDefault(ExifInterface.ORIENTATION_NORMAL)
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.postScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.postScale(1f, -1f)
            ExifInterface.ORIENTATION_TRANSPOSE -> {
                matrix.postRotate(90f)
                matrix.postScale(-1f, 1f)
            }
            ExifInterface.ORIENTATION_TRANSVERSE -> {
                matrix.postRotate(270f)
                matrix.postScale(-1f, 1f)
            }
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun extractPdf(file: File): List<PageText> {
        val pages = ArrayList<PageText>()
        PDDocument.load(file, PdfManager.pdfMemoryUsage()).use { doc ->
            val total = doc.numberOfPages
            require(total <= MAX_PAGES) { "超過 $MAX_PAGES 頁上限（共 $total 頁）" }
            val stripper = PDFTextStripper()
            stripper.sortByPosition = true
            for (i in 1..total) {
                stripper.startPage = i
                stripper.endPage = i
                pages += PageText(i, stripper.getText(doc))
            }
        }
        return pages
    }

    private fun decodeText(bytes: ByteArray): String {
        for (charsetName in listOf("UTF-8", "GB18030", "Big5")) {
            try {
                val decoder = java.nio.charset.Charset.forName(charsetName).newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                return decoder.decode(ByteBuffer.wrap(bytes)).toString()
            } catch (_: CharacterCodingException) {
                continue
            } catch (_: Exception) {
                continue
            }
        }
        return String(bytes, StandardCharsets.UTF_8)
    }

    private fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buf)
                if (n <= 0) break
                digest.update(buf, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }.take(32)
    }
}
