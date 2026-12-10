package com.vic.inkflow.data

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * 資料夾（AI Project）的概覽。
 *
 * 每份文件先有自己的摘要（project_sources.summary_md），概覽再由這些摘要合成；
 * source_hash 記錄合成當下的來源集合版本，清單或摘要變了就知道該重產。
 */
@Entity(tableName = "project_overviews")
data class ProjectOverviewEntity(
    @PrimaryKey
    @ColumnInfo(name = "folder_id")
    val folderId: String,
    @ColumnInfo(name = "overview_md")
    val overviewMd: String,
    @ColumnInfo(name = "source_count")
    val sourceCount: Int,
    @ColumnInfo(name = "total_chars")
    val totalChars: Int,
    @ColumnInfo(name = "source_hash")
    val sourceHash: String,
    @ColumnInfo(name = "generated_at")
    val generatedAt: Long
)
