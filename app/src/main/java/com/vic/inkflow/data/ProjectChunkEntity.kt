package com.vic.inkflow.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

/**
 * 講義切塊後的原文單位 — 搜尋與引用都以這一列為準。
 *
 * page_start/page_end 是引用定位（1-based 頁碼）；heading 是切塊當下的章節標題（若有）。
 * 搜尋走 Kotlin 端 bigram 評分（見 ProjectSearch），不依賴 FTS5 的中文分詞。
 */
@Entity(
    tableName = "project_chunks",
    indices = [
        Index(value = ["source_id"]),
        Index(value = ["folder_id"])
    ]
)
data class ProjectChunkEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "source_id")
    val sourceId: Long,
    @ColumnInfo(name = "folder_id")
    val folderId: String,
    @ColumnInfo(name = "chunk_index")
    val chunkIndex: Int,
    @ColumnInfo(name = "page_start")
    val pageStart: Int,
    @ColumnInfo(name = "page_end")
    val pageEnd: Int,
    @ColumnInfo(name = "heading")
    val heading: String? = null,
    @ColumnInfo(name = "text")
    val text: String,
    @ColumnInfo(name = "char_count")
    val charCount: Int = text.length
)
