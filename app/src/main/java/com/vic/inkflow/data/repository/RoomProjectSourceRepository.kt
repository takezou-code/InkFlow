package com.vic.inkflow.data.repository

import androidx.room.withTransaction
import com.vic.inkflow.data.AppDatabase
import com.vic.inkflow.data.ProjectChunkDao
import com.vic.inkflow.data.ProjectChunkEntity
import com.vic.inkflow.data.ProjectSourceDao
import com.vic.inkflow.data.ProjectSourceEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Project 來源（上傳講義）的存取邊界。
 *
 * 與 Flow AI 訊息同一套紀律：suspend 函式自帶 withContext(IO)。
 * 資料夾刪除時來源列由 [deleteForFolders] 一併清（內部檔案由呼叫端刪）。
 */
class RoomProjectSourceRepository(
    private val db: AppDatabase,
    private val sources: ProjectSourceDao,
    private val chunks: ProjectChunkDao
) {
    suspend fun listForFolders(folderIds: List<String>): List<ProjectSourceEntity> =
        withContext(Dispatchers.IO) {
            if (folderIds.isEmpty()) emptyList() else sources.listForFolders(folderIds)
        }

    suspend fun getById(id: Long): ProjectSourceEntity? = withContext(Dispatchers.IO) {
        sources.getById(id)
    }

    suspend fun addPending(source: ProjectSourceEntity): Long = withContext(Dispatchers.IO) {
        sources.insert(source)
    }

    suspend fun markExtracting(id: Long) = withContext(Dispatchers.IO) {
        sources.updateStatus(
            id,
            ProjectSourceEntity.STATUS_EXTRACTING,
            null,
            System.currentTimeMillis()
        )
    }

    suspend fun fail(id: Long, error: String) = withContext(Dispatchers.IO) {
        sources.updateStatus(id, ProjectSourceEntity.STATUS_FAILED, error, System.currentTimeMillis())
    }

    /**
     * 抽取完成：狀態、統計與 chunks 在同一交易寫入—中途被殺不會留下
     * 「status=ready 但 chunks 是舊的」半套資料。
     */
    suspend fun completeExtraction(
        id: Long,
        status: String,
        pageCount: Int,
        charCount: Int,
        needsOcrPages: Int,
        contentHash: String,
        newChunks: List<ProjectChunkEntity>,
        clearSummary: Boolean = false
    ) = withContext(Dispatchers.IO) {
        db.withTransaction {
            val now = System.currentTimeMillis()
            chunks.deleteForSource(id)
            if (newChunks.isNotEmpty()) chunks.insertAll(newChunks)
            sources.updateExtracted(
                id,
                status,
                pageCount,
                charCount,
                needsOcrPages,
                contentHash,
                now
            )
            if (clearSummary) sources.clearSummary(id, now)
        }
    }

    suspend fun setSummary(id: Long, summary: String) = withContext(Dispatchers.IO) {
        sources.updateSummary(id, summary, System.currentTimeMillis())
    }

    /** 刪一份來源（列＋chunks 同交易）；回傳刪掉的列供呼叫端清內部檔案。 */
    suspend fun deleteSource(id: Long): ProjectSourceEntity? = withContext(Dispatchers.IO) {
        val removed = sources.getById(id)
        db.withTransaction {
            chunks.deleteForSource(id)
            sources.deleteById(id)
        }
        removed
    }

    suspend fun deleteForFolders(folderIds: List<String>) = withContext(Dispatchers.IO) {
        if (folderIds.isEmpty()) return@withContext
        db.withTransaction {
            chunks.deleteForFolders(folderIds)
            sources.deleteForFolders(folderIds)
        }
    }

    suspend fun listPending(): List<ProjectSourceEntity> = withContext(Dispatchers.IO) {
        sources.listPending()
    }

    suspend fun chunksForFolders(folderIds: List<String>): List<ProjectChunkEntity> =
        withContext(Dispatchers.IO) {
            if (folderIds.isEmpty()) emptyList() else chunks.listForFolders(folderIds)
        }

    suspend fun chunksForSource(sourceId: Long): List<ProjectChunkEntity> =
        withContext(Dispatchers.IO) { chunks.listForSource(sourceId) }
}
