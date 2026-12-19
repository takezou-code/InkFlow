package com.vic.inkflow.data.repository

import com.vic.inkflow.data.FlowAiSummaryDao
import com.vic.inkflow.data.FlowAiSummaryEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Flow AI 對話摘要的存取邊界；與逐字稿同一套紀律（IO 自保，呼叫端不碰 DAO）。
 *
 * v43 起 key 是 conversationId——摘要跟著對話走，切回舊對話才拿得到當時的前情提要。
 */
class RoomFlowAiSummaryRepository(
    private val dao: FlowAiSummaryDao
) {
    suspend fun get(conversationId: Long): FlowAiSummaryEntity? = withContext(Dispatchers.IO) {
        dao.get(conversationId)
    }

    suspend fun upsert(conversationId: Long, summary: String, coveredUptoId: Long) =
        withContext(Dispatchers.IO) {
            dao.upsert(
                FlowAiSummaryEntity(
                    conversationId = conversationId,
                    summary = summary,
                    coveredUptoId = coveredUptoId,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }

    suspend fun delete(conversationId: Long) = withContext(Dispatchers.IO) {
        dao.delete(conversationId)
    }
}
