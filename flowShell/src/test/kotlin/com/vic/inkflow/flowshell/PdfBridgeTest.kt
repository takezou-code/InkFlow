package com.vic.inkflow.flowshell

import com.google.gson.JsonParser
import java.io.File
import java.sql.DriverManager
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** M4a：桌面 DB 的 documents 表 → JS 橋的 PDF 清單／位元組路徑。 */
class PdfBridgeTest {

    @Test
    fun `listPdfs 與 loadPdf base64 來回一致`() {
        val dbFile = File.createTempFile("flowpdf-test", ".db")
        dbFile.delete()
        val pdfFile = File.createTempFile("flowpdf-test", ".pdf")
        val payload = "%PDF-1.4 test bytes".toByteArray()
        pdfFile.writeBytes(payload)

        val connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        connection.createStatement().use { st ->
            st.execute(
                "CREATE TABLE documents (uri TEXT PRIMARY KEY, displayName TEXT, lastOpenedAt INTEGER)"
            )
        }
        val uri = "file:///" + pdfFile.absolutePath.replace('\\', '/')
        connection.prepareStatement(
            "INSERT INTO documents (uri, displayName, lastOpenedAt) VALUES (?, ?, ?)"
        ).use { ps ->
            ps.setString(1, uri)
            ps.setString(2, "測試.pdf")
            ps.setLong(3, 1234)
            ps.executeUpdate()
        }

        try {
            val pdfs = PdfRepository(testDb(connection))
            val rpc = FlowRpc(
                JdbcFlowDocumentRepository(testDb(connection)),
                JdbcFlowStrokeRepository(testDb(connection)),
                pdfs,
                JdbcPdfStrokeRepository(testDb(connection)),
                LibraryRepository(testDb(connection)),
                db = testDb(connection)
            )

            val listJson = rpc.dispatch("""{"method":"listPdfs","args":[]}""")
            val list = JsonParser.parseString(listJson).asJsonArray
            assertEquals(1, list.size())
            assertEquals("測試.pdf", list[0].asJsonObject.get("displayName").asString)

            val loadJson = rpc.dispatch(
                "{\"method\":\"loadPdf\",\"args\":[\"$uri\"]}"
            )
            val loaded = JsonParser.parseString(loadJson).asJsonObject
            val bytes = Base64.getDecoder().decode(loaded.get("base64").asString)
            assertEquals(payload.toList(), bytes.toList())
        } finally {
            connection.close()
            dbFile.delete()
            pdfFile.delete()
        }
    }

    @Test
    fun `importFile 複製本機 PDF 並註冊到 documents`() {
        val dbFile = File.createTempFile("flowpdfimport-test", ".db")
        dbFile.delete()
        val source = File.createTempFile("flowpdfimport-test", ".pdf")
        val payload = "%PDF-1.4 imported".toByteArray()
        source.writeBytes(payload)
        val mirror = File(System.getProperty("java.io.tmpdir"), "flowpdfimport-mirror-${System.nanoTime()}")

        val connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        connection.createStatement().use { st ->
            st.execute(
                """CREATE TABLE documents (
                    uri TEXT PRIMARY KEY, displayName TEXT NOT NULL, lastOpenedAt INTEGER NOT NULL,
                    lastPageIndex INTEGER NOT NULL DEFAULT 0, isFavorite INTEGER NOT NULL DEFAULT 0,
                    folderId TEXT
                )"""
            )
        }
        try {
            val pdfs = PdfRepository(testDb(connection), mirror)
            val dto = pdfs.importFile(source, "我的講義.pdf", null)
            assertEquals("我的講義.pdf", dto.displayName)
            assertTrue(dto.uri.startsWith("file:///"))
            // 註冊後 loadPdf 能讀回相同位元組（書庫點開就能看）。
            assertEquals(payload.toList(), pdfs.loadBytes(dto.uri).toList())
            // documents 表真的多了一筆。
            connection.prepareStatement("SELECT displayName FROM documents WHERE uri = ?").use { ps ->
                ps.setString(1, dto.uri)
                ps.executeQuery().use { rs -> assertTrue(rs.next()) }
            }
        } finally {
            connection.close()
            mirror.deleteRecursively()
            dbFile.delete()
            source.delete()
        }
    }

