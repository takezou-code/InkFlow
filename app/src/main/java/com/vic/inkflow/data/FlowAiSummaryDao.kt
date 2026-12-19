package com.vic.inkflow.data

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Upsert

@Dao
interface FlowAiSummaryDao {

    @Query("SELECT * FROM flow_ai_summaries WHERE conversation_id = :conversationId")
    suspend fun get(conversationId: Long): FlowAiSummaryEntity?

    /** 同一段對話只有一列摘要；重壓縮直接覆寫。 */
    @Upsert
    suspend fun upsert(summary: FlowAiSummaryEntity)

    @Query("DELETE FROM flow_ai_summaries WHERE conversation_id = :conversationId")
    suspend fun delete(conversationId: Long)
}
