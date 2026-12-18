package com.vic.inkflow.flowshell

import java.io.File
import java.security.MessageDigest
import java.sql.Connection

/**
 * M4a：從桌面既有的 `documents` 表讀 PDF 清單与位元組。
 *
 * 不依賴 desktopApp 模組（那边有别人的脏档）；同一個 SQLite 連線直接查表，
 * schema 只讀、不改。`documentUri` → 本機路徑的規則與 desktopApp 的 LocalImport 一致：
 * `file://` URI 轉成路徑（Windows 的 `/C:/...` 要去掉開頭斜線）。
 */
class PdfRepository(
    private val db: SerialDb,
    private val mirrorRoot: File = File(FlowDb.inkflowDir, "documents")
) {

    // 只在 SerialDb.io 的 DB 執行緒上取用；違反即拋錯（見 SerialDb 說明）。
    private val connection: Connection
        get() {
            db.checkOnDbThread()
            return db.connection
        }

    fun list(): List<PdfDocumentDto> {
        val out = ArrayList<PdfDocumentDto>()
        connection.prepareStatement(
            "SELECT uri, displayName, lastOpenedAt FROM documents ORDER BY lastOpenedAt DESC"
        ).use { ps ->
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    out += PdfDocumentDto(
                        uri = rs.getString("uri"),
                        displayName = rs.getString("displayName"),
                        lastOpenedAt = rs.getLong("lastOpenedAt")
                    )
                }
            }
        }
        return out
    }

    /** 解析 documents.uri → 實際存在的本機檔案（原檔被移動/刪除時退回 mirror）。 */
    fun resolveFile(uri: String): File {
        val source = File(pathOf(uri))
        val mirror = mirrorRoot
        val prefix = suggestedId(uri).take(8)
        return listOf(
            source,
            File(mirror, "${prefix}_${source.name}"),
            // 平板同步下來的鏡像直接用 basename 命名（本機 DB 現況就是這種）。
            File(mirror, source.name)
        ).firstOrNull { it.isFile }
            ?: throw FlowDocumentException("找不到 PDF 檔案：${source.path}（mirror 也沒有）")
    }

    fun loadBytes(uri: String): ByteArray = resolveFile(uri).readBytes()

    /** 與 legacy LocalImport.fromDocumentUri 逐字相同的規則。 */
    private fun pathOf(uri: String): String {
        val trimmed = uri.trim()
        if (!trimmed.startsWith("file://")) return trimmed
        var rest = trimmed.removePrefix("file://")
        // UNC (\\server\share) 保留前綴；只有磁碟機形式要去掉頭頂的斜線。
        if (rest.length > 2 && rest[0] == '/' && rest[2] == ':') rest = rest.substring(1)
        return rest.replace('/', File.separatorChar)
    }

    /**
     * 從 Windows 本機選檔匯入：複製到 ~/.inkflow/documents/<uuid>.pdf，
     * 並在 documents 表建立一筆（uri = file:///...），讓書庫能清單／打開／收藏／搬資料夾。
     * 與 Android 同步下來的 file:///storage/emulated/... 不同，本機匯入的路徑是真的存在。
     */
    fun importFile(source: File, displayName: String?, folderId: String?): PdfDocumentDto {
        if (!source.isFile) throw FlowDocumentException("找不到檔案：${source.path}")
        mirrorRoot.mkdirs()
        val dest = File(mirrorRoot, "${java.util.UUID.randomUUID()}.pdf")
        source.copyTo(dest, overwrite = true)
        val uri = "file:///" + dest.absolutePath.replace('\\', '/')
        val name = displayName?.takeIf { it.isNotBlank() } ?: source.name
        val now = System.currentTimeMillis()
        connection.prepareStatement(
            "INSERT INTO documents (uri, displayName, lastOpenedAt, folderId) VALUES (?, ?, ?, ?)"
        ).use { ps ->
            ps.setString(1, uri)
            ps.setString(2, name)
            ps.setLong(3, now)
            if (folderId == null) ps.setNull(4, java.sql.Types.VARCHAR) else ps.setString(4, folderId)
            ps.executeUpdate()
        }
        DebugLog.w("PdfRepository", "imported ${source.name} -> ${dest.name} (${dest.length()} bytes)")
        return PdfDocumentDto(uri, name, now)
    }

    private fun suggestedId(uri: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
            .digest(uri.trim().lowercase().toByteArray(Charsets.UTF_8))
        return digest.take(16).joinToString("") { "%02x".format(it) }
    }
}

/** 與 webui 的 PDF 清單同構。 */
data class PdfDocumentDto(
    val uri: String,
    val displayName: String,
    val lastOpenedAt: Long
)
