package com.vic.inkflow.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import kotlinx.coroutines.flow.Flow

@Dao
interface FlowDocumentDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(doc: FlowDocumentEntity)

    /** 書庫可見視圖（墓碑不可見）。 */
    @Query("SELECT * FROM flow_documents WHERE deleted_at IS NULL ORDER BY updated_at DESC")
    fun observeAlive(): Flow<List<FlowDocumentEntity>>

    /** 垃圾桶視圖（墓碑）。 */
    @Query("SELECT * FROM flow_documents WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC")
    fun observeTrashed(): Flow<List<FlowDocumentEntity>>

    @Query("SELECT * FROM flow_documents WHERE deleted_at IS NULL ORDER BY updated_at DESC")
    suspend fun getAliveSync(): List<FlowDocumentEntity>

    @Query("SELECT * FROM flow_documents WHERE deleted_at IS NOT NULL ORDER BY deleted_at DESC")
    suspend fun getTrashedSync(): List<FlowDocumentEntity>

    @Query("SELECT * FROM flow_documents WHERE id = :id")
    suspend fun getById(id: String): FlowDocumentEntity?

    /**
     * 存檔漏斗：`version = version + 1` 原子前進（讀 DB 當下值，與 `updateAndBump`
     * 語義一致），nonce 由呼叫端以 [MergeVersion.nextNonce] 產生。
     */
    @Query("UPDATE flow_documents SET markdown = :markdown, updated_at = :now, version = version + 1, versionNonce = :nonce WHERE id = :id AND deleted_at IS NULL")
    suspend fun saveMarkdown(id: String, markdown: String, now: Long, nonce: Int): Int

    @Query("UPDATE flow_documents SET title = :title, updated_at = :now WHERE id = :id AND deleted_at IS NULL")
    suspend fun rename(id: String, title: String, now: Long): Int

    @Query("UPDATE flow_documents SET pinned = :pinned WHERE id = :id AND deleted_at IS NULL")
    suspend fun setPinned(id: String, pinned: Boolean): Int

    @Query("UPDATE flow_documents SET folder_id = :folderId WHERE id = :id AND deleted_at IS NULL")
    suspend fun updateFolder(id: String, folderId: String?): Int

    @Query("UPDATE flow_documents SET is_favorite = :isFavorite WHERE id = :id AND deleted_at IS NULL")
    suspend fun updateFavoriteStatus(id: String, isFavorite: Boolean): Int

    /** 刪資料夾時清空底下 Flow 文件的 folder_id（不刪文件）。 */
    @Query("UPDATE flow_documents SET folder_id = NULL WHERE folder_id IN (:folderIds)")
    suspend fun clearFolderAssignmentsInFolders(folderIds: List<String>): Int

    /** 垃圾桶還原：清墓碑並把 updated_at 前進到現在，回到書庫頂端。 */
    @Query("UPDATE flow_documents SET deleted_at = NULL, updated_at = :now WHERE id = :id")
    suspend fun restore(id: String, now: Long): Int

    @Query("SELECT * FROM flow_documents WHERE deleted_at IS NOT NULL AND deleted_at < :cutoff")
    suspend fun getExpiredTrashed(cutoff: Long): List<FlowDocumentEntity>

    /** 永久刪除（先由 repository 清筆跡再呼叫）。 */
    @Query("DELETE FROM flow_documents WHERE id = :id")
    suspend fun deleteRow(id: String): Int

    /** 墓碑（軟刪除）。Flow v1 無同步，墓碑僅供本機過濾與未來 M5 前置。 */
    @Query("UPDATE flow_documents SET deleted_at = :ts WHERE id = :id AND deleted_at IS NULL")
    suspend fun tombstone(id: String, ts: Long): Int
}
