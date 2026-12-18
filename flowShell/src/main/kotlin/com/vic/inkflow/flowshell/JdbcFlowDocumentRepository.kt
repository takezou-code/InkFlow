package com.vic.inkflow.flowshell

import java.security.SecureRandom
import java.sql.Connection
import java.sql.ResultSet

/**
 * Flow 文件 JDBC 存取邊界（與 Android RoomFlowDocumentRepository 同一語義）。
 *
 * 保存語義（spec §7）：版本前進 `version = version + 1`（SQL 原子，讀 DB 當下值），
 * versionNonce 換新（SecureRandom，同 MergeVersion.nextNonce）；Flow v1 無跨端同步（D4）。
 * 8MB 上限與 DB CHECK(length(markdown) <= 8388608) 一致（字元數），先擋再寫。
 */
class JdbcFlowDocumentRepository(private val db: SerialDb) {

    // 只在 SerialDb.io 的 DB 執行緒上取用；違反即拋錯（見 SerialDb 說明）。
    private val connection: Connection
        get() {
            db.checkOnDbThread()
            return db.connection
        }

    fun listAlive(): List<FlowDocument> {
        connection.prepareStatement(
            "SELECT * FROM flow_documents WHERE deleted_at IS NULL ORDER BY updated_at DESC"
        ).use { ps ->
            ps.executeQuery().use { rs ->
                val out = mutableListOf<FlowDocument>()
                while (rs.next()) out += rs.toFlowDocument()
                return out
            }
        }
    }

    fun getById(id: String): FlowDocument? {
        // 墓碑不可見（與 Android getById + deletedAt != null 過濾一致）
        connection.prepareStatement("SELECT * FROM flow_documents WHERE id = ? AND deleted_at IS NULL").use { ps ->
            ps.setString(1, id)
            ps.executeQuery().use { rs -> return if (rs.next()) rs.toFlowDocument() else null }
        }
    }

    fun create(title: String): FlowDocument {
        val id = java.util.UUID.randomUUID().toString()
        val now = System.currentTimeMillis()
        val t = title.trim().ifEmpty { "未命名" }
        connection.prepareStatement(
            """
            INSERT INTO flow_documents (id, title, markdown, created_at, updated_at, version, versionNonce)
            VALUES (?, ?, '', ?, ?, 1, ?)
            """.trimIndent()
        ).use { ps ->
            ps.setString(1, id)
            ps.setString(2, t)
            ps.setLong(3, now)
            ps.setLong(4, now)
            ps.setInt(5, nextNonce())
            ps.executeUpdate()
        }
        return getById(id)!!
    }

    /**
     * 存檔：8MB 字元上限先擋；`version = version + 1` 原子前進；新 nonce。
     * @throws FlowDocumentException 文件不存在（墓碑/不存在）或超過大小上限
     */
    fun save(id: String, markdown: String): FlowDocument {
        if (markdown.length > MAX_MARKDOWN_CHARS) {
            throw FlowDocumentException("文件超過 8MB 上限，此次未寫入。請先下載 .md 備份。")
        }
        val now = System.currentTimeMillis()
        val updated = connection.prepareStatement(
            "UPDATE flow_documents SET markdown = ?, updated_at = ?, version = version + 1, versionNonce = ? " +
                "WHERE id = ? AND deleted_at IS NULL"
        ).use { ps ->
            ps.setString(1, markdown)
            ps.setLong(2, now)
            ps.setInt(3, nextNonce())
            ps.setString(4, id)
            ps.executeUpdate()
        }
        if (updated == 0) throw FlowDocumentException("找不到文件：$id（可能已刪除）")
        return getById(id) ?: throw FlowDocumentException("找不到文件：$id（可能已刪除）")
    }

    fun rename(id: String, title: String): FlowDocument {
        val updated = connection.prepareStatement(
            "UPDATE flow_documents SET title = ?, updated_at = ? WHERE id = ? AND deleted_at IS NULL"
        ).use { ps ->
            ps.setString(1, title.trim().ifEmpty { "未命名" })
            ps.setLong(2, System.currentTimeMillis())
            ps.setString(3, id)
            ps.executeUpdate()
        }
        if (updated == 0) throw FlowDocumentException("找不到文件：$id（可能已刪除）")
        return getById(id) ?: throw FlowDocumentException("找不到文件：$id（可能已刪除）")
    }

    /** 墓碑（軟刪除）。Flow v1 無同步，僅本機過濾與 M5 前置。 */
    fun remove(id: String) {
        val updated = connection.prepareStatement(
            "UPDATE flow_documents SET deleted_at = ? WHERE id = ? AND deleted_at IS NULL"
        ).use { ps ->
            ps.setLong(1, System.currentTimeMillis())
            ps.setString(2, id)
            ps.executeUpdate()
        }
        if (updated == 0) throw FlowDocumentException("找不到文件：$id（可能已刪除）")
    }

    private fun ResultSet.toFlowDocument() = FlowDocument(
        id = getString("id"),
        title = getString("title"),
        markdown = getString("markdown"),
        version = getInt("version"),
        updatedAt = getLong("updated_at")
    )

    companion object {
        const val MAX_MARKDOWN_CHARS = 8 * 1024 * 1024
        private val random = SecureRandom()
        private fun nextNonce(): Int = random.nextInt()
    }
}

/** 與 webui/bridge/bridge.ts 的 FlowDoc 同構（id/title/markdown/version/updatedAt）。 */
data class FlowDocument(
    val id: String,
    val title: String,
    val markdown: String,
    val version: Int,
    val updatedAt: Long
)

class FlowDocumentException(message: String) : Exception(message)
