package com.vic.inkflow.flowshell

import com.google.gson.JsonParser
import java.io.File
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** D11：驗證桌面原生路徑「JS JSON → flow_strokes BLOB → JS JSON」真的來回一致。 */
class FlowStrokeRepositoryTest {

    @Test
    fun `replaceFromJson 再 listJson 保留錨點與相對偏移`() {
        val file = File.createTempFile("flowink-test", ".db")
        file.delete()
        val connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")
        connection.createStatement().use { st ->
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

        try {
            val repo = JdbcFlowStrokeRepository(connection)
            val input = JsonParser.parseString(
                """[{"id":"s1","anchor":{"key":"tA","hint":"牛頓法的迭代式","left":10,"top":20},""" +
                    """"color":"#0969da","width":2.5,"points":[{"dx":5,"dy":8,"w":1},{"dx":9,"dy":12,"w":1}]}]"""
            ).asJsonArray

            repo.replaceFromJson("doc-1", input)
            val output = repo.listJson("doc-1")
            assertEquals(1, output.size())

            val stroke = output[0].asJsonObject
            val anchor = stroke.getAsJsonObject("anchor")
            assertEquals("tA", anchor.get("key").asString)
            assertEquals("牛頓法的迭代式", anchor.get("hint").asString)
            assertEquals(10.0, anchor.get("left").asDouble)
            assertEquals(20.0, anchor.get("top").asDouble)
            assertEquals("#0969da", stroke.get("color").asString)
            assertEquals(2.5, stroke.get("width").asDouble)

            val points = stroke.getAsJsonArray("points")
            assertEquals(2, points.size())
            assertEquals(5.0, points[0].asJsonObject.get("dx").asDouble)
            assertEquals(8.0, points[0].asJsonObject.get("dy").asDouble)
            assertEquals(12.0, points[1].asJsonObject.get("dy").asDouble)

            // 另一份文件不該看到這筆（doc_id 隔離）
            assertEquals(0, repo.listJson("doc-2").size())

            // 墓碑清除
            repo.deleteForDoc("doc-1")
            assertEquals(0, repo.listJson("doc-1").size())
        } finally {
            connection.close()
            file.delete()
        }
    }

    @Test
    fun `壞筆略過不讓整包寫入失敗`() {
        val file = File.createTempFile("flowink-test2", ".db")
        file.delete()
        val connection = DriverManager.getConnection("jdbc:sqlite:${file.absolutePath}")
        connection.createStatement().use { st ->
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
        try {
            val repo = JdbcFlowStrokeRepository(connection)
            val input = JsonParser.parseString(
                """[{"id":"good","anchor":{"key":"k"},"points":[{"dx":1,"dy":2,"w":1}]},""" +
                    """{"id":"","anchor":{},"points":[]}]"""
            ).asJsonArray
            repo.replaceFromJson("doc-1", input)
            val out = repo.listJson("doc-1")
            assertEquals(1, out.size())
            assertEquals("good", out[0].asJsonObject.get("id").asString)
            assertTrue(out.toString().contains("\"dx\":1.0"))
        } finally {
            connection.close()
            file.delete()
        }
    }
}
