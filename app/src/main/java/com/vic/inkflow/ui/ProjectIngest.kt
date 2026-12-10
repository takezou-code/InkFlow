package com.vic.inkflow.ui

import android.content.Context
import android.net.Uri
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

    /** 重跑一列（pending/extracting 續跑、failed 重試都走這裡）。 */
    suspend fun process(sourceId: Long) = withContext(Dispatchers.IO) {
        val source = repos.projectSources.getById(sourceId) ?: return@withContext
        val file = File(context.filesDir, source.internalPath)
        if (!file.exists()) {
            repos.projectSources.fail(sourceId, "原始檔案遺失（內部儲存不存在）")
            return@withContext
        }
        repos.projectSources.markExtracting(sourceId)
        try {
            val (pages, needsOcrPages) = extract(source, file)
            val hash = sha256Hex(file)
            val totalChars = pages.sumOf { it.text.length }
            if (totalChars == 0) {
                repos.projectSources.completeExtraction(
                    id = sourceId,
                    status = ProjectSourceEntity.STATUS_NEEDS_OCR,
                    pageCount = pages.size.coerceAtLeast(if (source.kind == ProjectSourceEntity.KIND_IMAGE) 1 else 0),
                    charCount = 0,
                    needsOcrPages = if (source.kind == ProjectSourceEntity.KIND_IMAGE) 1 else needsOcrPages,
                    contentHash = hash,
                    newChunks = emptyList()
                )
                return@withContext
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
                newChunks = entities
            )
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

    private fun extract(source: ProjectSourceEntity, file: File): Extracted = when (source.kind) {
        ProjectSourceEntity.KIND_PDF -> extractPdf(file)
        ProjectSourceEntity.KIND_IMAGE -> Extracted(emptyList(), 1) // M4 OCR
        else -> Extracted(listOf(PageText(1, decodeText(file.readBytes()))), 0)
    }

    private fun extractPdf(file: File): Extracted {
        val pages = ArrayList<PageText>()
        var needsOcr = 0
        PDDocument.load(file, PdfManager.pdfMemoryUsage()).use { doc ->
            val total = doc.numberOfPages
            require(total <= MAX_PAGES) { "超過 $MAX_PAGES 頁上限（共 $total 頁）" }
            val stripper = PDFTextStripper()
            stripper.sortByPosition = true
            for (i in 1..total) {
                stripper.startPage = i
                stripper.endPage = i
                val text = stripper.getText(doc)
                if (text.trim().length < OCR_MIN_CHARS_PER_PAGE) needsOcr++
                pages += PageText(i, text)
            }
        }
        return Extracted(pages, needsOcr)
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
