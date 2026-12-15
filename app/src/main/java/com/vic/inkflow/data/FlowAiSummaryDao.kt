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

    /** 刪除整份文件時清掃所有段的摘要（對話列由 [FlowAiConversationDao.deleteForDoc] 清）。 */
    @Query(
        "DELETE FROM flow_ai_summaries WHERE conversation_id IN (" +
            "SELECT id FROM flow_ai_conversations WHERE doc_id = :docId)"
    )
    suspend fun deleteForDoc(docId: String)
}
