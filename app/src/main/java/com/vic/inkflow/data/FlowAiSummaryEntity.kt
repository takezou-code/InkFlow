package com.vic.inkflow.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Flow AI 對話的自動壓縮摘要（每份文件一列）。
 *
 * 為什麼不塞進 `flow_ai_messages`：摘要不是一則訊息——它會隨壓縮**覆寫**，
 * 也描述「哪些舊訊息已經被吃掉」（`covered_upto_id` 之前皆可刪），
 * 生命週期跟逐字稿完全不同，放同一張表會讓 trim／刪除的語意打結。
 */
@Entity(tableName = "flow_ai_summaries")
data class FlowAiSummaryEntity(
    @PrimaryKey
    @ColumnInfo(name = "doc_id")
    val docId: String,
    @ColumnInfo(name = "summary")
    val summary: String,
    /** 已被濃縮掉的舊訊息中最大的 Room id（這個 id 之前的 chat/edit 列都可刪）。 */
    @ColumnInfo(name = "covered_upto_id")
    val coveredUptoId: Long,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long
)
