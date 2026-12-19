package com.vic.inkflow.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import com.vic.inkflow.data.repository.InkFlowRepositories
import com.vic.inkflow.data.Document
import com.vic.inkflow.data.Folder
import com.vic.inkflow.data.TrashRetention
import com.vic.inkflow.data.TrashPurger
import com.vic.inkflow.data.TrashedDocument
import com.vic.inkflow.util.TrashSettings
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.asAndroidPath
import com.vic.inkflow.util.AndroidImageDecoder
import com.vic.inkflow.util.AndroidPdfEngine
import com.vic.inkflow.util.PageRaster
import com.vic.inkflow.util.PdfManager
import com.vic.inkflow.util.ShapeGeometry
import com.vic.inkflow.util.ShapeType
import com.vic.inkflow.util.ThumbnailCacheManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.io.File
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

private data class DocumentThumbnailEntry(
    val cacheKey: String,
    val flow: MutableStateFlow<Bitmap?>
)

class DocumentViewModel(
    private val repos: InkFlowRepositories
) : ViewModel() {

    val documents: StateFlow<List<Document>> = repos.documents.getAllDocuments()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val folders: StateFlow<List<Folder>> = repos.folders.getAllFolders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Local-only trash; hidden from [documents] by the DAO's `deletedAt IS NULL`. */
    val trashed: StateFlow<List<TrashedDocument>> = repos.trash.getTrashed()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _folderOperationMessage = MutableStateFlow<String?>(null)
    val folderOperationMessage: StateFlow<String?> = _folderOperationMessage.asStateFlow()

    private val thumbnailEntries = ConcurrentHashMap<String, DocumentThumbnailEntry>()
    private val thumbnailJobs = ConcurrentHashMap<String, Job>()
    private val thumbnailLoadSemaphore = Semaphore(permits = 2)

    fun consumeFolderOperationMessage() {
        _folderOperationMessage.value = null
    }

    fun getDocumentThumbnail(context: Context, documentUri: String): StateFlow<Bitmap?> {
        val appContext = context.applicationContext
        val cacheKey = buildThumbnailCacheKey(documentUri)
        val entry = thumbnailEntries.compute(documentUri) { _, current ->
            if (current?.cacheKey == cacheKey) {
                current
            } else {
                current?.let {
                    ThumbnailCacheManager.remove(it.cacheKey)
                    ThumbnailCacheManager.removeFromDisk(appContext, it.cacheKey)
                }
                DocumentThumbnailEntry(
                    cacheKey = cacheKey,
                    flow = MutableStateFlow(ThumbnailCacheManager.get(cacheKey))
                )
            }
        } ?: DocumentThumbnailEntry(cacheKey, MutableStateFlow(ThumbnailCacheManager.get(cacheKey)))

        if (entry.flow.value == null) {
            ensureThumbnailLoaded(appContext, documentUri, entry)
        }
        return entry.flow.asStateFlow()
    }

    fun recordOpened(uri: String, displayName: String) {
        viewModelScope.launch {
            repos.documents.upsert(Document(uri = uri, displayName = displayName))
        }
    }

    fun markDocumentOpened(uri: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repos.documents.updateLastOpenedAt(uri)
        }
    }

    /**
     * Soft delete. The row, its annotations, its thumbnail and its file all stay
     * put so [restoreFromTrash] can bring the document back untouched. This is
     * also why the library folder-delete flow keeps working unchanged: moving a
     * document to the trash is not a page operation.
     */
    fun moveToTrash(uri: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repos.trash.markDeleted(uri, System.currentTimeMillis())
        }
    }

    fun restoreFromTrash(uri: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repos.trash.restore(uri)
        }
    }

    /** Permanent delete from the trash: the pre-trash hard delete, unchanged. */
    fun purge(context: Context, uri: String) {
        val appContext = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            purgeBlocking(appContext, uri)
        }
    }

    /**
     * Purge every trashed document older than the current retention window.
     * A retention of 0 ("keep forever") is a no-op.
     */
    fun purgeExpired(
        context: Context,
        now: Long = System.currentTimeMillis(),
        retentionDays: Int = TrashSettings.retentionDays(context)
    ) {
        val appContext = context.applicationContext
        viewModelScope.launch(Dispatchers.IO) {
            val cutoff = TrashRetention.cutoffMillis(now, retentionDays) ?: return@launch
            val expired = runCatching { repos.trash.getExpired(cutoff) }.getOrDefault(emptyList())
            for (document in expired) {
                purgeBlocking(appContext, document.uri)
            }
        }
    }

    private suspend fun purgeBlocking(appContext: Context, uri: String) {
        invalidateThumbnail(appContext, uri)
        TrashPurger.purge(appContext, repos, uri)
    }

    fun updateLastPage(uri: String, pageIndex: Int) {
        viewModelScope.launch {
            repos.documents.updateLastPage(uri, pageIndex)
        }
    }

    suspend fun getLastPageIndex(uri: String): Int {
        return repos.documents.getLastPageIndex(uri) ?: 0
    }

    fun rename(uri: String, newName: String) {
        viewModelScope.launch(Dispatchers.IO) {
            repos.documents.renameDocument(uri, newName.trim().ifEmpty { "未命名筆記" })
        }
    }

    fun toggleFavorite(uri: String, isFavorite: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            repos.documents.updateFavoriteStatus(uri, isFavorite)
        }
    }

    fun createFolder(name: String, parentFolderId: String? = null) {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                // 最上層（parentFolderId == null）＝新專案；指定父層＝在該專案／資料夾底下建分類資料夾。
                if (parentFolderId != null && folders.value.none { it.id == parentFolderId }) {
                    _folderOperationMessage.value = "目標專案不存在，請重新整理後再試"
                    return@launch
                }
                val now = System.currentTimeMillis()
                val nextSortOrder = repos.folders.getNextSortOrder(parentFolderId)
                repos.folders.insert(
                    Folder(
                        id = UUID.randomUUID().toString(),
                        name = trimmed,
                        parentFolderId = parentFolderId,
                        sortOrder = nextSortOrder,
                        createdAt = now,
                        updatedAt = now
                    )
                )
            } catch (error: Throwable) {
                _folderOperationMessage.value = if (isFolderNameConflict(error)) {
                    if (parentFolderId == null) "已有同名專案" else "同一層已有相同名稱的資料夾"
                } else {
                    if (parentFolderId == null) "建立專案失敗，請稍後再試" else "建立資料夾失敗，請稍後再試"
                }
            }
        }
    }

    fun renameFolder(folderId: String, newName: String) {
        val trimmed = newName.trim()
        if (trimmed.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val isProject = folders.value.firstOrNull { it.id == folderId }?.parentFolderId == null
            try {
                repos.folders.rename(folderId, trimmed)
            } catch (error: Throwable) {
                _folderOperationMessage.value = if (isFolderNameConflict(error)) {
                    if (isProject) "已有同名專案" else "同一層已有相同名稱的資料夾"
                } else {
                    if (isProject) "重新命名專案失敗，請稍後再試" else "重新命名資料夾失敗，請稍後再試"
                }
            }
        }
    }

    fun deleteFolder(folderId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val folderIds = repos.folders.getFolderAndDescendantIds(folderId)
                if (folderIds.isEmpty()) return@launch

                repos.transaction {
                    documents.clearFolderAssignmentsInFolders(folderIds)
                    flowDocuments.clearFolderAssignmentsInFolders(folderIds)
                    // v44：刪掉的資料夾（含子資料夾）若是專案根，專案共用對話也一起清；
                    // 刪的是子資料夾（母專案還在）時清不到母專案的 scope，專案對話保留。
                    flowAiConversations.deleteFolderScopes(folderIds)
                    folders.deleteByIds(folderIds)
                }
            } catch (_: Throwable) {
                _folderOperationMessage.value = "刪除失敗，請稍後再試"
            }
        }
    }

    fun moveDocumentToFolder(uri: String, folderId: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            repos.documents.updateFolder(uri, folderId)
        }
    }

    fun moveFolder(folderId: String, moveUp: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = folders.value
            val movingFolder = current.firstOrNull { it.id == folderId } ?: return@launch
            val siblings = current
                .filter { it.parentFolderId == movingFolder.parentFolderId }
                .sortedWith(compareBy<Folder> { it.sortOrder }.thenBy { it.name.lowercase() })

            val currentIndex = siblings.indexOfFirst { it.id == folderId }
            if (currentIndex == -1) return@launch

            val targetIndex = if (moveUp) currentIndex - 1 else currentIndex + 1
            if (targetIndex !in siblings.indices) return@launch

            val reordered = siblings.toMutableList()
            val moving = reordered.removeAt(currentIndex)
            reordered.add(targetIndex, moving)

            val now = System.currentTimeMillis()
            reordered.forEachIndexed { index, folder ->
                if (folder.sortOrder != index) {
                    repos.folders.updateSortOrder(folder.id, index, now)
                }
            }
        }
    }

    fun moveFolderToParent(folderId: String, targetParentFolderId: String?) {
        viewModelScope.launch(Dispatchers.IO) {
            val current = folders.value
            val movingFolder = current.firstOrNull { it.id == folderId } ?: return@launch
            if (movingFolder.parentFolderId == targetParentFolderId) return@launch
            if (targetParentFolderId == folderId) {
                _folderOperationMessage.value = "不能移動到自己底下"
                return@launch
            }
            if (targetParentFolderId != null && current.none { it.id == targetParentFolderId }) {
                _folderOperationMessage.value = "目標專案或資料夾不存在"
                return@launch
            }
            val descendants = repos.folders.getFolderAndDescendantIds(folderId).toHashSet()
            if (targetParentFolderId != null && targetParentFolderId in descendants) {
                _folderOperationMessage.value = "不能移動到自己的子資料夾底下"
                return@launch
            }
            try {
                val nextSortOrder = repos.folders.getNextSortOrder(targetParentFolderId)
                repos.folders.moveToParent(
                    folderId = folderId,
                    parentFolderId = targetParentFolderId,
                    sortOrder = nextSortOrder,
                    updatedAt = System.currentTimeMillis()
                )
            } catch (error: Throwable) {
                _folderOperationMessage.value = if (isFolderNameConflict(error)) {
                    "目標位置已有相同名稱的資料夾"
                } else {
                    "移動失敗，請稍後再試"
                }
            }
        }
    }

    private fun isFolderNameConflict(error: Throwable): Boolean {
        val message = error.message?.lowercase() ?: return false
        return message.contains("unique") && (
            message.contains("folders.name") ||
                message.contains("index_folders_name_parentfolderid")
            )
    }

    private fun ensureThumbnailLoaded(
        context: Context,
        documentUri: String,
        entry: DocumentThumbnailEntry,
        force: Boolean = false
    ) {
        val currentJob = thumbnailJobs[documentUri]
        if (currentJob?.isActive == true) return

        thumbnailJobs[documentUri] = viewModelScope.launch(Dispatchers.IO) {
            thumbnailLoadSemaphore.withPermit {
                try {
                    val latestEntry = thumbnailEntries[documentUri]
                    if (latestEntry == null || latestEntry.cacheKey != entry.cacheKey || (!force && latestEntry.flow.value != null)) {
                        return@withPermit
                    }

                    var bitmap = ThumbnailCacheManager.loadFromDisk(context, entry.cacheKey)
                    if (bitmap == null || force) {
                        // 渲染失敗不准把 flow 洗成 null（封面會永久變空白佔位）：
                        // 留著舊圖，下次再試
                        bitmap = runCatching { renderThumbnailBitmap(context, documentUri) }
                            .onFailure { android.util.Log.e("InkFlowThumb", "render failed: $documentUri", it) }
                            .getOrNull()
                        if (bitmap != null) {
                            ThumbnailCacheManager.saveToDisk(context, entry.cacheKey, bitmap)
                        }
                    }

                    if (bitmap != null) {
                        ThumbnailCacheManager.put(entry.cacheKey, bitmap)
                        latestEntry.flow.value = bitmap
                    }
                } finally {
                    thumbnailJobs.remove(documentUri)
                }
            }
        }
    }

    private suspend fun renderThumbnailBitmap(context: Context, documentUri: String): Bitmap? {
        // PDF 層與圖片解碼走**共用的契約**（`:shared` 的 `PdfEngine`／`ImageDecoder`），
        // 平台這邊是 Android 的實作（`AndroidPdfEngine`＝PdfRenderer、
        // `AndroidImageDecoder`＝BitmapFactory）。桌面與 iOS 之後會各自實作同一個介面，
        // 這張縮圖的畫法不用再各寫一份。
        val pdfEngine = AndroidPdfEngine(context)
        val imageDecoder = AndroidImageDecoder(context)

        return try {
            val pageBox = pdfEngine.pageSize(documentUri, 0) ?: return null
            val scale = 0.35f
            val bitmapWidth = (pageBox.widthPt * scale).toInt().coerceAtLeast(1)
            val bitmapHeight = (pageBox.heightPt * scale).toInt().coerceAtLeast(1)
            // PDF 層（引擎已經填好白底與頁面）
            val pdfLayer = pdfEngine.renderPage(documentUri, 0, bitmapWidth) ?: return null
            val bitmap = pdfLayer.asAndroidBitmap()

            val canvas = android.graphics.Canvas(bitmap)
            canvas.scale(scale, scale)

            // 1. Draw Images
            val images = repos.images.getForPageSync(documentUri, 0)
            for (img in images) {
                // 縮圖只需要幾十像素，用**有上限**的解碼（原本是全尺寸解碼：
                // 一張 4000×3000 的照片是 48MB，縮圖根本用不到那麼多）。
                val bmp = imageDecoder.decode(img.uri, maxSidePx = 1024)?.asAndroidBitmap()
                if (bmp != null) {
                    canvas.drawBitmap(
                        bmp, null,
                        android.graphics.RectF(img.modelX, img.modelY, img.modelX + img.modelWidth, img.modelY + img.modelHeight),
                        android.graphics.Paint(android.graphics.Paint.FILTER_BITMAP_FLAG)
                    )
                    bmp.recycle()
                }
            }

                // 2. Draw Strokes
                val strokes = repos.strokes.getStrokesForPageSync(documentUri, 0)
                // 形狀是**描邊**的（畫布上也是描邊），自由筆是**填色**的包絡多邊形。
                //
                // 舊碼兩者共用一支「描邊」畫筆，而且自由筆畫的是自己拼的折線而不是包絡：
                // → 縮圖裡的墨是一條空心細線、高亮還被放大 3 倍描邊，
                //   跟文件完全不像（使用者回報的兩個現象同一個根因）。
                val shapePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    style = android.graphics.Paint.Style.STROKE
                    strokeCap = android.graphics.Paint.Cap.ROUND
                    strokeJoin = android.graphics.Paint.Join.ROUND
                }
                val inkPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    style = android.graphics.Paint.Style.FILL
                }
                for (swp in strokes) {
                    val isHL = swp.stroke.isHighlighter
                    // paint.alpha 會蓋掉顏色自帶的 alpha → 一般筆要把它還回去
                    val colorAlpha = swp.stroke.color ushr 24
                    val shapeType = ShapeGeometry.parseType(swp.stroke.shapeType)
                    if (shapeType != null) {
                        shapePaint.color = swp.stroke.color
                        shapePaint.strokeWidth = swp.stroke.strokeWidth
                        shapePaint.alpha = if (isHL) (255 * HIGHLIGHTER_ALPHA).toInt() else colorAlpha
                        shapePaint.xfermode = if (isHL) android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.MULTIPLY) else null
                        val r = android.graphics.RectF(swp.stroke.boundsLeft, swp.stroke.boundsTop, swp.stroke.boundsRight, swp.stroke.boundsBottom)
                        when (shapeType) {
                            ShapeType.RECT   -> canvas.drawRect(r, shapePaint)
                            ShapeType.CIRCLE -> canvas.drawOval(r, shapePaint)
                            ShapeType.LINE, ShapeType.ARROW -> if (swp.points.size >= 2) {
                                val p0 = swp.points.first(); val p1 = swp.points.last()
                                canvas.drawLine(p0.x, p0.y, p1.x, p1.y, shapePaint)
                            }
                        }
                    } else {
                        if (swp.stroke.shapeType != null) {
                            android.util.Log.w("InkFlowThumb", "unknown shapeType '${swp.stroke.shapeType}' — falling back to freehand")
                        }
                        // 自由筆：跟畫布同一份**包絡路徑**（`:shared` 的 toComposePath）、
                        // 填色而不是描邊 —— 縮圖才會跟文件長一樣。
                        val path = swp.points.toComposePath().asAndroidPath()
                        inkPaint.color = swp.stroke.color
                        inkPaint.alpha = if (isHL) (255 * HIGHLIGHTER_ALPHA).toInt() else colorAlpha
                        inkPaint.xfermode = if (isHL) android.graphics.PorterDuffXfermode(android.graphics.PorterDuff.Mode.MULTIPLY) else null
                        canvas.drawPath(path, inkPaint)
                    }
                }

                // 3. Draw Texts
                val texts = repos.texts.getForPageSync(documentUri, 0)
                val textPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                    style = android.graphics.Paint.Style.FILL
                }
                for (txt in texts) {
                    textPaint.textSize = txt.fontSize
                    textPaint.color = txt.colorArgb
                    val boxW = txt.boxWidth?.takeIf { it > 0f }
                    val lines = if (boxW != null) wrapTextLines(txt.text, txt.fontSize, boxW)
                                else txt.text.split("\n")
                    var y = txt.modelY + txt.fontSize
                    lines.forEach { line ->
                        val off = if (boxW != null)
                            textAlignOffsetModel(measureTextWidth(line, txt.fontSize), boxW, txt.alignment) else 0f
                        canvas.drawText(line, txt.modelX + off, y, textPaint)
                        y += txt.fontSize * 1.2f
                    }
                }
            bitmap
        } catch (e: Exception) {
            android.util.Log.w("InkFlowThumb", "drawing thumbnail failed for $documentUri", e)
            null
        }
    }

    private fun buildThumbnailCacheKey(documentUri: String): String {
        val parsed = Uri.parse(documentUri)
        val fileVersion = if (parsed.scheme == "file") {
            runCatching { File(parsed.path!!).lastModified() }.getOrDefault(0L)
        } else {
            0L
        }
        return "$documentUri#$fileVersion"
    }

    fun invalidateThumbnail(context: Context, documentUri: String) {
        thumbnailJobs.remove(documentUri)?.cancel()
        thumbnailEntries.remove(documentUri)?.let { entry ->
            ThumbnailCacheManager.remove(entry.cacheKey)
            ThumbnailCacheManager.removeFromDisk(context.applicationContext, entry.cacheKey)
            entry.flow.value = null
        }
    }

    fun updateThumbnail(context: Context, documentUri: String) {
        val appContext = context.applicationContext
        val entry = thumbnailEntries[documentUri]
        if (entry != null) {
            ThumbnailCacheManager.remove(entry.cacheKey)
            ThumbnailCacheManager.removeFromDisk(appContext, entry.cacheKey)
            ensureThumbnailLoaded(appContext, documentUri, entry, force = true)
        } else {
            // Even if not in memory, delete disk cache to force update next time it's loaded
            val cacheKey = buildThumbnailCacheKey(documentUri)
            ThumbnailCacheManager.removeFromDisk(appContext, cacheKey)
        }
    }
}

class DocumentViewModelFactory(
    private val repos: InkFlowRepositories
) : ViewModelProvider.Factory {
    override fun <T : ViewModel> create(modelClass: Class<T>): T {
        @Suppress("UNCHECKED_CAST")
        return DocumentViewModel(repos) as T
    }
}
