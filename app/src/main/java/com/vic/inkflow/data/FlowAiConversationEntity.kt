package com.vic.inkflow.data

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Entity
import androidx.room.Index
import androidx.room.Insert
import androidx.room.PrimaryKey
import androidx.room.Query

/**
 * Flow 文件的一段 AI 對話（v43；v44 起掛在專案 scope 上）。
 *
 * 為什麼要有這張表：原本每份文件只有一條對話線，「新對話」＝把整份逐字稿刪掉——
 * 想保留上一輪討論、開新話題，做不到。一段對話一列，訊息靠 [FlowAiMessageEntity.conversationId]
 * 掛進來；「新對話」只是換一列，刪除變成清單裡的明確動作。
 *
 * v44：同一個最上層資料夾（專案，含子資料夾）共用一份對話清單與目前那段對話。
 * [scopeKey]＝`folder:<專案根 id>`（文件在資料夾時）或 `doc:<docId>`（未分類文件）。
 * [docId] 保留為建立這段對話的文件（訊息本身的 doc_id 也記目前文件，用於提案歸屬）。
 *
 * 標題生命週期：建立時用第一則使用者訊息的開頭當暫名（見
 * `FlowAiMessages.conversationTitleFallback`）；第一則回覆落庫後 AI 自動命名會嘗試覆寫，
 * 但只覆寫「還是暫名」的列（[FlowAiConversationDao.renameIfUntouched] 的 CAS），
 * 使用者手動改名永遠贏。
 */
@Entity(
    tableName = "flow_ai_conversations",
    indices = [Index(value = ["doc_id"]), Index(value = ["scope_key"])]
)
data class FlowAiConversationEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "doc_id")
    val docId: String,
    val title: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis(),
    /** v44：`folder:<專案根>` 或 `doc:<docId>`；migration 前為空字串。 */
    @ColumnInfo(name = "scope_key", defaultValue = "''")
    val scopeKey: String = ""
)

@Dao
interface FlowAiConversationDao {

    @Insert
    suspend fun insert(conversation: FlowAiConversationEntity): Long

    /** 專案內的對話清單：最近使用的在上。 */
    @Query("SELECT * FROM flow_ai_conversations WHERE scope_key = :scopeKey ORDER BY updated_at DESC, id DESC")
    suspend fun listForScope(scopeKey: String): List<FlowAiConversationEntity>

    @Query("SELECT * FROM flow_ai_conversations WHERE id = :id")
    suspend fun get(id: Long): FlowAiConversationEntity?

    /** 還原用：這個專案（或未分類文件）最近使用的那段對話。 */
    @Query(
        "SELECT * FROM flow_ai_conversations WHERE scope_key = :scopeKey " +
            "ORDER BY updated_at DESC, id DESC LIMIT 1"
    )
    suspend fun latestForScope(scopeKey: String): FlowAiConversationEntity?

    /** 刪除整個 scope 前先撈出它的對話 id（交易內刪三表用）。 */
    @Query("SELECT id FROM flow_ai_conversations WHERE scope_key = :scopeKey")
    suspend fun idsForScope(scopeKey: String): List<Long>

    /** 手動改名：無條件覆寫（使用者動作永遠贏）。 */
    @Query("UPDATE flow_ai_conversations SET title = :title WHERE id = :id")
    suspend fun rename(id: Long, title: String)

    /**
     * AI 自動命名用的 CAS：只在標題還是 [fallback]（沒被使用者改過）時才覆寫。
     * 回傳是否有寫入，呼叫端不需要據此做事——失敗就靜默保留暫名。
     */
    @Query(
        "UPDATE flow_ai_conversations SET title = :title " +
            "WHERE id = :id AND title = :fallback"
    )
    suspend fun renameIfUntouched(id: Long, fallback: String, title: String): Int

    /** 每次新增訊息就摸一下，清單排序＝最近使用。 */
    @Query("UPDATE flow_ai_conversations SET updated_at = :at WHERE id = :id")
    suspend fun touch(id: Long, at: Long)

    @Query("DELETE FROM flow_ai_conversations WHERE id = :id")
    suspend fun delete(id: Long)
}
