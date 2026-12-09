package com.vic.inkflow.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query

@Dao
interface FlowStrokeDao {

    @Query("SELECT * FROM flow_strokes WHERE doc_id = :docId ORDER BY created_at ASC")
    suspend fun list(docId: String): List<FlowStrokeEntity>

    /** 整份文件的筆跡一次覆寫（低頻整體式，D8）。 */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertAll(strokes: List<FlowStrokeEntity>)

    @Query("DELETE FROM flow_strokes WHERE doc_id = :docId")
    suspend fun deleteAll(docId: String)
}
