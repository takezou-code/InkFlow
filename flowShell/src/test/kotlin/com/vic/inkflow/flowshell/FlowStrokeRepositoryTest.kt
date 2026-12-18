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
            val repo = JdbcFlowStrokeRepository(SerialDb.direct(connection))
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
            val repo = JdbcFlowStrokeRepository(SerialDb.direct(connection))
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

    @Test
    fun `upsertFromJson 只更新指定筆且保留 created_at 與順序；deleteIds 只刪指定`() {
        val file = File.createTempFile("flowink-test3", ".db")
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
        fun timestamps(): Map<String, Long> {
            val out = HashMap<String, Long>()
            connection.createStatement().use { st ->
                st.executeQuery("SELECT id, created_at FROM flow_strokes").use { rs ->
                    while (rs.next()) out[rs.getString(1)] = rs.getLong(2)
                }
            }
            return out
        }
        try {
            val repo = JdbcFlowStrokeRepository(SerialDb.direct(connection))
            repo.replaceFromJson(
                "doc-1",
                JsonParser.parseString(
                    """[{"id":"a","anchor":{"key":"tA","hint":"第一段","left":0,"top":10},"points":[{"dx":1,"dy":1,"w":1}]},""" +
                        """{"id":"b","anchor":{"key":"tB","hint":"第二段","left":0,"top":50},"points":[{"dx":2,"dy":2,"w":1}]}]"""
                ).asJsonArray
            )
            val before = timestamps()
            Thread.sleep(5) // 若實作重寫 created_at，一定拿得到不同時間戳

            repo.upsertFromJson(
                "doc-1",
                JsonParser.parseString(
                    """[{"id":"a","anchor":{"key":"tA2","hint":"第一段改了","left":0,"top":10},"points":[{"dx":1,"dy":1,"w":1},{"dx":7,"dy":7,"w":1}]},""" +
                        """{"id":"c","anchor":{"key":"tC","hint":"新的","left":0,"top":90},"points":[{"dx":3,"dy":3,"w":1}]}]"""
                ).asJsonArray
            )

            val out = repo.listJson("doc-1")
            assertEquals(3, out.size())
            // 舊筆 a 的 created_at 沒被重寫 → 順序仍是 a, b，新筆 c 接尾
            assertEquals(listOf("a", "b", "c"), out.map { it.asJsonObject.get("id").asString })
            val updated = out[0].asJsonObject
            assertEquals("tA2", updated.getAsJsonObject("anchor").get("key").asString)
            assertEquals(2, updated.getAsJsonArray("points").size())
            val after = timestamps()
            assertEquals(before["a"], after["a"])
            assertEquals(before["b"], after["b"])
            assertTrue((after["c"] ?: 0) >= (after["a"] ?: 0))

            repo.deleteIds("doc-1", listOf("b"))
            assertEquals(
                listOf("a", "c"),
                repo.listJson("doc-1").map { it.asJsonObject.get("id").asString }
            )
        } finally {
            connection.close()
            file.delete()
        }
    }
}
