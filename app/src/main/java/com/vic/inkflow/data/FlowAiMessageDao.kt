package com.vic.inkflow.data

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.Query

@Dao
interface FlowAiMessageDao {

    /**
     * 某段對話的最近 [limit] 則，依時間正序回傳（給畫面直接由舊到新排）。
     *
     * v43 前是 per-doc；session 化之後逐字稿以對話為單位——
     * 切換對話＝換一個 [conversationId] 重查，不會把別段的內容撈進來。
     */
    @Query(
        "SELECT * FROM (" +
            "SELECT * FROM flow_ai_messages WHERE conversation_id = :conversationId " +
            "ORDER BY created_at DESC, id DESC LIMIT :limit" +
        ") ORDER BY created_at ASC, id ASC"
    )
    suspend fun listForConversation(conversationId: Long, limit: Int = 200): List<FlowAiMessageEntity>

    @Insert
    suspend fun insert(message: FlowAiMessageEntity): Long

    @Query("UPDATE flow_ai_messages SET applied = :applied WHERE id = :id")
    suspend fun setApplied(id: Long, applied: Boolean)

    @Query("DELETE FROM flow_ai_messages WHERE doc_id = :docId")
    suspend fun deleteForDoc(docId: String)

    @Query("DELETE FROM flow_ai_messages WHERE conversation_id = :conversationId")
    suspend fun deleteForConversation(conversationId: Long)

    /** 刪除單則（或一組）訊息；刪使用者訊息時會連同它的助理回覆一起刪。 */
    @Query("DELETE FROM flow_ai_messages WHERE id IN (:ids)")
    suspend fun deleteByIds(ids: List<Long>)

    /** 重新生成：刪掉這則使用者訊息之後的助理訊息（含失敗的半成品），只動目前這段對話。 */
    @Query(
        "DELETE FROM flow_ai_messages WHERE conversation_id = :conversationId AND id > :afterId " +
            "AND role = 'assistant'"
    )
    suspend fun deleteAssistantAfter(conversationId: Long, afterId: Long)

    /** 只留某段對話最近的 [keep] 則（依 created_at）；回傳前先修剪，不讓長對話無限長大。 */
    @Query(
        "DELETE FROM flow_ai_messages WHERE conversation_id = :conversationId AND id NOT IN (" +
            "SELECT id FROM flow_ai_messages WHERE conversation_id = :conversationId " +
            "ORDER BY created_at DESC, id DESC LIMIT :keep)"
    )
    suspend fun trimToConversation(conversationId: Long, keep: Int)
}
