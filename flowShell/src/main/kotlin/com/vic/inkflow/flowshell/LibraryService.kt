package com.vic.inkflow.flowshell

import com.google.gson.JsonObject
import com.google.gson.JsonParser
import java.io.File

/**
 * 書庫的應用層：`LibraryRepository` 只管資料列，這裡處理跨 repository 的動作
 * （PDF 匯入、匯出、Flow 文件讀取）。`FlowRpc` 只做 method 分派。
 */
class LibraryService(
    private val library: LibraryRepository,
    private val repository: JdbcFlowDocumentRepository,
    private val pdfs: PdfRepository
) {

    fun stateJson(): String = JsonParser.parseString(library.stateJson()).asJsonObject.toString()

    fun resolveDoc(id: String): LibraryRepository.DocTarget? = library.resolveDoc(id)

    fun createFlowDoc(kind: String, title: String, folderId: String?): String =
        library.createDoc(kind, title, folderId)

    fun createPdfDoc(source: File, title: String, folderId: String?): String =
        pdfs.importFile(source, title, folderId).uri

    fun renameDoc(id: String, title: String) = library.renameDoc(id, title)

    fun moveDoc(id: String, folderId: String?) = library.moveDoc(id, folderId)

    fun toggleFavorite(id: String, favorite: Boolean) = library.toggleFavorite(id, favorite)

    fun trashDoc(id: String) = library.trashDoc(id)

    fun restoreDoc(id: String) = library.restoreDoc(id)

    fun purgeDoc(id: String) = library.purgeDoc(id)

    fun purgeAll() = library.purgeAll()

    fun createFolder(name: String): String {
        val id = library.createFolder(name)
        return JsonObject().apply {
            addProperty("id", id)
            addProperty("name", name)
            addProperty("sortOrder", 0)
            addProperty("color", "#7c8cff")
        }.toString()
    }

    fun renameFolder(id: String, name: String) = library.renameFolder(id, name)

    fun deleteFolder(id: String) = library.deleteFolder(id)

    fun moveFolder(id: String, up: Boolean) = library.moveFolder(id, up)

    fun moveFolderToParent(id: String, parentId: String?) = library.moveFolderToParent(id, parentId)

    /** 匯出到使用者選定的檔案：PDF 複製原檔，Flow 寫出 Markdown。 */
    fun exportDoc(id: String, kind: String, target: File) {
        if (kind == "pdf") {
            pdfs.resolveFile(id).copyTo(target, overwrite = true)
        } else {
            target.writeText(repository.getById(id)?.markdown ?: "")
        }
        DebugLog.w("libraryExportDoc", "$id -> ${target.path}")
    }
}
