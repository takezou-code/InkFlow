package com.vic.inkflow.flowshell

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * M5：schema 契約。
 *
 * 桌面 `FlowDb` 的 DDL 與平板 Room entity 是兩個獨立檔案，但欄名必須逐欄一致
 * （同步、備份還原與跨端讀寫都靠它）。這支測試把契約釘死在桌面上：
 * 任何欄位被改名／刪掉，這裡先紅，而不是等同步時才發現。
 *
 * 金標來源：app/.../data/FlowDocumentEntity.kt、FlowStrokeEntity.kt。
 * `pdf_strokes`／`pdf_annotations` 是桌面專用表（平板用 strokes/text_annotations），
 * 只釘住既有欄位不可消失。
 */
class FlowDbSchemaTest {

    private fun columns(db: FlowDb, table: String): Set<String> {
        val out = sortedSetOf<String>()
        db.connection.createStatement().use { st ->
            st.executeQuery("PRAGMA table_info($table)").use { rs ->
                while (rs.next()) out += rs.getString("name")
            }
        }
        return out
    }

    @Test
    fun `flow 表的欄位與平板 Room entity 逐欄一致`() {
        val file = File.createTempFile("flowdb-schema", ".db")
        file.delete()
        val db = FlowDb(file)
        try {
            assertEquals(
                setOf(
                    "id", "title", "markdown", "created_at", "updated_at", "version",
                    "versionNonce", "pinned", "folder_id", "is_favorite", "deleted_at", "docY"
                ),
                columns(db, "flow_documents")
            )
            assertEquals(
                setOf(
                    "id", "doc_id", "anchor_key", "anchor_hint", "anchor_left", "anchor_top",
                    "color", "stroke_width", "count", "data", "created_at"
                ),
                columns(db, "flow_strokes")
            )
        } finally {
            db.close()
            file.delete()
        }
    }

    @Test
    fun `桌面專用 pdf 表不可悄悄少欄`() {
        val file = File.createTempFile("flowdb-schema-pdf", ".db")
        file.delete()
        val db = FlowDb(file)
        try {
            assertTrue(
                columns(db, "pdf_strokes").containsAll(
                    listOf("id", "doc_uri", "page", "color", "stroke_width", "count", "data", "created_at")
                )
            )
            assertTrue(
                columns(db, "pdf_annotations").containsAll(
                    listOf("id", "doc_uri", "page", "kind", "data", "created_at")
                )
            )
        } finally {
            db.close()
            file.delete()
        }
    }
}
