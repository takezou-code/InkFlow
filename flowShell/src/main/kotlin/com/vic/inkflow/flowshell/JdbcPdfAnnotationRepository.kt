package com.vic.inkflow.flowshell

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import java.sql.Connection

/**
 * PDF 註解的整體式持久化：文字/形狀/螢光筆/印章/書籤/圖片，一頁一筆 JSON。
 * 低頻整份讀寫（與 ink 的 listStrokes/saveStrokes 同一策略），避免 hot path 過橋。
 */
class JdbcPdfAnnotationRepository(private val db: SerialDb) {

    // 只在 SerialDb.io 的 DB 執行緒上取用；違反即拋錯（見 SerialDb 說明）。
    private val connection: Connection
        get() {
            db.checkOnDbThread()
            return db.connection
        }
    private val gson = Gson()

    fun listJson(docUri: String): String {
        val out = JsonArray()
        connection.prepareStatement(
            "SELECT id, page, kind, data FROM pdf_annotations WHERE doc_uri = ? ORDER BY page, created_at"
        ).use { ps ->
            ps.setString(1, docUri)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    out.add(JsonObject().apply {
                        addProperty("id", rs.getString("id"))
                        addProperty("page", rs.getInt("page"))
                        addProperty("kind", rs.getString("kind"))
                        add("data", gson.fromJson(rs.getString("data"), JsonObject::class.java))
                    })
                }
            }
        }
        return out.toString()
    }

    /** webui 傳整份文件的註解陣列，先刪後插（ Transaction，壞資料不寫入）。 */
    fun replaceAll(docUri: String, items: JsonArray) {
        connection.autoCommit = false
        try {
            connection.prepareStatement("DELETE FROM pdf_annotations WHERE doc_uri = ?").use { ps ->
                ps.setString(1, docUri)
                ps.executeUpdate()
            }
            val insert = connection.prepareStatement(
                "INSERT INTO pdf_annotations (id, doc_uri, page, kind, data, created_at) VALUES (?, ?, ?, ?, ?, ?)"
            )
            insert.use { ps ->
                for (element in items) {
                    if (!element.isJsonObject) continue
                    val o = element.asJsonObject
                    val id = o.get("id")?.asString ?: continue
                    val page = o.get("page")?.asInt ?: continue
                    val kind = o.get("kind")?.asString ?: continue
                    val data = o.get("data")?.takeIf { it.isJsonObject }?.toString() ?: "{}"
                    ps.setString(1, id)
                    ps.setString(2, docUri)
                    ps.setInt(3, page)
                    ps.setString(4, kind)
                    ps.setString(5, data)
                    ps.setLong(6, System.currentTimeMillis())
                    ps.addBatch()
                }
                ps.executeBatch()
            }
            connection.commit()
        } catch (e: Exception) {
            connection.rollback()
            throw e
        } finally {
            connection.autoCommit = true
        }
    }
}
