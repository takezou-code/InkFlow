package com.vic.inkflow.flowshell

import androidx.compose.material3.ColorScheme
import com.google.gson.Gson
import com.vic.inkflow.ui.theme.InkTokens
import java.io.File
import java.net.URLEncoder
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * webview URL 的 `tokens=` 參數：把殼層真正使用的 Material3 主題轉成網頁 CSS 變數。
 * 傳的是同一個 [ColorScheme] 實例，原生與網頁不可能用不同顏色
 * （見 :shared-core 的 InkTokens）。
 */
fun inkTokensParam(scheme: ColorScheme): String =
    "tokens=" + URLEncoder.encode(InkTokens.cssTokensParam(scheme), Charsets.UTF_8)

/**
 * 分頁類型。書庫是固定分頁（不可關），其餘可開可關。
 * AI／設定／計算是「單例分頁」：同一個 kind 只會有一個。
 */
enum class TabKind { LIBRARY, FLOW, PDF, AI, SETTINGS, CALC }

data class WorkspaceTab(
    val id: String,
    val kind: TabKind,
    val title: String,
    /** FLOW＝flow_documents.id；PDF＝documents.uri；LIBRARY＝null。 */
    val docId: String? = null,
    /** web 回報的未存檔狀態；不寫進 session（重啟一律從 DB 內容開始）。 */
    val dirty: Boolean = false
) {
    val closable: Boolean get() = kind != TabKind.LIBRARY
}

data class WindowGeometry(
    val x: Int? = null,
    val y: Int? = null,
    val width: Int = 1600,
    val height: Int = 1000,
    val maximized: Boolean = true
)

data class WorkspaceState(
    val tabs: List<WorkspaceTab> = listOf(LIBRARY_TAB),
    val activeTabId: String = LIBRARY_TAB.id,
    /** 非 null＝分割檢視，右側顯示這個分頁（不可與 activeTabId 相同）。 */
    val secondaryTabId: String? = null,
    val sidebarVisible: Boolean = true,
    val window: WindowGeometry = WindowGeometry()
) {
    companion object {
        const val LIBRARY_TAB_ID = "library"
        val LIBRARY_TAB = WorkspaceTab(LIBRARY_TAB_ID, TabKind.LIBRARY, "書庫")

        fun flowTab(docId: String, title: String = "Flow 文件") =
            WorkspaceTab("flow:$docId", TabKind.FLOW, title, docId)

        fun pdfTab(uri: String, title: String) =
            WorkspaceTab("pdf:$uri", TabKind.PDF, title.ifBlank { "PDF" }, uri)

        val AI_TAB = WorkspaceTab("ai", TabKind.AI, "AI")
        val SETTINGS_TAB = WorkspaceTab("settings", TabKind.SETTINGS, "設定")
        val CALC_TAB = WorkspaceTab("calc", TabKind.CALC, "計算機")
    }
}

/**
 * 工作階段持久化：分頁、作用中分頁、側欄、視窗幾何。
 *
 * - 原子寫（temp + move）：斷電不會留下半個 JSON。
 * - 壞檔容忍：解析失敗就回預設工作區，並把壞檔改名留證，不覆寫掉使用者的原檔。
 * - Gson 用 DTO 手動映射：Kotlin data class 的預設值在 Gson 反序列化時不會生效，
 *   直接餵 state class 會拿到 null enum。
 */
class WorkspaceStore(
    private val file: File = File(FlowDb.inkflowDir, "desktop-session.json")
) {
    private val gson = Gson()

    fun load(): WorkspaceState {
        if (!file.isFile) return WorkspaceState()
        val dto = runCatching { gson.fromJson(file.readText(), SessionDto::class.java) }
            .onFailure {
                DebugLog.w("Workspace", "desktop-session.json 無法解析：${it.message}")
                runCatching { file.renameTo(File(file.parentFile, "${file.name}.bad")) }
            }
            .getOrNull() ?: return WorkspaceState()

        val tabs = ArrayList<WorkspaceTab>()
        tabs += WorkspaceState.LIBRARY_TAB
        for (t in dto.tabs.orEmpty()) {
            val id = t.id?.takeIf { it.isNotBlank() } ?: continue
            if (id == WorkspaceState.LIBRARY_TAB_ID) continue
            val kind = runCatching { TabKind.valueOf(t.kind ?: "") }.getOrNull() ?: continue
            if (kind == TabKind.LIBRARY) continue
            val docId = t.docId?.takeIf { it.isNotBlank() }
            // 文件分頁一定要有 docId；AI／設定／計算機是單例，沒有 docId。
            val singleton = kind == TabKind.AI || kind == TabKind.SETTINGS || kind == TabKind.CALC
            if (!singleton && docId == null) continue
            if (singleton && tabs.any { it.kind == kind }) continue
            if (tabs.any { it.id == id }) continue
            tabs += WorkspaceTab(id, kind, t.title?.takeIf { it.isNotBlank() } ?: "未命名", docId)
        }
        val active = dto.activeTabId?.takeIf { id -> tabs.any { it.id == id } }
            ?: WorkspaceState.LIBRARY_TAB_ID
        // 分割的右側分頁必須存在且不是作用中分頁，否則丟掉（壞 session 不擋啟動）。
        val secondary = dto.secondaryTabId
            ?.takeIf { id -> id != active && tabs.any { it.id == id } }
        val w = dto.window
        return WorkspaceState(
            tabs = tabs,
            activeTabId = active,
            secondaryTabId = secondary,
            sidebarVisible = dto.sidebarVisible ?: true,
            window = WindowGeometry(
                x = w?.x,
                y = w?.y,
                width = w?.width?.takeIf { it in 800..10000 } ?: 1600,
                height = w?.height?.takeIf { it in 600..10000 } ?: 1000,
                maximized = w?.maximized ?: true
            )
        )
    }

    fun save(state: WorkspaceState) {
        runCatching {
            file.parentFile.mkdirs()
            val dto = SessionDto(
                tabs = state.tabs.filter { it.kind != TabKind.LIBRARY }.map {
                    TabDto(it.id, it.kind.name, it.title, it.docId)
                },
                activeTabId = state.activeTabId,
                secondaryTabId = state.secondaryTabId,
                sidebarVisible = state.sidebarVisible,
                window = WindowDto(
                    state.window.x, state.window.y, state.window.width,
                    state.window.height, state.window.maximized
                )
            )
            val tmp = File(file.parentFile, "${file.name}.tmp")
            tmp.writeText(gson.toJson(dto))
            runCatching {
                Files.move(
                    tmp.toPath(), file.toPath(),
                    StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
                )
            }.onFailure {
                tmp.copyTo(file, overwrite = true)
                tmp.delete()
            }
        }.onFailure { DebugLog.w("Workspace", "session 存檔失敗：${it.message}") }
    }

    private data class SessionDto(
        val tabs: List<TabDto>? = null,
        val activeTabId: String? = null,
        val secondaryTabId: String? = null,
        val sidebarVisible: Boolean? = null,
        val window: WindowDto? = null
    )

    private data class TabDto(
        val id: String? = null,
        val kind: String? = null,
        val title: String? = null,
        val docId: String? = null
    )

    private data class WindowDto(
        val x: Int? = null,
        val y: Int? = null,
        val width: Int? = null,
        val height: Int? = null,
        val maximized: Boolean? = null
    )
}
