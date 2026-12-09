package com.vic.inkflow.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Flow 文件手寫筆跡（D11）：一筆一列，點位打包成 BLOB（沿用 [StrokeSamplesCodec]）。
 *
 * 與 PDF 的 `strokes`／`stroke_samples` 完全分開（不污染同步／備份／頁操作）。
 * `anchorKey` 是 renderFlowDoc 的 `data-ink-anchor`（內容指紋或留白 id），
 * `anchorHint` 是文字前綴；點位是**相對該 block 左上角的偏移**，不是絕對座標——
 * Markdown 改了、前面插入行，筆仍黏在同一段（見 docs/specs/webui-plan.md §17.7）。
 */
@Entity(
    tableName = "flow_strokes",
    indices = [Index(value = ["doc_id", "anchor_key"])]
)
data class FlowStrokeEntity(
    @PrimaryKey
    val id: String,
    @ColumnInfo(name = "doc_id")
    val docId: String,
    @ColumnInfo(name = "anchor_key")
    val anchorKey: String,
    @ColumnInfo(name = "anchor_hint")
    val anchorHint: String = "",
    @ColumnInfo(name = "anchor_left")
    val anchorLeft: Float = 0f,
    @ColumnInfo(name = "anchor_top")
    val anchorTop: Float = 0f,
    val color: String,
    @ColumnInfo(name = "stroke_width")
    val strokeWidth: Float,
    /** 點數（冗餘，快速檢查用）。 */
    val count: Int,
    /** StrokeSamplesCodec.pack 的結果，每點 12 bytes（dx→x, dy→y, w→width）。 */
    val data: ByteArray,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
)
