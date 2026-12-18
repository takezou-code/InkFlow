package com.vic.inkflow.flowshell

import com.google.gson.JsonParser
import java.io.File
import java.sql.DriverManager
import java.util.Collections
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * M1 驗收：同一條 JDBC 連線被多執行緒使用時，[SerialDb] 必須序列化所有存取。
 *
 * 兩條執行緒交錯 upsert（會切 autoCommit 做交易）與 delete；若沒有序列化，
 * 一條執行緒的 commit/rollback/autoCommit 會踩到另一條的交易所，出現 SQLException
 * 或列數錯誤。
 */
class SerialDbConcurrencyTest {

    @Test
    fun `兩條執行緒交錯 upsert 與 delete 不會互相破壞交易`() {
        val file = File.createTempFile("serialdb-test", ".db")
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
        val db = SerialDb(connection)
        val repo = JdbcFlowStrokeRepository(db)
        val errors = Collections.synchronizedList(mutableListOf<Throwable>())

        val perThread = 200
        val deleteEvery = 3
        val threads = (0 until 2).map { t ->
            Thread({
                try {
                    repeat(perThread) { i ->
                        val id = "t$t-$i"
                        db.io {
                            repo.upsertFromJson(
                                "doc",
                                JsonParser.parseString(
                                    """[{"id":"$id","anchor":{"key":"k$i"},"points":[{"dx":1,"dy":2,"w":1}]}]"""
                                ).asJsonArray
                            )
                        }
                        if (i % deleteEvery == 0) db.io { repo.deleteIds("doc", listOf(id)) }
                    }
                } catch (e: Throwable) {
                    errors += e
                }
            }, "worker-$t")
        }
        threads.forEach { it.start() }
        threads.forEach { it.join() }

        assertTrue(
            errors.isEmpty(),
            "多執行緒存取出錯：\n" + errors.joinToString("\n") { it.stackTraceToString() }
        )

        val remaining = db.io { repo.listJson("doc") }
        val deletedPerThread = (0 until perThread).count { it % deleteEvery == 0 }
        assertEquals(2 * (perThread - deletedPerThread), remaining.size())

        // 每筆都還是完整的一列（交易沒有被別條執行緒 rollback 掉）
        val ids = remaining.map { it.asJsonObject.get("id").asString }
        assertEquals(ids.size, ids.toSet().size, "出現重複 id：$ids")
        for (i in 0 until perThread) {
            assertTrue("t0-$i" in ids == (i % deleteEvery != 0), "t0-$i 的存在性錯誤")
        }

        db.close()
        file.delete()
    }
}