    @Test
    fun `PDF 筆跡 list-save 來回一致且照 doc_uri 隔離`() {
        val dbFile = File.createTempFile("flowpdfink-test", ".db")
        dbFile.delete()
        val connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        connection.createStatement().use { st ->
            st.execute(
                """
                CREATE TABLE pdf_strokes (
                    id TEXT PRIMARY KEY, doc_uri TEXT NOT NULL, page INTEGER NOT NULL,
                    color TEXT NOT NULL, stroke_width REAL NOT NULL,
                    count INTEGER NOT NULL, data BLOB NOT NULL, created_at INTEGER NOT NULL
                )
                """.trimIndent()
            )
        }
        try {
            val repo = JdbcPdfStrokeRepository(testDb(connection))
            val rpc = FlowRpc(
                JdbcFlowDocumentRepository(testDb(connection)),
                JdbcFlowStrokeRepository(testDb(connection)),
                PdfRepository(testDb(connection)),
                repo,
                LibraryRepository(testDb(connection)),
                db = testDb(connection)
            )
            val payload = """[{"id":"s1","page":2,"color":"#cf222e","width":2.5,"points":[{"x":0.12,"y":0.34,"w":1}]}]"""
            val saved = rpc.dispatch(
                "{\"method\":\"savePdfStrokes\",\"args\":[\"doc://A\",$payload]}"
            )
            assertEquals(true, JsonParser.parseString(saved).asJsonObject.get("ok").asBoolean)

            val raw = JsonParser.parseString(
                rpc.dispatch("""{"method":"listPdfStrokes","args":["doc://A"]}""")
            ).asJsonArray
            assertEquals(1, raw.size())
            val s = raw[0].asJsonObject
            assertEquals(2, s.get("page").asInt)
            assertTrue(kotlin.math.abs(s.getAsJsonArray("points")[0].asJsonObject.get("x").asDouble - 0.12) < 0.0001)
            assertEquals(0, JsonParser.parseString(
                rpc.dispatch("""{"method":"listPdfStrokes","args":["doc://B"]}""")
            ).asJsonArray.size())
        } finally {
            connection.close()
            dbFile.delete()
        }
    }

    @Test
    fun `平板 URI 在本機不存在時退回 mirror 同名檔`() {
        val mirror = File.createTempFile("flowmirror", "")
        mirror.delete()
        mirror.mkdirs()
        val name = "mirror-only.pdf"
        val payload = "MIRROR PDF".toByteArray()
        File(mirror, name).writeBytes(payload)

        val repo = PdfRepository(testDb(connectionStub()), mirror)
        val uri = "file:///storage/emulated/0/Android/data/com.vic.inkflow.debug/files/Documents/$name"
        assertTrue(repo.loadBytes(uri).contentEquals(payload))
        mirror.deleteRecursively()
    }

    @Test
    fun `recordDebug 寫日誌不回 error`() {
        val rpc = FlowRpc(
            JdbcFlowDocumentRepository(testDb(connectionStub())),
            JdbcFlowStrokeRepository(testDb(connectionStub())),
            PdfRepository(testDb(connectionStub())),
            JdbcPdfStrokeRepository(testDb(connectionStub())),
            LibraryRepository(testDb(connectionStub())),
            db = testDb()
        )
        val out = rpc.dispatch("""{"method":"recordDebug","args":["hello"]}""")
        assertEquals(true, JsonParser.parseString(out).asJsonObject.get("ok").asBoolean)
    }

    private fun connectionStub(): java.sql.Connection =
        DriverManager.getConnection("jdbc:sqlite::memory:")

    private fun testDb(c: java.sql.Connection = connectionStub()): SerialDb = SerialDb.direct(c)
}
