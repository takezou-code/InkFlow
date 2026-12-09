package com.vic.inkflow.data.repository

import com.vic.inkflow.data.AppDatabase
import com.vic.inkflow.data.FlowDocumentDao
import com.vic.inkflow.data.FlowDocumentEntity
import com.vic.inkflow.data.MergeVersion
import androidx.room.withTransaction
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext

/**
 * Flow 文件（Markdown+LaTeX 單一真相）的 Local-only 存取邊界。
 *
 * Flow v1 無跨端同步（D4）：不進 `documents`、不進同步/備份路徑；
 * `version`+1／`versionNonce` 換新僅為 M5 前置（spec §7 保存語義）。
 * 但 Flow 文件**進本機書庫**：資料夾／收藏／垃圾桶（v38），刪除是墓碑，
 * 永久刪除才連 `flow_strokes` 一起清。
 * 介面刻意只留在 app 模組（:shared 不放資料層，A1）。
 *
 * 執行緒自保：所有 suspend 函式自行 withContext(IO)（資料層紀律），呼叫端不必記得換執行緒。
 */
class RoomFlowDocumentRepository(
    private val db: AppDatabase,
    private val dao: FlowDocumentDao
) {

    fun observeAlive(): Flow<List<FlowDocumentEntity>> = dao.observeAlive()

    fun observeTrashed(): Flow<List<FlowDocumentEntity>> = dao.observeTrashed()

    suspend fun getAliveSync(): List<FlowDocumentEntity> = withContext(Dispatchers.IO) { dao.getAliveSync() }

    suspend fun getTrashedSync(): List<FlowDocumentEntity> = withContext(Dispatchers.IO) { dao.getTrashedSync() }

    suspend fun getById(id: String): FlowDocumentEntity? = withContext(Dispatchers.IO) { dao.getById(id) }

    suspend fun setFavorite(id: String, isFavorite: Boolean) = withContext(Dispatchers.IO) {
        if (dao.updateFavoriteStatus(id, isFavorite) == 0) {
            throw FlowDocumentException("找不到文件：$id（可能已刪除）")
        }
    }

    suspend fun setPinned(id: String, pinned: Boolean) = withContext(Dispatchers.IO) {
        if (dao.setPinned(id, pinned) == 0) {
            throw FlowDocumentException("找不到文件：$id（可能已刪除）")
        }
    }

    suspend fun moveToFolder(id: String, folderId: String?) = withContext(Dispatchers.IO) {
        if (dao.updateFolder(id, folderId) == 0) {
            throw FlowDocumentException("找不到文件：$id（可能已刪除）")
        }
    }

    /** 刪資料夾時把底下 Flow 文件的 folder_id 清成 NULL（不刪文件）。 */
    suspend fun clearFolderAssignmentsInFolders(folderIds: List<String>) = withContext(Dispatchers.IO) {
        if (folderIds.isNotEmpty()) dao.clearFolderAssignmentsInFolders(folderIds)
    }

    suspend fun restore(id: String) = withContext(Dispatchers.IO) {
        if (dao.restore(id, System.currentTimeMillis()) == 0) {
            throw FlowDocumentException("找不到文件：$id（可能已刪除）")
        }
    }

    suspend fun getExpired(cutoff: Long): List<FlowDocumentEntity> =
        withContext(Dispatchers.IO) { dao.getExpiredTrashed(cutoff) }

    /** 永久刪除：文件列與其手寫筆跡一起清掉（同一個交易，不留孤兒）。 */
    suspend fun purge(id: String) = withContext(Dispatchers.IO) {
        db.withTransaction {
            db.flowStrokeDao().deleteAll(id)
            dao.deleteRow(id)
        }
        Unit
    }

    suspend fun create(title: String): FlowDocumentEntity = withContext(Dispatchers.IO) {
        val doc = FlowDocumentEntity(
            title = title.trim().ifEmpty { "未命名" },
            markdown = "",
            versionNonce = MergeVersion.nextNonce()
        )
        dao.upsert(doc)
        doc
    }

    /**
     * 存檔：8MB 上限（字元數，與 DB CHECK(length(markdown) <= 8388608) 完全一致，先擋再寫，錯誤訊息給 JS 端直接顯示）；
     * `version = version + 1` 在 SQL 內原子前進，nonce 重新產生。
     *
     * @throws FlowDocumentException 文件不存在（墓碑/不存在）或超過大小上限
     */
    suspend fun save(id: String, markdown: String): FlowDocumentEntity = withContext(Dispatchers.IO) {
        if (markdown.length > MAX_MARKDOWN_CHARS) {
            throw FlowDocumentException("文件超過 8MB 上限，此次未寫入。請先下載 .md 備份。")
        }
        val now = System.currentTimeMillis()
        val updated = dao.saveMarkdown(id, markdown, now, MergeVersion.nextNonce())
        if (updated == 0) throw FlowDocumentException("找不到文件：$id（可能已刪除）")
        dao.getById(id) ?: throw FlowDocumentException("找不到文件：$id（可能已刪除）")
    }

    suspend fun rename(id: String, title: String): FlowDocumentEntity = withContext(Dispatchers.IO) {
        val updated = dao.rename(id, title.trim().ifEmpty { "未命名" }, System.currentTimeMillis())
        if (updated == 0) throw FlowDocumentException("找不到文件：$id（可能已刪除）")
        dao.getById(id) ?: throw FlowDocumentException("找不到文件：$id（可能已刪除）")
    }

    suspend fun remove(id: String) = withContext(Dispatchers.IO) {
        val ts = System.currentTimeMillis()
        if (dao.tombstone(id, ts) == 0) throw FlowDocumentException("找不到文件：$id（可能已刪除）")
    }

    companion object {
        /** 與 DB CHECK(length(markdown) <= 8388608) 一致（字元數）。 */
        const val MAX_MARKDOWN_CHARS = 8 * 1024 * 1024
    }
}

class FlowDocumentException(message: String) : Exception(message)
