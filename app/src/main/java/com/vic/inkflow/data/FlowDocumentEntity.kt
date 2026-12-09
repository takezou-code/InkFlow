package com.vic.inkflow.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import java.util.UUID

/**
 * Flow 文件（Markdown + LaTeX 源碼）的 Room 實體。
 *
 * 欄位名與 DDL 與桌面端 `flow_documents`（~/.inkflow/inkflow.db，JDBC）逐欄一致——
 * 兩平台 schema 重複定義是既有慣例（documents/strokes/text_annotations 皆然）。
 * spec 見 docs/specs/webui-plan.md §7。
 *
 * - `markdown` 是內容單一真相（LaTeX 源碼隨文，$…$ / $$…$$）。
 * - `version`/`versionNonce` 是樂觀鎖前置（Flow v1 無跨端同步，D4）；存檔一次前進一格，
 *   與 text_annotations 同語義（見 `TextAnnotationDao.bumpTextVersion`）。
 * - `deletedAt` 是墓碑（軟刪除）；所有書庫/同步/備份可見查詢都加 `deleted_at IS NULL`。
 *   移入垃圾桶只設墓碑，筆跡保留到永久刪除才清（否則還原後手寫消失）。
 * - `folderId`／`isFavorite` 與桌面端 `flow_documents` 同名同義，讓 Flow 文件能進
 *   Android 書庫的資料夾／收藏／垃圾桶（v38 migration）。
 * - `docY` 書庫排序錨點，v1 保留不用。
 * - CHECK(length(markdown) <= 8388608) 只寫在 migration DDL 裡（Room 無法表達
 *   字串長度 CHECK；Room 不驗 CHECK，故兩者相容）。
 */
@Entity(tableName = "flow_documents")
data class FlowDocumentEntity(
    @PrimaryKey
    val id: String = UUID.randomUUID().toString(),
    val title: String,
    val markdown: String,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis(),
    val version: Int = 1,
    val versionNonce: Int = 0,
    val pinned: Boolean = false,
    @ColumnInfo(name = "folder_id", defaultValue = "NULL")
    val folderId: String? = null,
    @ColumnInfo(name = "is_favorite", defaultValue = "0")
    val isFavorite: Boolean = false,
    @ColumnInfo(name = "deleted_at")
    val deletedAt: Long? = null,
    @ColumnInfo(name = "docY")
    val docY: Double? = null
)
