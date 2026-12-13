package com.vic.inkflow.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface ProjectSourceDao {

    @Insert
    suspend fun insert(source: ProjectSourceEntity): Long

    @Query("SELECT * FROM project_sources WHERE id = :id")
    suspend fun getById(id: Long): ProjectSourceEntity?

    @Query(
        "SELECT * FROM project_sources WHERE folder_id IN (:folderIds) " +
            "ORDER BY created_at ASC, id ASC"
    )
    suspend fun listForFolders(folderIds: List<String>): List<ProjectSourceEntity>

    @Query(
        "UPDATE project_sources SET status = :status, error = :error, " +
            "updated_at = :at WHERE id = :id"
    )
    suspend fun updateStatus(id: Long, status: String, error: String?, at: Long)

    @Query(
        "UPDATE project_sources SET status = :status, page_count = :pageCount, " +
            "char_count = :charCount, needs_ocr_pages = :needsOcrPages, " +
            "content_hash = :hash, error = NULL, updated_at = :at WHERE id = :id"
    )
    suspend fun updateExtracted(
        id: Long,
        status: String,
        pageCount: Int,
        charCount: Int,
        needsOcrPages: Int,
        hash: String,
        at: Long
    )

    @Query("UPDATE project_sources SET summary_md = :summary, updated_at = :at WHERE id = :id")
    suspend fun updateSummary(id: Long, summary: String, at: Long)

    /** 內容重抽（OCR／重試）後舊摘要已不代表這份文件，清掉讓下一輪重產。 */
    @Query("UPDATE project_sources SET summary_md = NULL, updated_at = :at WHERE id = :id")
    suspend fun clearSummary(id: Long, at: Long)

    @Query("DELETE FROM project_sources WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM project_sources WHERE folder_id IN (:folderIds)")
    suspend fun deleteForFolders(folderIds: List<String>)

    /** App 重啟後續跑用的清單：還沒處理完的列。 */
    @Query(
        "SELECT * FROM project_sources WHERE status IN ('pending', 'extracting') " +
            "ORDER BY created_at ASC"
    )
    suspend fun listPending(): List<ProjectSourceEntity>
}
