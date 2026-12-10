package com.vic.inkflow.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * Project（= 資料夾）裡的一份上傳講義。
 *
 * 原始檔複製到 app 內部儲存（`files/projects/<folderId>/<id>.<ext>`），
 * 抽出的文字進 `project_chunks`；這列只記元資料與處理狀態。
 * status 流轉：pending → extracting → ready（或 failed / needs_ocr）。
 * needs_ocr = 掃描頁比例過高、文字層不足以用（M4 前先標記，不假裝讀完）。
 */
@Entity(
    tableName = "project_sources",
    indices = [Index(value = ["folder_id"])]
)
data class ProjectSourceEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "folder_id")
    val folderId: String,
    @ColumnInfo(name = "title")
    val title: String,
    /** pdf / md / txt / image */
    @ColumnInfo(name = "kind")
    val kind: String,
    @ColumnInfo(name = "ext")
    val ext: String = "",
    @ColumnInfo(name = "size_bytes")
    val sizeBytes: Long = 0,
    /** app 內部儲存的相對路徑（相對於 filesDir），刪來源時一併刪檔。 */
    @ColumnInfo(name = "internal_path")
    val internalPath: String = "",
    @ColumnInfo(name = "page_count")
    val pageCount: Int = 0,
    @ColumnInfo(name = "char_count")
    val charCount: Int = 0,
    /** 文字層不足、等 OCR 的頁數（M4 補）。 */
    @ColumnInfo(name = "needs_ocr_pages")
    val needsOcrPages: Int = 0,
    @ColumnInfo(name = "status")
    val status: String = STATUS_PENDING,
    @ColumnInfo(name = "error")
    val error: String? = null,
    /** 這份文件自己的摘要（M2 生成）；概覽合成的輸入。 */
    @ColumnInfo(name = "summary_md")
    val summaryMd: String? = null,
    @ColumnInfo(name = "content_hash")
    val contentHash: String = "",
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis(),
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = System.currentTimeMillis()
) {
    companion object {
        const val STATUS_PENDING = "pending"
        const val STATUS_EXTRACTING = "extracting"
        const val STATUS_READY = "ready"
        const val STATUS_FAILED = "failed"
        const val STATUS_NEEDS_OCR = "needs_ocr"

        const val KIND_PDF = "pdf"
        const val KIND_MD = "md"
        const val KIND_TXT = "txt"
        const val KIND_IMAGE = "image"
    }
}
