package com.vic.inkflow.flowshell

import com.google.gson.JsonParser
import java.io.File
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * M2 驗收：webui 會送出的每個 method，桌面端都必須有明確處理，不能落入「未知 method」。
 *
 * 清單來源：webui/src 的 `rpc('…')`、`notifyNative('…')`、`cefCall('…')` 與動態
 * `method: 'exportMarkdown' / 'log' / 'recordDebug'` 字面值（2026-12-17 比對）。
 * 會開 Swing 選檔對話框的 method（exportMarkdown、libraryExportDoc…）不在此處直接派送，
 * 檔名清理另外單測。
 */
class FlowRpcContractTest {

    private fun freshRpc(): Pair<FlowRpc, java.sql.Connection> {
        val file = File.createTempFile("rpc-contract", ".db")
        file.delete()
        val connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")
        connection.createStatement().use { st ->
            st.execute(
                """
                CREATE TABLE flow_documents (
                    id TEXT PRIMARY KEY, title TEXT NOT NULL, markdown TEXT NOT NULL,
                    created_at INTEGER NOT NULL, updated_at INTEGER NOT NULL,
                    version INTEGER NOT NULL DEFAULT 1, versionNonce INTEGER NOT NULL DEFAULT 0,
                    pinned INTEGER NOT NULL DEFAULT 0, deleted_at INTEGER, docY REAL,
                    folder_id TEXT, is_favorite INTEGER NOT NULL DEFAULT 0
                )
                """.trimIndent()
            )
            st.execute(
                """
                CREATE TABLE flow_strokes (
                    id TEXT PRIMARY KEY, doc_id TEXT NOT NULL,
                    anchor_key TEXT NOT NULL, anchor_hint TEXT NOT NULL DEFAULT '',
                    anchor_left REAL NOT NULL DEFAULT 0, anchor_top REAL NOT NULL DEFAULT 0,
                    color TEXT NOT NULL, stroke_width REAL NOT NULL,
                    count INTEGER NOT NULL, data BLOB NOT NULL, created_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }
        val db = SerialDb.direct(connection)
        val rpc = FlowRpc(
            JdbcFlowDocumentRepository(db),
            JdbcFlowStrokeRepository(db),
            PdfRepository(db),
            JdbcPdfStrokeRepository(db),
            LibraryRepository(db),
            JdbcPdfAnnotationRepository(db),
            db = db
        )
        return rpc to connection
    }

    @Test
    fun `webui 送出的 method 全部有處理`() {
        val (rpc, connection) = freshRpc()
        try {
            val cases = mapOf(
                "list" to "[]",
                "create" to "[\"契約測試\"]",
                "load" to "[\"nope\"]",
                "save" to "[\"nope\",\"x\"]",
                "remove" to "[\"nope\"]",
                "listStrokes" to "[\"nope\"]",
                "saveStrokes" to "[\"nope\",[]]",
                "applyStrokesDelta" to "[\"nope\",[],[]]",
                "inkState" to "[true,\"pen\",false,\"#000000\",false,false,3.0]",
                "flowStats" to "[10,0,\"saved\",null]",
                "flowReady" to "[]",
                "appendResult" to "[\"req-1\",true,12]",
                "applyResult" to "[\"req-1\",3,\"[]\",5,null]",
                "docState" to "[\"doc-1\",true,123]",
                "log" to "[\"hello\"]",
                "recordDebug" to "[\"hello\"]"
            )
            for ((method, args) in cases) {
                val out = rpc.dispatch("""{"method":"$method","args":$args}""")
                assertFalse(
                    out.contains("未知 method"),
                    "$method 沒有桌面端處理：$out"
                )
                // 回傳必須是合法 JSON（webui 的 rpc() 會直接 JSON.parse）。
                JsonParser.parseString(out)
            }
        } finally {
            connection.close()
        }
    }

    @Test
    fun `appendResult 與 applyResult 轉發給回呼`() {
        val (rpc, connection) = freshRpc()
        try {
            var appended: Triple<String, Boolean, String>? = null
            rpc.onAppendResult = { id, ok, msg -> appended = Triple(id, ok, msg) }
            rpc.dispatch("""{"method":"appendResult","args":["req-7",false,"boom"]}""")
            assertEquals(Triple("req-7", false, "boom"), appended)

            var applied: List<Any?>? = null
            rpc.onApplyResult = { id, n, failed, index, err ->
                applied = listOf(id, n, failed, index, err)
            }
            rpc.dispatch("""{"method":"applyResult","args":["req-8",2,"[\"p1\"]",4,"oops"]}""")
            assertEquals(listOf<Any?>("req-8", 2, "[\"p1\"]", 4, "oops"), applied)
        } finally {
            connection.close()
        }
    }

    @Test
    fun `匯出檔名會去掉 Windows 不接受的字元且只留一個 md 副檔名`() {
        val (rpc, connection) = freshRpc()
        try {
            assertEquals("a_b_c_d.md", rpc.markdownFileName("a/b:c?d"))
            assertEquals("筆記.md", rpc.markdownFileName("筆記.md"))
            assertEquals("Flow 文件.md", rpc.markdownFileName("  "))
            assertTrue(rpc.markdownFileName(null).endsWith(".md"))
        } finally {
            connection.close()
        }
    }
}
