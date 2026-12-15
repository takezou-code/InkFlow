package com.vic.inkflow.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Flow 文件的 AI 對話（v39）。
 *
 * 每份 Flow 文件各自一份逐字稿：一般對話與「搜尋／取代」編輯提案共用同一張表，
 * 用 [kind] 區分。提案原文放 [editsJson]（與 webui 的 `inkApplyEdits` 同一格式），
 * [applied] 只記「已套用」，不記套用細節——真正結果仍以文件內容為準。
 *
 * 刪除 Flow 文件時一併刪（FlowBridge.remove / 原生刪除路徑），不留孤兒。
 *
 * v43 起 [conversationId] 把訊息掛到某一段對話（`flow_ai_conversations`）；
 * 0 ＝舊資料還沒歸位（migration 的 backfill 會補上），不該出現在新寫入裡。
 */
@Entity(
    tableName = "flow_ai_messages",
    indices = [Index(value = ["doc_id", "created_at"])]
)
data class FlowAiMessageEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "doc_id")
    val docId: String,
    val role: String,
    val content: String = "",
    val reasoning: String = "",
    val error: String? = null,
    /** `chat`（一般問答）或 `edit`（搜尋／取代提案）。 */
    val kind: String = "chat",
    @ColumnInfo(name = "edits_json")
    val editsJson: String? = null,
    val applied: Boolean = false,
    @ColumnInfo(name = "doc_snapshot_hash")
    val docSnapshotHash: String? = null,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),
    /** 屬於哪一段對話；0 只出現在 migration 前的舊列（backfill 會補）。 */
    @ColumnInfo(name = "conversation_id")
    val conversationId: Long = 0,
    /** agent run 的過程紀錄（JSON：步數/工具數/promptChars/tokens/ms/failure）。 */
    @ColumnInfo(name = "agent_trace")
    val agentTrace: String? = null
)
