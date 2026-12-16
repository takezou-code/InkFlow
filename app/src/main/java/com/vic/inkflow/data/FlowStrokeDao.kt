package com.vic.inkflow.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update

@Dao
interface FlowStrokeDao {

    @Query("SELECT * FROM flow_strokes WHERE doc_id = :docId ORDER BY created_at ASC")
    suspend fun list(docId: String): List<FlowStrokeEntity>

    /** 整份文件的筆跡一次覆寫（低頻整體式，D8）。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(strokes: List<FlowStrokeEntity>)

    @Query("DELETE FROM flow_strokes WHERE doc_id = :docId")
    suspend fun deleteAll(docId: String)

    /** 增量落庫用：既有列（保留 created_at 與 rowid＝z 序）。 */
    @Query("SELECT * FROM flow_strokes WHERE doc_id = :docId AND id IN (:ids)")
    suspend fun listByIds(docId: String, ids: List<String>): List<FlowStrokeEntity>

    /** 依 primary key 更新內容；不動 rowid（z 序）與 created_at。 */
    @Update
    suspend fun update(strokes: List<FlowStrokeEntity>)

    @Query("DELETE FROM flow_strokes WHERE doc_id = :docId AND id IN (:ids)")
    suspend fun deleteIds(docId: String, ids: List<String>)
}
