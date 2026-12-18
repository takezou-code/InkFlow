package com.vic.inkflow.flowshell

import com.google.gson.JsonParser
import java.io.File
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** 書庫功能對等驗證：資料夾/新增/收藏/移動/垃圾桶/還原/清除。 */
class LibraryRepositoryTest {

    private fun freshDb(): java.sql.Connection {
        val f = File.createTempFile("lib-test", ".db"); f.delete()
        val c = DriverManager.getConnection("jdbc:sqlite:${f.absolutePath}")
        c.createStatement().use { st ->
            st.execute("CREATE TABLE flow_documents (id TEXT PRIMARY KEY, title TEXT, markdown TEXT, created_at INTEGER, updated_at INTEGER, version INTEGER DEFAULT 1, deleted_at INTEGER, folder_id TEXT, is_favorite INTEGER DEFAULT 0)")
            st.execute("CREATE TABLE documents (uri TEXT PRIMARY KEY, displayName TEXT, lastOpenedAt INTEGER, isFavorite INTEGER DEFAULT 0, folderId TEXT)")
            st.execute("CREATE TABLE folders (id TEXT PRIMARY KEY, name TEXT, parentFolderId TEXT, sortOrder INTEGER, createdAt INTEGER, updatedAt INTEGER)")
            st.execute("CREATE TABLE flow_strokes (id TEXT PRIMARY KEY, doc_id TEXT)")
        }
        return c
    }

    @Test
    fun `完整書庫操作流程`() {
        val c = freshDb()
        val db = SerialDb.direct(c)
        try {
            val repo = LibraryRepository(db)
            val rpc = FlowRpc(JdbcFlowDocumentRepository(db), JdbcFlowStrokeRepository(db), PdfRepository(db), JdbcPdfStrokeRepository(db), repo, db = db)

            // 新增資料夾
            val f = JsonParser.parseString(rpc.dispatch("""{"method":"libraryCreateFolder","args":["線代"]}""")).asJsonObject
            val fid = f.get("id").asString

            // 新增 Flow 文件到資料夾
            val d = JsonParser.parseString(rpc.dispatch("""{"method":"libraryCreateDoc","args":["flow","期中考",$fid]}""")).asJsonObject
            val did = d.get("id").asString

            // state 看到它、且資料夾對
            var state = JsonParser.parseString(rpc.dispatch("""{"method":"libraryState","args":[]}""")).asJsonObject
            assertEquals(1, state.getAsJsonArray("docs").size())
            assertEquals(1, state.getAsJsonArray("folders").size())
            assertEquals(fid, state.getAsJsonArray("docs")[0].asJsonObject.get("folderId").asString)

            // 收藏
            rpc.dispatch("""{"method":"libraryFavorite","args":["$did",true]}""")
            state = JsonParser.parseString(rpc.dispatch("""{"method":"libraryState","args":[]}""")).asJsonObject
            assertTrue(state.getAsJsonArray("docs")[0].asJsonObject.get("favorite").asBoolean)

            // 垃圾桶 → state 標 trashed → 還原
            rpc.dispatch("""{"method":"libraryTrash","args":["$did"]}""")
            state = JsonParser.parseString(rpc.dispatch("""{"method":"libraryState","args":[]}""")).asJsonObject
            assertTrue(state.getAsJsonArray("docs")[0].asJsonObject.get("trashed").asBoolean)
            rpc.dispatch("""{"method":"libraryRestore","args":["$did"]}""")
            state = JsonParser.parseString(rpc.dispatch("""{"method":"libraryState","args":[]}""")).asJsonObject
            assertTrue(!state.getAsJsonArray("docs")[0].asJsonObject.get("trashed").asBoolean)

            // 移動到未分類
            rpc.dispatch("""{"method":"libraryMoveDoc","args":["$did",null]}""")
            state = JsonParser.parseString(rpc.dispatch("""{"method":"libraryState","args":[]}""")).asJsonObject
            val folderEl = state.getAsJsonArray("docs")[0].asJsonObject.get("folderId")
            assertTrue(folderEl == null || folderEl.isJsonNull) // Gson 省略 null 鍵
        } finally { c.close() }
    }

    @Test
    fun `libraryOpenDoc 觸發殼層回呼且解析正確文件類型`() {
        val c = freshDb()
        val db = SerialDb.direct(c)
        try {
            c.createStatement().use {
                it.execute("INSERT INTO flow_documents (id,title,markdown,created_at,updated_at) VALUES ('flow-1','F','',0,0)")
                it.execute("INSERT INTO documents (uri,displayName,lastOpenedAt) VALUES ('file:///pdf-1','P',0)")
            }
            val rpc = FlowRpc(JdbcFlowDocumentRepository(db), JdbcFlowStrokeRepository(db), PdfRepository(db), JdbcPdfStrokeRepository(db), LibraryRepository(db), db = db)
            var opened: Pair<String, String>? = null
            rpc.onOpenDoc = { id ->
                val t = rpc.resolveDoc(id)
                if (t != null) opened = Pair(t.id, t.kind)
            }
            rpc.dispatch("""{"method":"libraryOpenDoc","args":["flow-1"]}""")
            assertEquals(Pair("flow-1", "flow"), opened)
            rpc.dispatch("""{"method":"libraryOpenDoc","args":["file:///pdf-1"]}""")
            assertEquals(Pair("file:///pdf-1", "pdf"), opened)

            var settingsOpened = false
            rpc.onOpenSettings = { settingsOpened = true }
            rpc.dispatch("""{"method":"libraryOpenSettings","args":[]}""")
            assertTrue(settingsOpened)

            var themeToggled = false
            rpc.onToggleTheme = { themeToggled = true }
            rpc.dispatch("""{"method":"libraryToggleTheme","args":[]}""")
            assertTrue(themeToggled)
        } finally { c.close() }
    }
}
