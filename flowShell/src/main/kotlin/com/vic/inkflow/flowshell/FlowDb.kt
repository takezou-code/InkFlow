package com.vic.inkflow.flowshell

import java.io.Closeable
import java.io.File
import java.nio.file.Files
import java.sql.Connection
import java.sql.DriverManager

/**
 * 直接 JDBC 讀寫 ~/.inkflow/inkflow.db（與 legacy 桌面版同一路徑，D7）。
 *
 * 只負責 `flow_documents` 表（只加不改）：
 *  - CREATE TABLE IF NOT EXISTS + partial index（冪等，重跑安全）
 *  - PRAGMA user_version 7 → 10（D11 flow_strokes + M4b pdf_strokes；只往前走；legacy 看到 10 不會降級，
 *    它的 migrateSchema 只認識自己知道的版本，會直接 return）
 *  - 啟動 canary：`BEGIN IMMEDIATE; ROLLBACK`，legacy 正持有寫鎖 → 立即失敗
 *    （busy_timeout=1500ms），由上層報錯退出。
 */
class FlowDb(dbFile: File = defaultDbFile()) : Closeable {

    val connection: Connection

    init {
        Files.createDirectories(dbFile.parentFile.toPath())
        connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        connection.createStatement().use { st ->
            // WAL 與 legacy 一致；busy_timeout 要短——互斥靠 canary/鎖檔，不靠排隊
            st.execute("PRAGMA journal_mode=WAL")
            st.execute("PRAGMA busy_timeout=1500")
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS flow_documents (
                    id            TEXT PRIMARY KEY,
                    title         TEXT NOT NULL,
                    markdown      TEXT NOT NULL,
                    created_at    INTEGER NOT NULL,
                    updated_at    INTEGER NOT NULL,
                    version       INTEGER NOT NULL DEFAULT 1,
                    versionNonce  INTEGER NOT NULL DEFAULT 0,
                    pinned        INTEGER NOT NULL DEFAULT 0,
                    deleted_at    INTEGER,
                    docY          REAL,
                    CHECK(length(markdown) <= 8388608)
                )
                """.trimIndent()
            )
            st.execute(
                """
                CREATE INDEX IF NOT EXISTS idx_flow_documents_alive
                ON flow_documents(updated_at) WHERE deleted_at IS NULL
                """.trimIndent()
            )
            // 書庫功能（folder/favorite）：只加不改，PRAGMA 守護冪等重跑。
            addColumnIfMissing(st, "flow_documents", "folder_id", "TEXT")
            addColumnIfMissing(st, "flow_documents", "is_favorite", "INTEGER NOT NULL DEFAULT 0")
            // D11 手寫筆跡：點位 BLOB（12 bytes/點，與 Android StrokeSamplesCodec 同格式）。
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS flow_strokes (
                    id           TEXT PRIMARY KEY,
                    doc_id       TEXT NOT NULL,
                    anchor_key   TEXT NOT NULL,
                    anchor_hint  TEXT NOT NULL DEFAULT '',
                    anchor_left  REAL NOT NULL DEFAULT 0,
                    anchor_top   REAL NOT NULL DEFAULT 0,
                    color        TEXT NOT NULL,
                    stroke_width REAL NOT NULL,
                    count        INTEGER NOT NULL,
                    data         BLOB NOT NULL,
                    created_at   INTEGER NOT NULL
                )
                """.trimIndent()
            )
            st.execute(
                """
                CREATE INDEX IF NOT EXISTS idx_flow_strokes_doc
                ON flow_strokes(doc_id, anchor_key)
                """.trimIndent()
            )
            // M4b：PDF 手寫筆跡（與 flow_strokes 分開；點位 12 bytes/點，座標歸一化 0..1）。
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS pdf_strokes (
                    id           TEXT PRIMARY KEY,
                    doc_uri      TEXT NOT NULL,
                    page         INTEGER NOT NULL,
                    color        TEXT NOT NULL,
                    stroke_width REAL NOT NULL,
                    count        INTEGER NOT NULL,
                    data         BLOB NOT NULL,
                    created_at   INTEGER NOT NULL
                )
                """.trimIndent()
            )
            st.execute(
                """
                CREATE INDEX IF NOT EXISTS idx_pdf_strokes_doc
                ON pdf_strokes(doc_uri, page)
                """.trimIndent()
            )
            // PDF 註解（文字/形狀/螢光筆/印章/書籤/圖片）：每頁一組 JSON，與 Android 的
            // text_annotations / strokes 概念對等，但 Windows 用同一個彈性表降低遷移風險。
            st.execute(
                """
                CREATE TABLE IF NOT EXISTS pdf_annotations (
                    id         TEXT PRIMARY KEY,
                    doc_uri    TEXT NOT NULL,
                    page       INTEGER NOT NULL,
                    kind       TEXT NOT NULL,
                    data       TEXT NOT NULL,
                    created_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
            st.execute(
                """
                CREATE INDEX IF NOT EXISTS idx_pdf_annotations_doc
                ON pdf_annotations(doc_uri, page)
                """.trimIndent()
            )
            // 只往前走：legacy 看到 11 不會降級（它的 migrateSchema 只認識自己的版本）。
            val currentVersion = connection.createStatement().use { st ->
                st.executeQuery("PRAGMA user_version").use { rs -> if (rs.next()) rs.getInt(1) else 0 }
            }
            if (currentVersion < 11) {
                st.execute("PRAGMA user_version = 11")
            }
        }
        // D7 canary：legacy 持有寫鎖時立刻失敗，不要排隊後才發現
        connection.createStatement().use { st ->
            st.execute("BEGIN IMMEDIATE")
            st.execute("ROLLBACK")
        }
    }

    override fun close() = connection.close()

    private fun addColumnIfMissing(st: java.sql.Statement, table: String, column: String, ddl: String) {
        val exists = connection.createStatement().use { s ->
            s.executeQuery("PRAGMA table_info($table)").use { rs ->
                var found = false
                while (rs.next()) if (rs.getString("name") == column) found = true
                found
            }
        }
        if (!exists) st.execute("ALTER TABLE $table ADD COLUMN $column $ddl")
    }

    companion object {
        /** 與 desktopApp Main.kt 的 AppPaths.dbPath 同一路徑（$HOME/.inkflow/inkflow.db）。 */
        fun defaultDbFile(): File =
            File(System.getProperty("user.home"), ".inkflow${File.separator}inkflow.db")

        val inkflowDir: File =
            File(System.getProperty("user.home"), ".inkflow")
    }
}
