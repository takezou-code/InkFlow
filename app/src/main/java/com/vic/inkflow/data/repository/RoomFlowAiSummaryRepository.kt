package com.vic.inkflow.data.repository

import com.vic.inkflow.data.FlowAiSummaryDao
import com.vic.inkflow.data.FlowAiSummaryEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Flow AI 對話摘要的存取邊界；與逐字稿同一套紀律（IO 自保，呼叫端不碰 DAO）。 */
class RoomFlowAiSummaryRepository(
    private val dao: FlowAiSummaryDao
) {
    suspend fun get(docId: String): FlowAiSummaryEntity? = withContext(Dispatchers.IO) {
        dao.get(docId)
    }

    suspend fun upsert(docId: String, summary: String, coveredUptoId: Long) =
        withContext(Dispatchers.IO) {
            dao.upsert(
                FlowAiSummaryEntity(
                    docId = docId,
                    summary = summary,
                    coveredUptoId = coveredUptoId,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }

    suspend fun delete(docId: String) = withContext(Dispatchers.IO) {
        dao.delete(docId)
    }
}
