package com.vic.inkflow.data.repository

import androidx.room.withTransaction
import com.vic.inkflow.data.AppDatabase
import com.vic.inkflow.data.FlowAiConversationDao
import com.vic.inkflow.data.flowAiDocScope
import com.vic.inkflow.data.flowAiFolderScope
import com.vic.inkflow.data.FlowAiConversationEntity
import com.vic.inkflow.data.FlowAiMessageDao
import com.vic.inkflow.data.FlowAiMessageEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Flow AI 對話的 Android 存取邊界。
 *
 * 與筆跡同一套紀律：suspend 函式自帶 `withContext(IO)`，呼叫端不得在 UI 執行緒碰 DAO。
 * 對話量小、低頻整體式；**每段對話**最多保留 [MAX_MESSAGES] 則（v43 起 per-conversation，
 * 多段對話不互擠）。
 */
class RoomFlowAiMessageRepository(
    private val dao: FlowAiMessageDao
) {
    suspend fun list(conversationId: Long): List<FlowAiMessageEntity> = withContext(Dispatchers.IO) {
        dao.listForConversation(conversationId, MAX_MESSAGES)
    }

    suspend fun add(message: FlowAiMessageEntity): Long = withContext(Dispatchers.IO) {
        val id = dao.insert(message)
        dao.trimToConversation(message.conversationId, MAX_MESSAGES)
        id
    }

    suspend fun setApplied(id: Long, applied: Boolean) = withContext(Dispatchers.IO) {
        dao.setApplied(id, applied)
    }

    suspend fun deleteForConversation(conversationId: Long) = withContext(Dispatchers.IO) {
        dao.deleteForConversation(conversationId)
    }

    suspend fun deleteByIds(ids: List<Long>) = withContext(Dispatchers.IO) {
        if (ids.isNotEmpty()) dao.deleteByIds(ids)
    }

    /** 重新生成前清掉這則使用者訊息之後的助理訊息（含失敗的半成品），只動目前這段對話。 */
    suspend fun deleteAssistantAfter(conversationId: Long, afterId: Long) = withContext(Dispatchers.IO) {
        dao.deleteAssistantAfter(conversationId, afterId)
    }

    companion object {
        const val MAX_MESSAGES = 200
    }
}

/**
 * 對話（session）本身的存取邊界。
 *
 * 刪一段對話要清三張表（訊息／摘要／對話列），收在一個交易裡——
 * 中途失敗不能留下「沒有訊息的對話列」或反過來的孤兒訊息。
 */
class RoomFlowAiConversationRepository(
    private val db: AppDatabase,
    private val dao: FlowAiConversationDao,
    private val messages: RoomFlowAiMessageRepository,
    private val summaries: RoomFlowAiSummaryRepository
) {
    suspend fun create(scopeKey: String, createdByDocId: String, title: String): Long =
        withContext(Dispatchers.IO) {
            dao.insert(
                FlowAiConversationEntity(
                    docId = createdByDocId,
                    title = title,
                    scopeKey = scopeKey
                )
            )
        }

    suspend fun list(scopeKey: String): List<FlowAiConversationEntity> = withContext(Dispatchers.IO) {
        dao.listForScope(scopeKey)
    }

    suspend fun latest(scopeKey: String): FlowAiConversationEntity? = withContext(Dispatchers.IO) {
        dao.latestForScope(scopeKey)
    }

    suspend fun rename(id: Long, title: String) = withContext(Dispatchers.IO) {
        dao.rename(id, title.trim().take(60).ifEmpty { "新的對話" })
    }

    /** AI 自動命名：只覆寫還是暫名的對話；使用者手動改名過就靜默放棄。 */
    suspend fun renameIfUntouched(id: Long, fallback: String, title: String) =
        withContext(Dispatchers.IO) {
            dao.renameIfUntouched(id, fallback, title.trim().take(16))
        }

    suspend fun touch(id: Long, at: Long = System.currentTimeMillis()) = withContext(Dispatchers.IO) {
        dao.touch(id, at)
    }

    suspend fun delete(conversationId: Long) = withContext(Dispatchers.IO) {
        db.withTransaction {
            dao.delete(conversationId)
            messages.deleteForConversation(conversationId)
            summaries.delete(conversationId)
        }
        Unit
    }

    /**
     * 清掉指定 scope 的所有對話（對話列＋其下訊息＋摘要），單一交易不留孤兒。
     * 專案共用 scope 只由「刪資料夾」或明確刪對話觸發；刪單一文件只清它的 doc scope。
     */
    suspend fun deleteScope(scopeKeys: List<String>) = withContext(Dispatchers.IO) {
        val keys = scopeKeys.filter { it.isNotBlank() }.distinct()
        if (keys.isEmpty()) return@withContext
        db.withTransaction {
            for (scopeKey in keys) {
                val ids = dao.idsForScope(scopeKey)
                for (id in ids) {
                    summaries.delete(id)
                    messages.deleteForConversation(id)
                    dao.delete(id)
                }
            }
        }
        Unit
    }

    suspend fun deleteDocScope(docId: String) = deleteScope(listOf(flowAiDocScope(docId)))

    suspend fun deleteFolderScopes(folderIds: List<String>) =
        deleteScope(folderIds.map { flowAiFolderScope(it) })
}
