package com.vic.inkflow.flowshell

import com.google.gson.Gson
import com.google.gson.GsonBuilder
import java.sql.Connection

/**
 * 書庫統一資料來源（與 Android 相同功能：首頁/資料夾/收藏/垃圾桶）。
 * Flow 文件在 flow_documents，PDF 在 documents；兩邊都對應到同一個 LibraryDoc。
 */
class LibraryRepository(private val db: SerialDb) {

    // 只在 SerialDb.io 的 DB 執行緒上取用；違反即拋錯（見 SerialDb 說明）。
    private val connection: Connection
        get() {
            db.checkOnDbThread()
            return db.connection
        }
    private val gson = GsonBuilder().serializeNulls().create()

    fun stateJson(): String {
        val folders = ArrayList<Map<String, Any?>>()
        connection.prepareStatement("SELECT id, name, sortOrder FROM folders ORDER BY sortOrder, name").use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) folders.add(
                    mapOf("id" to rs.getString("id"), "name" to rs.getString("name"), "sortOrder" to rs.getInt("sortOrder"), "color" to "#7c8cff")
                )
            }
        }
        val docs = ArrayList<Map<String, Any?>>()
        // Flow 文件
        connection.prepareStatement(
            "SELECT id, title, created_at, updated_at, version, deleted_at, folder_id, is_favorite FROM flow_documents"
        ).use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    val deleted = rs.getLong("deleted_at")
                    docs.add(mapOf(
                        "id" to rs.getString("id"), "title" to rs.getString("title"), "kind" to "flow",
                        "folderId" to rs.getString("folder_id"), "favorite" to (rs.getInt("is_favorite") == 1),
                        "trashed" to (deleted != 0L), "deletedAt" to if (deleted == 0L) null else deleted,
                        "updatedAt" to rs.getLong("updated_at"),
                        "createdAt" to rs.getLong("created_at"), "version" to rs.getInt("version")
                    ))
                }
            }
        }
        // PDF 文件
        connection.prepareStatement(
            "SELECT uri, displayName, lastOpenedAt, isFavorite, folderId FROM documents"
        ).use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    docs.add(mapOf(
                        "id" to rs.getString("uri"), "title" to rs.getString("displayName"), "kind" to "pdf",
                        "folderId" to rs.getString("folderId"), "favorite" to (rs.getInt("isFavorite") == 1),
                        "trashed" to false, "deletedAt" to null,
                        "updatedAt" to rs.getLong("lastOpenedAt"),
                        "createdAt" to rs.getLong("lastOpenedAt"), "version" to 1
                    ))
                }
            }
        }
        return gson.toJson(mapOf(
            "docs" to docs, "folders" to folders, "trashRetentionDays" to 30
        ))
    }

    fun createDoc(kind: String, title: String, folderId: String?): String {
        val id = "doc-" + System.currentTimeMillis() + "-" + (Math.random() * 1000).toInt()
        if (kind == "flow") {
            connection.prepareStatement(
                "INSERT INTO flow_documents (id, title, markdown, created_at, updated_at, version, folder_id, is_favorite) VALUES (?, ?, '', ?, ?, 1, ?, 0)"
            ).use { ps ->
                ps.setString(1, id); ps.setString(2, title); ps.setLong(3, System.currentTimeMillis())
                ps.setLong(4, System.currentTimeMillis())
                if (folderId == null) ps.setNull(5, java.sql.Types.VARCHAR) else ps.setString(5, folderId)
                ps.executeUpdate()
            }
        } else {
            // PDF 是唯讀鏡像；這裡不真正建檔，回一個假 id 讓 UI 不崩（真實匯入另做）。
            DebugLog.w("Library", "createDoc pdf not implemented (readonly mirror)")
        }
        return id
    }

    fun renameDoc(id: String, title: String) {
        connection.prepareStatement("UPDATE flow_documents SET title = ?, updated_at = ? WHERE id = ?").use { ps ->
            ps.setString(1, title); ps.setLong(2, System.currentTimeMillis()); ps.setString(3, id); ps.executeUpdate()
        }
        connection.prepareStatement("UPDATE documents SET displayName = ? WHERE uri = ?").use { ps ->
            ps.setString(1, title); ps.setString(2, id); ps.executeUpdate()
        }
    }

    fun moveDoc(id: String, folderId: String?) {
        connection.prepareStatement("UPDATE flow_documents SET folder_id = ? WHERE id = ?").use { ps ->
            if (folderId == null) ps.setNull(1, java.sql.Types.VARCHAR) else ps.setString(1, folderId)
            ps.setString(2, id); ps.executeUpdate()
        }
        connection.prepareStatement("UPDATE documents SET folderId = ? WHERE uri = ?").use { ps ->
            if (folderId == null) ps.setNull(1, java.sql.Types.VARCHAR) else ps.setString(1, folderId)
            ps.setString(2, id); ps.executeUpdate()
        }
    }

    fun toggleFavorite(id: String, favorite: Boolean) {
        connection.prepareStatement("UPDATE flow_documents SET is_favorite = ? WHERE id = ?").use { ps ->
            ps.setInt(1, if (favorite) 1 else 0); ps.setString(2, id); ps.executeUpdate()
        }
        connection.prepareStatement("UPDATE documents SET isFavorite = ? WHERE uri = ?").use { ps ->
            ps.setInt(1, if (favorite) 1 else 0); ps.setString(2, id); ps.executeUpdate()
        }
    }

    fun trashDoc(id: String) {
        connection.prepareStatement("UPDATE flow_documents SET deleted_at = ? WHERE id = ?").use { ps ->
            ps.setLong(1, System.currentTimeMillis()); ps.setString(2, id); ps.executeUpdate()
        }
    }

    fun restoreDoc(id: String) {
        connection.prepareStatement("UPDATE flow_documents SET deleted_at = NULL WHERE id = ?").use { ps ->
            ps.setString(1, id); ps.executeUpdate()
        }
    }

    fun purgeDoc(id: String) {
        connection.prepareStatement("DELETE FROM flow_documents WHERE id = ?").use { ps ->
            ps.setString(1, id); ps.executeUpdate()
        }
        connection.prepareStatement("DELETE FROM flow_strokes WHERE doc_id = ?").use { ps ->
            ps.setString(1, id); ps.executeUpdate()
        }
    }

    fun purgeAll() {
        connection.prepareStatement("DELETE FROM flow_documents WHERE deleted_at IS NOT NULL").use { it.executeUpdate() }
    }

    fun createFolder(name: String): String {
        val id = "f-" + System.currentTimeMillis()
        connection.prepareStatement(
            "INSERT INTO folders (id, name, parentFolderId, sortOrder, createdAt, updatedAt) VALUES (?, ?, NULL, ?, ?, ?)"
        ).use { ps ->
            ps.setString(1, id); ps.setString(2, name)
            ps.setInt(3, 0); ps.setLong(4, System.currentTimeMillis()); ps.setLong(5, System.currentTimeMillis())
            ps.executeUpdate()
        }
        return id
    }

    /** 資料夾上移／下移（Android onMoveFolder 對等，交換 sortOrder）。 */
    fun moveFolder(id: String, up: Boolean) {
        val rows = ArrayList<Pair<String, Int>>()
        connection.prepareStatement("SELECT id, sortOrder FROM folders ORDER BY sortOrder, id").use { ps ->
            ps.executeQuery().use { rs -> while (rs.next()) rows += rs.getString("id") to rs.getInt("sortOrder") }
        }
        val i = rows.indexOfFirst { it.first == id }
        val j = if (up) i - 1 else i + 1
        if (i < 0 || j < 0 || j >= rows.size) return
        val a = rows[i]; val b = rows[j]
        connection.prepareStatement("UPDATE folders SET sortOrder = ? WHERE id = ?").use { ps ->
            ps.setInt(1, b.second); ps.setString(2, a.first); ps.executeUpdate()
            ps.setInt(1, a.second); ps.setString(2, b.first); ps.executeUpdate()
        }
    }

    fun moveFolderToParent(id: String, parentId: String?) {
        connection.prepareStatement("UPDATE folders SET parentFolderId = ?, updatedAt = ? WHERE id = ?").use { ps ->
            if (parentId == null) ps.setNull(1, java.sql.Types.VARCHAR) else ps.setString(1, parentId)
            ps.setLong(2, System.currentTimeMillis()); ps.setString(3, id); ps.executeUpdate()
        }
    }

    fun renameFolder(id: String, name: String) {
        connection.prepareStatement("UPDATE folders SET name = ?, updatedAt = ? WHERE id = ?").use { ps ->
            ps.setString(1, name); ps.setLong(2, System.currentTimeMillis()); ps.setString(3, id); ps.executeUpdate()
        }
    }

    fun deleteFolder(id: String) {
        connection.prepareStatement("UPDATE flow_documents SET folder_id = NULL WHERE folder_id = ?").use { ps ->
            ps.setString(1, id); ps.executeUpdate()
        }
        connection.prepareStatement("UPDATE documents SET folderId = NULL WHERE folderId = ?").use { ps ->
            ps.setString(1, id); ps.executeUpdate()
        }
        connection.prepareStatement("DELETE FROM folders WHERE id = ?").use { ps ->
            ps.setString(1, id); ps.executeUpdate()
        }
    }

    fun resolveDoc(id: String): DocTarget? {
        connection.prepareStatement("SELECT id, kind FROM (SELECT id, 'flow' kind FROM flow_documents WHERE id = ? UNION SELECT uri id, 'pdf' kind FROM documents WHERE uri = ?)").use { ps ->
            ps.setString(1, id); ps.setString(2, id)
            ps.executeQuery().use { rs ->
                if (rs.next()) return DocTarget(rs.getString("id"), rs.getString("kind"))
            }
        }
        return null
    }

    data class DocTarget(val id: String, val kind: String)
}
