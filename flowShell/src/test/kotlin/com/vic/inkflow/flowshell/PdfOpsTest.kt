package com.vic.inkflow.flowshell

import org.apache.pdfbox.pdmodel.PDDocument
import org.apache.pdfbox.pdmodel.PDPage
import java.io.File
import java.sql.DriverManager
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Android PageOps 對等：PDF 新增/刪除/移動/旋轉/匯出/合併。 */
class PdfOpsTest {

    @Test
    fun `頁面操作與匯出合併`() {
        val dbFile = File.createTempFile("flowops-test", ".db")
        dbFile.delete()
        val mirror = File(System.getProperty("java.io.tmpdir"), "flowops-mirror-${System.nanoTime()}")
        val source = File.createTempFile("flowops-test", ".pdf")
        PDDocument().use { doc ->
            doc.addPage(PDPage())
            doc.addPage(PDPage())
            doc.save(source)
        }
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
            val pdfs = PdfRepository(SerialDb.direct(connection), mirror)
            val ops = PdfOps(pdfs)
            val uri = pdfs.importFile(source, "測試.pdf", null).uri

            assertEquals(2, ops.pageCount(uri))
            assertEquals(3, ops.insertBlankPage(uri, 1))
            assertEquals(3, ops.rotatePage(uri, 1, 90))
            assertEquals(3, ops.movePage(uri, 1, 3))
            assertEquals(2, ops.deletePages(uri, listOf(2)))

            val exported = ops.exportPages(uri, listOf(1), "選取頁.pdf")
            assertEquals(1, ops.pageCount(exported))

            val merged = ops.mergePdfs(listOf(uri, exported), "合併.pdf")
            assertEquals(3, ops.pageCount(merged))
        } finally {
            connection.close()
            mirror.deleteRecursively()
            dbFile.delete()
            source.delete()
        }
    }

    @Test
    fun `空白筆記紙張與指定尺寸插頁`() {
        val dbFile = File.createTempFile("flowpaper-test", ".db")
        dbFile.delete()
        val mirror = File(System.getProperty("java.io.tmpdir"), "flowpaper-mirror-${System.nanoTime()}")
        val connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        connection.createStatement().use { st ->
            st.execute(
                """CREATE TABLE documents (uri TEXT PRIMARY KEY, displayName TEXT NOT NULL,
                    lastOpenedAt INTEGER NOT NULL, lastPageIndex INTEGER NOT NULL DEFAULT 0,
                    isFavorite INTEGER NOT NULL DEFAULT 0, folderId TEXT)"""
            )
        }
        try {
            val pdfs = PdfRepository(SerialDb.direct(connection), mirror)
            val ops = PdfOps(pdfs)
            val a5 = ops.createBlankPdf("A5", "測試 A5", null)
            assertEquals(1, ops.pageCount(a5))
            assertEquals(2, ops.insertBlankPageSized(a5, 1, 612f, 792f))
        } finally {
            connection.close()
            mirror.deleteRecursively()
            dbFile.delete()
        }
    }

    @Test
    fun `向量匯出含筆跡與註解`() {
        val dbFile = File.createTempFile("flowvec-test", ".db")
        dbFile.delete()
        val mirror = File(System.getProperty("java.io.tmpdir"), "flowvec-mirror-${System.nanoTime()}")
        val source = File.createTempFile("flowvec-test", ".pdf")
        PDDocument().use { doc -> doc.addPage(PDPage()); doc.save(source) }
        val connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        connection.createStatement().use { st ->
            st.execute(
                """CREATE TABLE documents (uri TEXT PRIMARY KEY, displayName TEXT NOT NULL,
                    lastOpenedAt INTEGER NOT NULL, lastPageIndex INTEGER NOT NULL DEFAULT 0,
                    isFavorite INTEGER NOT NULL DEFAULT 0, folderId TEXT)"""
            )
        }
        try {
            val pdfs = PdfRepository(SerialDb.direct(connection), mirror)
            val ops = PdfOps(pdfs)
            val uri = pdfs.importFile(source, "測試.pdf", null).uri
            val strokes = com.google.gson.JsonParser.parseString("""
                [{"id":"s1","page":1,"color":"#cf222e","width":2.5,
                  "points":[{"x":0.2,"y":0.2,"w":1},{"x":0.8,"y":0.8,"w":1}]}]
            """.trimIndent()).asJsonArray
            val anns = com.google.gson.JsonParser.parseString("""
                [{"id":"a1","page":1,"kind":"text","data":{"x":0.1,"y":0.1,"text":"Hi","color":"#1f2328"}}]
            """.trimIndent()).asJsonArray
            val out = ops.exportWithInk(uri, listOf(1), strokes, anns, "含註解.pdf")
            assertEquals(1, ops.pageCount(out))
        } finally {
            connection.close()
            mirror.deleteRecursively()
            dbFile.delete()
            source.delete()
        }
    }

    @Test
    fun `PDF 註解整份讀寫一致`() {
        val dbFile = File.createTempFile("flowanno-test", ".db")
        dbFile.delete()
        val connection = DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}")
        connection.createStatement().use { st ->
            st.execute(
                """CREATE TABLE pdf_annotations (
                    id TEXT PRIMARY KEY, doc_uri TEXT NOT NULL, page INTEGER NOT NULL,
                    kind TEXT NOT NULL, data TEXT NOT NULL, created_at INTEGER NOT NULL
                )"""
            )
        }
        try {
            val repo = JdbcPdfAnnotationRepository(SerialDb.direct(connection))
            val json = com.google.gson.JsonParser.parseString("""
                [{"id":"a1","page":2,"kind":"text","data":{"x":0.5,"y":0.25,"text":"你好"}},
                 {"id":"a2","page":3,"kind":"bookmark","data":{"x":0.9,"y":0.1}}]
            """.trimIndent()).asJsonArray
            repo.replaceAll("file:///x.pdf", json)
            val list = com.google.gson.JsonParser.parseString(repo.listJson("file:///x.pdf")).asJsonArray
            assertEquals(2, list.size())
            assertEquals("你好", list[0].asJsonObject.getAsJsonObject("data").get("text").asString)
            repo.replaceAll("file:///x.pdf", com.google.gson.JsonArray())
            assertEquals(0, com.google.gson.JsonParser.parseString(repo.listJson("file:///x.pdf")).asJsonArray.size())
            assertTrue(true)
        } finally {
            connection.close()
            dbFile.delete()
        }
    }
}
