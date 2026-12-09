package com.vic.inkflow.data.repository

import com.vic.inkflow.data.FlowAiMessageDao
import com.vic.inkflow.data.FlowAiMessageEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Flow AI 對話的 Android 存取邊界。
 *
 * 與筆跡同一套紀律：suspend 函式自帶 `withContext(IO)`，呼叫端不得在 UI 執行緒碰 DAO。
 * 對話量小、低頻整體式；每份文件最多保留 [MAX_MESSAGES] 則。
 */
class RoomFlowAiMessageRepository(
    private val dao: FlowAiMessageDao
) {
    suspend fun list(docId: String): List<FlowAiMessageEntity> = withContext(Dispatchers.IO) {
        dao.listForDoc(docId, MAX_MESSAGES)
    }

    suspend fun add(message: FlowAiMessageEntity): Long = withContext(Dispatchers.IO) {
        val id = dao.insert(message)
        dao.trimTo(message.docId, MAX_MESSAGES)
        id
    }

    suspend fun setApplied(id: Long, applied: Boolean) = withContext(Dispatchers.IO) {
        dao.setApplied(id, applied)
    }

    suspend fun deleteForDoc(docId: String) = withContext(Dispatchers.IO) {
        dao.deleteForDoc(docId)
    }

    suspend fun deleteByIds(ids: List<Long>) = withContext(Dispatchers.IO) {
        if (ids.isNotEmpty()) dao.deleteByIds(ids)
    }

    /** 重新生成前清掉這則使用者訊息之後的助理訊息（含失敗的半成品）。 */
    suspend fun deleteAssistantAfter(docId: String, afterId: Long) = withContext(Dispatchers.IO) {
        dao.deleteAssistantAfter(docId, afterId)
    }

    companion object {
        const val MAX_MESSAGES = 200
    }
}
