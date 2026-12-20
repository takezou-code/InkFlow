package com.vic.inkflow.flowshell

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.FrameWindowScope
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import com.vic.inkflow.ui.theme.BrandIndigo
import com.vic.inkflow.ui.theme.inkColorScheme
import com.vic.inkflow.ui.theme.toInkColorOrNull
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.awt.datatransfer.DataFlavor
import java.awt.dnd.DnDConstants
import java.awt.dnd.DropTarget
import java.awt.dnd.DropTargetAdapter
import java.awt.dnd.DropTargetDragEvent
import java.awt.dnd.DropTargetDropEvent
import java.awt.event.KeyEvent
import java.io.File
import javax.swing.JOptionPane
import kotlin.system.exitProcess

/**
 * InkFlow Flow 入口：Compose Desktop 桌面框架 ＋ JCEF 文件畫布。
 *
 * 啟動順序（D7）：
 *  1. SingleInstanceGuard — 鎖檔 ~/.inkflow/.flowshell.lock；第二實例直接拒絕。
 *  2. FlowDb — 直連 ~/.inkflow/inkflow.db；legacy/第二殼正在寫 → busy 失敗 → 拒絕啟動。
 *  3. CefHost — windowed 模式（native IME 通路）；natives 從 classpath 解壓，零下載。
 *
 * 架構 C（2026-12-18）：原生 Compose 負責桌面框架（分頁／側欄／選單／狀態列），
 * 網頁只負責文件畫布（書庫／Flow／PDF）。
 */
fun main(args: Array<String>) {
    Thread.setDefaultUncaughtExceptionHandler { thread, err ->
        runCatching {
            java.io.File(FlowDb.inkflowDir, "webui-debug.log").appendText(
                "[${java.time.Instant.now()}] CRASH on ${thread.name}: ${err.stackTraceToString()}\n"
            )
        }
        err.printStackTrace()
    }
    // 自我測試用：--pdf=<documents.uri> 直接開指定 PDF（一般使用者不會用到）。
    val initialPdfUri = args.firstOrNull { it.startsWith("--pdf=") }?.removePrefix("--pdf=")
    // 檔案關聯／命令列：其餘存在的檔案路徑在視窗開好後匯入。
    val initialFiles = args.filter { !it.startsWith("--") && java.io.File(it).isFile }
    runCatching {
        java.io.File(FlowDb.inkflowDir, "webui-debug.log").appendText(
            "[${java.time.Instant.now()}] shell start, args=${args.joinToString(" ")}\n"
        )
    }

    // 1) 新殼單例
    val guard = SingleInstanceGuard(FlowDb.inkflowDir)
    if (!guard.acquired) {
        // 已有實例：把檔案／聚焦要求轉交過去後靜默結束（桌面慣例）。
        val handoff = args.filterNot { it.startsWith("--") }.ifEmpty { listOf(ShellIpc.FOCUS) }
        if (ShellIpc.forward(handoff)) exitProcess(0)
        JOptionPane.showMessageDialog(
            null,
            "InkFlow Flow 已經在執行中。若沒看到視窗，請從工作管理員結束 InkFlow Flow 後再試。",
            "InkFlow Flow",
            JOptionPane.ERROR_MESSAGE
        )
        exitProcess(1)
    }
    // 單例成立後立刻開轉交通道：第二個實例在啟動期間也能把檔案交給我們。
    val incoming = MutableSharedFlow<List<String>>(extraBufferCapacity = 16)
    val ipc = runCatching { ShellIpc.start { lines -> incoming.tryEmit(lines) } }
        .onFailure { DebugLog.w("Ipc", "啟動失敗：${it.message}") }
        .getOrNull()

    // 2) DB（含 D7 busy canary）
    val db = try {
        FlowDb()
    } catch (e: Exception) {
        JOptionPane.showMessageDialog(
            null,
            "無法開啟 inkflow.db：\n${e.message}\n\n可能是桌面版 InkFlow（legacy）或另一個 InkFlow Flow 正在使用。請先關閉後再啟動。",
            "InkFlow Flow",
            JOptionPane.ERROR_MESSAGE
        )
        ipc?.close()
        guard.close()
        exitProcess(1)
    }
    // 唯一的 DB 閘門：所有 JDBC 存取都序列化在一條執行緒上（見 SerialDb）。
    val serialDb = SerialDb(db.connection)
    val repository = JdbcFlowDocumentRepository(serialDb)
    val strokeRepository = JdbcFlowStrokeRepository(serialDb)
    val pdfRepository = PdfRepository(serialDb)
    val pdfStrokeRepository = JdbcPdfStrokeRepository(serialDb)
    val libraryRepository = LibraryRepository(serialDb)
    val pdfAnnotationRepository = JdbcPdfAnnotationRepository(serialDb)
    val pdfOps = PdfOps(pdfRepository)
    // 每日自動備份（失敗不影響啟動，BackupService 內部已 runCatching）。
    BackupService.autoBackupIfDue(SettingsStore().load())
    val rpc = FlowRpc(
        repository, strokeRepository, pdfRepository, pdfStrokeRepository, libraryRepository,
        pdfAnnotationRepository, pdfOps, db = serialDb
    )

    // 3) JCEF（windowed）不再擋在視窗前面：視窗先出，文件引擎在背景初始化
    //    （見 ShellApp 的 cefReady）。這裡只記錄起點給啟動量測。
    val processStart = ProcessHandle.current().info().startInstant().orElse(null)
        ?.toEpochMilli() ?: System.currentTimeMillis()

    val workspaceStore = WorkspaceStore()
    val startup = workspaceStore.load()

    application {
        val windowState = rememberWindowState(
            placement = if (startup.window.maximized) WindowPlacement.Maximized else WindowPlacement.Floating,
            position = startup.window.x?.let { x ->
                startup.window.y?.let { y -> WindowPosition.Absolute(x.dp, y.dp) }
            } ?: WindowPosition.PlatformDefault,
            size = DpSize(startup.window.width.dp, startup.window.height.dp)
        )
        var workspace by remember { mutableStateOf(startup) }
        var pendingExit by remember { mutableStateOf(false) }

        fun quit() {
            val abs = windowState.position as? WindowPosition.Absolute
            val geometry = WindowGeometry(
                x = abs?.x?.value?.toInt(),
                y = abs?.y?.value?.toInt(),
                width = windowState.size.width.value.toInt().takeIf { it > 400 } ?: startup.window.width,
                height = windowState.size.height.value.toInt().takeIf { it > 300 } ?: startup.window.height,
                maximized = windowState.placement == WindowPlacement.Maximized
            )
            workspaceStore.save(workspace.copy(window = geometry))
            ipc?.close()
            CefHost.shutdown()
            serialDb.close()
            guard.close()
            exitApplication()
        }

        Window(
            onCloseRequest = {
                // 未存的分頁先問；已存就照桌面慣例直接結束。
                if (workspace.tabs.any { it.dirty }) pendingExit = true else quit()
            },
            title = "InkFlow Flow",
            undecorated = true,
            state = windowState
        ) {
            // 自繪標題列在 ShellApp 內（必須在 MaterialTheme 之內，否則拿到 M3 預設淺色），
            // 這裡只多疊一層邊緣縮放熱區。
            Box(Modifier.fillMaxSize()) {
                ShellApp(
                workspace = workspace,
                workspaceStore = workspaceStore,
                // 一律以「當下最新的 workspace」為基準做轉換：
                // ShellApp 內的 workspace 是參數快照，非同步程式碼直接拿它
                // read-modify-write 會用舊值蓋掉新分頁。
                updateWorkspace = { transform -> workspace = transform(workspace) },
                rpc = rpc,
                repository = repository,
                pdfRepository = pdfRepository,
                pdfStrokes = pdfStrokeRepository,
                pdfAnnotations = pdfAnnotationRepository,
                serialDb = serialDb,
                initialPdfUri = initialPdfUri,
                initialFiles = initialFiles,
                incoming = incoming,
                processStart = processStart,
                exitRequested = pendingExit,
                onExitConfirm = {
                    pendingExit = false
                    quit()
                },
                onExitCancel = { pendingExit = false },
                onExit = {
                    if (workspace.tabs.any { it.dirty }) pendingExit = true else quit()
                }
                )
                WindowResizeOverlay(window)
            }
        }
    }
}

/**
 * 桌面框架本體：選單列＋分頁列＋側欄＋內容區＋狀態列。
 *
 * 分頁內容**全部保持組成**（非作用中只縮成 0 大小），所以切分頁不會重建 JCEF
 * browser、也不會丢捲動位置與未存的編輯狀態。文件多時記憶體由 Phase 7 的池上限處理。
 */
@Composable
private fun FrameWindowScope.ShellApp(
    workspace: WorkspaceState,
    workspaceStore: WorkspaceStore,
    updateWorkspace: ((WorkspaceState) -> WorkspaceState) -> Unit,
    rpc: FlowRpc,
    repository: JdbcFlowDocumentRepository,
    pdfRepository: PdfRepository,
    pdfStrokes: JdbcPdfStrokeRepository,
    pdfAnnotations: JdbcPdfAnnotationRepository,
    serialDb: SerialDb,
    initialPdfUri: String?,
    initialFiles: List<String>,
    incoming: MutableSharedFlow<List<String>>,
    processStart: Long,
    exitRequested: Boolean,
    onExitConfirm: () -> Unit,
    onExitCancel: () -> Unit,
    onExit: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val settingsStore = remember { SettingsStore() }
    var settings by remember { mutableStateOf(settingsStore.load()) }
    var showAbout by remember { mutableStateOf(false) }
    var showOverflow by remember { mutableStateOf(false) }
    var palette by remember { mutableStateOf<PaletteMode?>(null) }

    // ── 文件引擎（JCEF）背景初始化 ──────────────────────────────
    // 視窗與原生 chrome 先畫，CEF 在背景載入完成後才掛上 webview；
    // 冷啟動因此不必等 Chromium 解壓／初始化。
    var cefReady by remember { mutableStateOf(false) }
    var cefError by remember { mutableStateOf<String?>(null) }
    var cefAttempt by remember { mutableStateOf(0) }
    LaunchedEffect(cefAttempt) {
        cefError = null
        val started = System.currentTimeMillis()
        val result = withContext(Dispatchers.IO) { runCatching { CefHost.ensureStarted() } }
        result.onSuccess {
            cefReady = true
            DebugLog.w(
                "Perf",
                "cef ready in ${System.currentTimeMillis() - started}ms " +
                    "(since process start ${System.currentTimeMillis() - processStart}ms)"
            )
        }.onFailure {
            cefError = it.message ?: "JCEF 初始化失敗"
            DebugLog.w("Perf", "cef init failed: ${it.message}")
        }
    }
    LaunchedEffect(Unit) {
        DebugLog.w("Perf", "window composed (since process start ${System.currentTimeMillis() - processStart}ms)")
    }

    // webui bundle 只解一次，而且在背景：以前每個分頁建立時都在 UI 執行緒重解整個 jar，
    // 就是「點一下畫面白掉、卡住」的來源。
    var bundleReady by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) {
        val started = System.currentTimeMillis()
        bundleReady = withContext(Dispatchers.IO) {
            runCatching { WebBundle.extract(File(FlowDb.inkflowDir, "webcache")) }.isSuccess
        }
        DebugLog.w(
            "Perf",
            "web bundle ready=$bundleReady in ${System.currentTimeMillis() - started}ms"
        )
    }
    // 關閉未存檔分頁前的確認（原生對話框，不用 web 的 beforeunload）。
    var pendingClose by remember { mutableStateOf<String?>(null) }
    // 原生側欄 → 書庫網頁內頁（home／folders／favorites／trash）。
    var libraryNav by remember { mutableStateOf<String?>(null) }
    // 非阻塞通知：顯示在狀態列上方，不蓋 JCEF。
    var toast by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(toast) {
        if (toast != null) {
            delay(4000)
            toast = null
        }
    }
    var paletteDocs by remember { mutableStateOf<List<WorkspaceTab>>(emptyList()) }
    var aiPrompt by remember { mutableStateOf("") }
    var aiReply by remember { mutableStateOf("") }
    // 只組成「曾被開啟過」的分頁；session 還原 8 個分頁時不會一次建 8 個 JCEF。
    var visited by remember { mutableStateOf(setOf(workspace.activeTabId)) }

    val dark = when (settings.mode()) {
        ThemeMode.SYSTEM -> isSystemInDarkTheme()
        ThemeMode.LIGHT -> false
        ThemeMode.DARK -> true
    }

    val activeTab = workspace.tabs.firstOrNull { it.id == workspace.activeTabId }
        ?: workspace.tabs.firstOrNull()

    fun openTab(tab: WorkspaceTab) {
        updateWorkspace { ws ->
            if (ws.tabs.any { it.id == tab.id }) ws.copy(activeTabId = tab.id)
            else ws.copy(tabs = ws.tabs + tab, activeTabId = tab.id)
        }
    }

    /** 單例分頁（AI／設定／計算機）：已存在就啟用，否則建立。 */
    fun openSingleton(tab: WorkspaceTab) = openTab(tab)

    /**
     * 開 AI：若目前是文件分頁，AI 直接分割到右側（文件留在左側）；
     * 否則 AI 成為作用中分頁。這樣「AI 應該在文件旁邊」是預設行為，不是使用者要自己拼。
     */
    fun openAiTab() {
        updateWorkspace { ws ->
            val tabs = if (ws.tabs.any { it.id == WorkspaceState.AI_TAB.id }) ws.tabs
            else ws.tabs + WorkspaceState.AI_TAB
            val active = ws.tabs.firstOrNull { it.id == ws.activeTabId }
            val activeIsDoc = active != null && active.kind != TabKind.AI && active.kind != TabKind.SETTINGS
            if (activeIsDoc) tabs.let { ws.copy(tabs = it, secondaryTabId = WorkspaceState.AI_TAB.id) }
            else ws.copy(tabs = tabs, activeTabId = WorkspaceState.AI_TAB.id)
        }
    }

    fun closeTab(id: String) {
        if (id == WorkspaceState.LIBRARY_TAB_ID) return
        updateWorkspace { ws ->
            val remaining = ws.tabs.filterNot { it.id == id }
            val next = if (ws.activeTabId == id) {
                remaining.lastOrNull()?.id ?: WorkspaceState.LIBRARY_TAB_ID
            } else ws.activeTabId
            ws.copy(
                tabs = remaining,
                activeTabId = next,
                // 右側分割的分頁被關掉（或剛好變成作用中）就取消分割。
                secondaryTabId = ws.secondaryTabId?.takeIf { sid ->
                    sid != next && remaining.any { it.id == sid }
                }
            )
        }
    }

    /** 切換分頁；若點到分割右側那個分頁，就交換兩邊（一個分頁只能有一個 JCEF 實例）。 */
    fun activateTab(id: String) {
        updateWorkspace { ws ->
            if (ws.secondaryTabId == id) ws.copy(activeTabId = id, secondaryTabId = ws.activeTabId)
            else ws.copy(activeTabId = id)
        }
    }

    fun requestClose(id: String) {
        val tab = workspace.tabs.firstOrNull { it.id == id } ?: return
        if (tab.dirty) pendingClose = id else closeTab(id)
    }

    fun cycleTab(delta: Int) {
        updateWorkspace { ws ->
            if (ws.tabs.size < 2) ws
            else {
                val i = ws.tabs.indexOfFirst { it.id == ws.activeTabId }.coerceAtLeast(0)
                ws.copy(activeTabId = ws.tabs[(i + delta + ws.tabs.size) % ws.tabs.size].id)
            }
        }
    }

    fun toggleTheme() {
        val next = if (dark) ThemeMode.LIGHT else ThemeMode.DARK
        val s = settings.copy(theme = next.name)
        settings = s
        settingsStore.save(s)
    }

    fun newFlowTab() {
        scope.launch {
            val doc = withContext(Dispatchers.IO) { serialDb.io { repository.create("未命名") } }
            openTab(WorkspaceState.flowTab(doc.id, doc.title))
        }
    }

    fun importPdfTab() {
        scope.launch {
            val file = DesktopDialogs.pickPdfFile() ?: return@launch
            val dto = withContext(Dispatchers.IO) {
                serialDb.io { pdfRepository.importFile(file, null, null) }
            }
            openTab(WorkspaceState.pdfTab(dto.uri, dto.displayName))
        }
    }

    fun openDoc(id: String, kind: String) {
        if (kind == "pdf") {
            openTab(WorkspaceState.pdfTab(id, id.substringAfterLast('/')))
            return
        }
        openTab(WorkspaceState.flowTab(id))
        scope.launch {
            val title = withContext(Dispatchers.IO) { serialDb.io { repository.getById(id)?.title } }
            if (title != null) {
                updateWorkspace { ws ->
                    ws.copy(tabs = ws.tabs.map { if (it.id == "flow:$id") it.copy(title = title) else it })
                }
            }
        }
    }

    /** 拖放／命令列匯入：PDF 進書庫並開分頁；Markdown 建成 Flow 文件；.inkbak 進設定頁還原。 */
    fun importFiles(files: List<File>) {
        DebugLog.w("Import", files.joinToString { it.name })
        for (file in files) {
            when (file.extension.lowercase()) {
                "pdf" -> scope.launch {
                    val dto = withContext(Dispatchers.IO) {
                        serialDb.io { pdfRepository.importFile(file, null, null) }
                    }
                    openTab(WorkspaceState.pdfTab(dto.uri, dto.displayName))
                }
                "md", "markdown", "txt" -> scope.launch {
                    val text = withContext(Dispatchers.IO) {
                        runCatching { file.readText() }.getOrDefault("")
                    }
                    val title = file.nameWithoutExtension
                    val doc = withContext(Dispatchers.IO) { serialDb.io { repository.create(title) } }
                    if (text.isNotEmpty()) {
                        withContext(Dispatchers.IO) { serialDb.io { repository.save(doc.id, text) } }
                    }
                    openTab(WorkspaceState.flowTab(doc.id, title))
                }
                "inkbak" -> openSingleton(WorkspaceState.SETTINGS_TAB)
                else -> DebugLog.w("Drop", "ignored ${file.name}")
            }
        }
    }

    // 檔案拖進視窗：用 AWT DropTarget（Compose 的跨平台 drag API 對桌面檔案不穩）。
    DisposableEffect(window) {
        val listener = object : DropTargetAdapter() {
            override fun dragOver(dtde: DropTargetDragEvent) {
                if (dtde.isDataFlavorSupported(DataFlavor.javaFileListFlavor)) {
                    dtde.acceptDrag(DnDConstants.ACTION_COPY)
                } else {
                    dtde.rejectDrag()
                }
            }

            override fun drop(dtde: DropTargetDropEvent) {
                try {
                    dtde.acceptDrop(DnDConstants.ACTION_COPY)
                    @Suppress("UNCHECKED_CAST")
                    val files = dtde.transferable
                        .getTransferData(DataFlavor.javaFileListFlavor) as? List<File>
                    if (files != null) {
                        importFiles(files)
                        dtde.dropComplete(true)
                    } else {
                        dtde.dropComplete(false)
                    }
                } catch (e: Exception) {
                    DebugLog.w("Drop", e)
                    dtde.dropComplete(false)
                }
            }
        }
        val target = DropTarget(window, DnDConstants.ACTION_COPY, listener, true)
        onDispose { target.isActive = false }
    }

    // 命令列帶入的檔案（檔案關聯／「用這個程式開啟」）。
    LaunchedEffect(Unit) {
        if (initialFiles.isNotEmpty()) importFiles(initialFiles.map(::File))
    }

    // 第二實例轉交：檔案開分頁；__focus__ 把視窗帶到前景。
    LaunchedEffect(Unit) {
        incoming.collect { lines ->
            if (ShellIpc.FOCUS in lines) {
                window.toFront()
                window.requestFocus()
            }
            val files = lines.filterNot { it == ShellIpc.FOCUS }.map(::File).filter { it.isFile }
            if (files.isNotEmpty()) importFiles(files)
        }
    }

    // 快捷鍵：JCEF 有焦點時 Compose 收不到鍵盤，所以走全域 dispatcher（見 ShellShortcuts）。
    DisposableEffect(Unit) {
        ShellShortcuts.install { e ->
            if (e.keyCode == KeyEvent.VK_ESCAPE) {
                val open = palette != null
                if (open) palette = null
                return@install open
            }
            if (!e.isControlDown) return@install false
            when (e.keyCode) {
                KeyEvent.VK_TAB -> { cycleTab(if (e.isShiftDown) -1 else 1); true }
                KeyEvent.VK_W -> {
                    if (palette != null) palette = null else requestClose(workspace.activeTabId)
                    true
                }
                KeyEvent.VK_P -> { palette = PaletteMode.OPEN_DOC; true }
                KeyEvent.VK_K -> { palette = PaletteMode.COMMANDS; true }
                KeyEvent.VK_N -> { newFlowTab(); true }
                KeyEvent.VK_B -> {
                    updateWorkspace { it.copy(sidebarVisible = !it.sidebarVisible) }; true
                }
                KeyEvent.VK_COMMA -> { openSingleton(WorkspaceState.SETTINGS_TAB); true }
                KeyEvent.VK_T -> { newFlowTab(); true }
                else -> false
            }
        }
        onDispose { ShellShortcuts.uninstall() }
    }

    // 分頁／側欄變更 → 500ms 去抖後落盤（視窗幾何在關窗時另存）。
    LaunchedEffect(workspace.tabs, workspace.activeTabId, workspace.sidebarVisible) {
        delay(500)
        workspaceStore.save(workspace)
    }

    // 只組成看過的分頁。
    LaunchedEffect(workspace.activeTabId) {
        visited = visited + workspace.activeTabId
    }

    // 快速開啟的清單：面板開啟時才查 DB（不佔啟動時間）。
    LaunchedEffect(palette) {
        if (palette == PaletteMode.OPEN_DOC) {
            paletteDocs = withContext(Dispatchers.IO) {
                val flows = serialDb.io { repository.listAlive() }
                    .map { WorkspaceState.flowTab(it.id, it.title) }
                val pdfs = serialDb.io { pdfRepository.list() }
                    .map { WorkspaceState.pdfTab(it.uri, it.displayName) }
                flows + pdfs
            }
        }
    }

    // session 還原：文件已不存在就丟掉那個分頁（不讓一個壞 id 擋住整個工作區）。
    LaunchedEffect(Unit) {
        val snapshot = workspace.tabs
        val invalid = withContext(Dispatchers.IO) {
            snapshot.filter { tab ->
                when (tab.kind) {
                    TabKind.LIBRARY, TabKind.AI, TabKind.SETTINGS, TabKind.CALC -> false
                    TabKind.FLOW -> runCatching {
                        serialDb.io { repository.getById(tab.docId!!) == null }
                    }.getOrDefault(false)
                    TabKind.PDF -> runCatching {
                        serialDb.io { !pdfRepository.resolveFile(tab.docId!!).isFile }
                    }.getOrDefault(false)
                }
            }.map { it.id }.toSet()
        }
        if (invalid.isNotEmpty()) {
            DebugLog.w("Workspace", "session 丟棄失效分頁：$invalid")
            // 只移除「當初判定失效」的 id；期間新開的分頁不受影響。
            updateWorkspace { ws ->
                val tabs = ws.tabs.filterNot { it.id in invalid }
                ws.copy(
                    tabs = tabs,
                    activeTabId = ws.activeTabId.takeIf { id -> tabs.any { it.id == id } }
                        ?: WorkspaceState.LIBRARY_TAB_ID
                )
            }
        }
    }

    // --pdf= 參數：直接開一個 PDF 分頁。
    LaunchedEffect(Unit) {
        if (initialPdfUri != null) openTab(WorkspaceState.pdfTab(initialPdfUri, initialPdfUri.substringAfterLast('/')))
    }

    // 回歸測試用的入口（一般啟動不帶這些環境變數）。
    LaunchedEffect(Unit) {
        if (System.getenv("INKFLOW_TEST_SETTINGS") == "1") openSingleton(WorkspaceState.SETTINGS_TAB)
        if (System.getenv("INKFLOW_TEST_CALC") == "1") openSingleton(WorkspaceState.CALC_TAB)
        if (System.getenv("INKFLOW_TEST_AI") == "1") openAiTab()
    }

    // 網頁回報未存檔狀態 → 對應分頁顯示圓點（docId 對齊，不誤標作用中分頁）。
    rpc.onDocState = { docId, dirty, _ ->
        updateWorkspace { ws ->
            ws.copy(tabs = ws.tabs.map { if (it.docId == docId) it.copy(dirty = dirty) else it })
        }
    }
    rpc.onOpenAi = { openAiTab() }
    rpc.onAiText = { aiPrompt = it }
    rpc.onAiReply = { aiReply = it }

    // 重點色是唯一品牌變數（AGENTS 規則 13）：原生與網頁都由同一個設定推導。
    // 之前原生固定用 InkDarkScheme（#6366F1），網頁卻用設定值（#7c8cff）→ 兩個紫。
    val scheme = inkColorScheme(dark, settings.accentColor.toInkColorOrNull() ?: BrandIndigo)
    val tokens = inkTokensParam(scheme)

    // 視窗／工作列圖示：jpackage 只設定 exe 資源，執行中的視窗仍是 JVM 預設圖示，
    // 這裡明確換成與平板相同的 launcher 圖。提供多尺寸，16px 的標題列才不會糊成一團。
    LaunchedEffect(Unit) {
        runCatching {
            // getScaledInstance(SCALE_SMOOTH) 會掉 alpha（小圖變白底），
            // 所以自己用 Graphics2D 縮到 ARGB 影像上。
            fun scale(
                src: java.awt.image.BufferedImage,
                size: Int
            ): java.awt.image.BufferedImage {
                val out = java.awt.image.BufferedImage(
                    size, size, java.awt.image.BufferedImage.TYPE_INT_ARGB
                )
                val g = out.createGraphics()
                g.setRenderingHint(
                    java.awt.RenderingHints.KEY_INTERPOLATION,
                    java.awt.RenderingHints.VALUE_INTERPOLATION_BICUBIC
                )
                g.setRenderingHint(
                    java.awt.RenderingHints.KEY_ANTIALIASING,
                    java.awt.RenderingHints.VALUE_ANTIALIAS_ON
                )
                g.drawImage(src, 0, 0, size, size, null)
                g.dispose()
                return out
            }

            // 與平板相同的 launcher 圖，所有尺寸都用它。
            val large = javaClass.getResourceAsStream("/inkflow-icon.png")?.use {
                javax.imageio.ImageIO.read(it)
            }
            if (large != null) {
                window.iconImages = listOf(16, 24, 32, 48, 64, 128, 256).map { scale(large, it) }
            }
        }.onFailure { DebugLog.w("Icon", "載入失敗：${it.message}") }
    }

    MaterialTheme(colorScheme = scheme) {
        // 根層用 surface：Material3 的 background（海軍藍）與 surface 系列（鋅灰）
        // 不同色系，而側欄／分頁列／標題列都是 surface；根層若用 background，
        // 內容區就會露出一條不同顏色的底。
        Surface(color = MaterialTheme.colorScheme.surface, modifier = Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize()) {
                // 自繪標題列（無系統標題列；圖示大小由我們決定）。
                ShellTitleBar()
                // 沒有傳統選單列：動作在側欄、快捷鍵與分頁右側的「⋯」。
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TabStrip(
                        tabs = workspace.tabs,
                        activeId = workspace.activeTabId,
                        onActivate = { id -> activateTab(id) },
                        onClose = { id -> requestClose(id) },
                        modifier = Modifier.weight(1f)
                    )
                    Box {
                        InkIconButton(
                            icon = Icons.Filled.MoreHoriz,
                            label = "更多",
                            onClick = { showOverflow = true },
                            size = 30.dp
                        )
                        DropdownMenu(
                            expanded = showOverflow,
                            onDismissRequest = { showOverflow = false }
                        ) {
                            DropdownMenuItem(
                                text = { Text("新增 Flow 文件（Ctrl+N）") },
                                onClick = { showOverflow = false; newFlowTab() }
                            )
                            DropdownMenuItem(
                                text = { Text("匯入 PDF…") },
                                onClick = { showOverflow = false; importPdfTab() }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (workspace.secondaryTabId != null) "取消分割檢視" else "分割檢視"
                                    )
                                },
                                onClick = {
                                    showOverflow = false
                                    updateWorkspace { ws ->
                                        if (ws.secondaryTabId != null) {
                                            ws.copy(secondaryTabId = null)
                                        } else {
                                            val other = ws.tabs.firstOrNull { it.id != ws.activeTabId }
                                            if (other == null) ws else ws.copy(secondaryTabId = other.id)
                                        }
                                    }
                                }
                            )
                            DropdownMenuItem(
                                text = {
                                    Text(
                                        if (workspace.sidebarVisible) "隱藏側欄（Ctrl+B）"
                                        else "顯示側欄（Ctrl+B）"
                                    )
                                },
                                onClick = {
                                    showOverflow = false
                                    updateWorkspace { it.copy(sidebarVisible = !it.sidebarVisible) }
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("計算機") },
                                onClick = {
                                    showOverflow = false
                                    openSingleton(WorkspaceState.CALC_TAB)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("設定（Ctrl+,）") },
                                onClick = {
                                    showOverflow = false
                                    openSingleton(WorkspaceState.SETTINGS_TAB)
                                }
                            )
                            DropdownMenuItem(
                                text = { Text("切換主題") },
                                onClick = { showOverflow = false; toggleTheme() }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("關於 InkFlow Flow") },
                                onClick = { showOverflow = false; showAbout = true }
                            )
                            DropdownMenuItem(
                                text = { Text("開啟 Log 資料夾") },
                                onClick = {
                                    showOverflow = false
                                    runCatching {
                                        java.awt.Desktop.getDesktop().open(FlowDb.inkflowDir)
                                    }
                                }
                            )
                            HorizontalDivider()
                            DropdownMenuItem(
                                text = { Text("結束") },
                                onClick = { showOverflow = false; onExit() }
                            )
                        }
                    }
                }

                Row(Modifier.weight(1f)) {
                    ShellSidebar(
                        visible = workspace.sidebarVisible,
                        tabs = workspace.tabs,
                        activeId = workspace.activeTabId,
                        dark = dark,
                        onActivate = { id -> activateTab(id) },
                        onClose = { id -> requestClose(id) },
                        onOpenSettings = { openSingleton(WorkspaceState.SETTINGS_TAB) },
                        onOpenAi = { openAiTab() },
                        onToggleTheme = { toggleTheme() },
                        onLibraryNav = { libraryNav = it }
                    )

                    Box(Modifier.weight(1f)) {
                        // 一切都是分頁：書庫、文件、AI、設定、計算機。沒有覆蓋層。
                        TabHost(
                            tabs = workspace.tabs,
                            activeId = workspace.activeTabId,
                            visited = visited,
                            rpc = rpc,
                            repository = repository,
                            pdfRepository = pdfRepository,
                            serialDb = serialDb,
                            isDarkTheme = dark,
                            settings = settings,
                            settingsStore = settingsStore,
                            tokens = tokens,
                            cefReady = cefReady,
                            bundleReady = bundleReady,
                            cefError = cefError,
                            onRetryCef = { cefAttempt++ },
                            secondaryId = workspace.secondaryTabId,
                            onSelectSecondary = { id ->
                                updateWorkspace { it.copy(secondaryTabId = id) }
                            },
                            onCloseSplit = { updateWorkspace { it.copy(secondaryTabId = null) } },
                            onOpenDoc = { id, kind -> openDoc(id, kind) },
                            onOpenSettings = { openSingleton(WorkspaceState.SETTINGS_TAB) },
                            onToggleTheme = { toggleTheme() },
                            onOpenCalc = { openSingleton(WorkspaceState.CALC_TAB) },
                            onCloseTab = { id -> requestClose(id) },
                            libraryNav = libraryNav,
                            onLibraryNavConsumed = { libraryNav = null },
                            aiPrompt = aiPrompt,
                            aiReply = aiReply,
                            onSettingsChanged = { settings = it },
                            onRestore = { stagedDb ->
                                serialDb.close()
                                runCatching { stagedDb.copyTo(FlowDb.defaultDbFile(), overwrite = true) }
                                JOptionPane.showMessageDialog(
                                    null, "還原完成，請重新啟動 InkFlow Flow。", "InkFlow Flow",
                                    JOptionPane.INFORMATION_MESSAGE
                                )
                                exitProcess(0)
                            },
                            pdfStrokes = pdfStrokes,
                            pdfAnnotations = pdfAnnotations,
                            onToast = { toast = it }
                        )

                        if (palette != null) {
                            PaletteOverlay(
                                placeholder = if (palette == PaletteMode.OPEN_DOC) {
                                    "輸入檔名或路徑以開啟文件…"
                                } else {
                                    "輸入命令…"
                                },
                                items = if (palette == PaletteMode.OPEN_DOC) {
                                    paletteDocs.map { tab ->
                                        PaletteItem(
                                            key = tab.id,
                                            title = tab.title,
                                            subtitle = if (tab.kind == TabKind.PDF) "PDF" else "Flow 文件"
                                        ) { openTab(tab) }
                                    }
                                } else {
                                    listOf(
                                        PaletteItem("new-flow", "新增 Flow 文件", "Ctrl+N") { newFlowTab() },
                                        PaletteItem("import-pdf", "匯入 PDF…") { importPdfTab() },
                                        PaletteItem("open-doc", "快速開啟文件", "Ctrl+P") {
                                            palette = PaletteMode.OPEN_DOC
                                        },
                                        PaletteItem("settings", "設定", "Ctrl+,") {
                                            openSingleton(WorkspaceState.SETTINGS_TAB)
                                        },
                                        PaletteItem("sidebar", "切換側欄", "Ctrl+B") {
                                            updateWorkspace { it.copy(sidebarVisible = !it.sidebarVisible) }
                                        },
                                        PaletteItem("theme", "切換主題") { toggleTheme() },
                                        PaletteItem("close-tab", "關閉目前分頁", "Ctrl+W") {
                                            closeTab(workspace.activeTabId)
                                        },
                                        PaletteItem("next-tab", "下一個分頁", "Ctrl+Tab") { cycleTab(1) },
                                        PaletteItem("prev-tab", "上一個分頁", "Ctrl+Shift+Tab") { cycleTab(-1) },
                                        PaletteItem("about", "關於 InkFlow Flow") { showAbout = true },
                                        PaletteItem("log", "開啟 Log 資料夾") {
                                            runCatching {
                                                java.awt.Desktop.getDesktop().open(FlowDb.inkflowDir)
                                            }
                                        }
                                    )
                                },
                                onDismiss = { palette = null }
                            )
                        }
                    }
                }

                toast?.let { msg ->
                    Row(
                        Modifier
                            .fillMaxWidth()
                            .background(MaterialTheme.colorScheme.inverseSurface)
                            .padding(horizontal = 12.dp, vertical = 4.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            msg,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.inverseOnSurface,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(onClick = { toast = null }) {
                            Text("關閉", color = MaterialTheme.colorScheme.inversePrimary)
                        }
                    }
                }

                StatusBar(active = activeTab, tabCount = workspace.tabs.size, dark = dark)
            }

            if (exitRequested) {
                val dirty = workspace.tabs.count { it.dirty }
                AlertDialog(
                    onDismissRequest = onExitCancel,
                    title = { Text("結束 InkFlow Flow？") },
                    text = {
                        Text(
                            if (dirty > 0) "$dirty 個分頁還有未存的內容，結束後會遺失。"
                            else "確定要結束嗎？"
                        )
                    },
                    confirmButton = { TextButton(onClick = onExitConfirm) { Text("仍然結束") } },
                    dismissButton = { TextButton(onClick = onExitCancel) { Text("取消") } }
                )
            }

            pendingClose?.let { id ->
                val title = workspace.tabs.firstOrNull { it.id == id }?.title ?: ""
                AlertDialog(
                    onDismissRequest = { pendingClose = null },
                    title = { Text("有未儲存的變更") },
                    text = { Text("「$title」還有未存的內容，關閉後會遺失。") },
                    confirmButton = {
                        TextButton(onClick = { pendingClose = null; closeTab(id) }) { Text("仍然關閉") }
                    },
                    dismissButton = {
                        TextButton(onClick = { pendingClose = null }) { Text("取消") }
                    }
                )
            }

            if (showAbout) {
                AlertDialog(
                    onDismissRequest = { showAbout = false },
                    title = {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            AppIcon(32.dp)
                            Spacer(Modifier.width(10.dp))
                            Text("InkFlow Flow")
                        }
                    },
                    text = {
                        Text(
                            "桌面版 1.0.0\nJCEF / Chromium 152\n\n" +
                                "資料庫：${FlowDb.defaultDbFile().absolutePath}\n" +
                                "Log：${FlowDb.inkflowDir.resolve("webui-debug.log")}"
                        )
                    },
                    confirmButton = { TextButton(onClick = { showAbout = false }) { Text("關閉") } }
                )
            }
        }
    }
}

/** 文件引擎（JCEF）還在背景初始化時的內容區；失敗可重試。 */
@Composable
private fun WebLoading(error: String?, onRetry: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            if (error == null) {
                androidx.compose.material3.CircularProgressIndicator()
                Spacer(Modifier.height(12.dp))
                Text(
                    "正在準備文件引擎…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                Text("文件引擎啟動失敗", style = MaterialTheme.typography.titleSmall)
                Spacer(Modifier.height(4.dp))
                Text(
                    error,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.height(8.dp))
                TextButton(onClick = onRetry) { Text("重試") }
            }
        }
    }
}

/**
 * 分頁內容區：所有分頁都保持組成，非作用中只縮成 0 大小。
 * 這是「切分頁不重建 JCEF」的關鍵。
 */
@Composable
private fun TabHost(
    tabs: List<WorkspaceTab>,
    activeId: String,
    secondaryId: String?,
    onSelectSecondary: (String) -> Unit,
    onCloseSplit: () -> Unit,
    visited: Set<String>,
    rpc: FlowRpc,
    repository: JdbcFlowDocumentRepository,
    pdfRepository: PdfRepository,
    serialDb: SerialDb,
    isDarkTheme: Boolean,
    settings: AppSettings,
    settingsStore: SettingsStore,
    tokens: String,
    cefReady: Boolean,
    bundleReady: Boolean,
    cefError: String?,
    onRetryCef: () -> Unit,
    onOpenDoc: (String, String) -> Unit,
    onOpenSettings: () -> Unit,
    onToggleTheme: () -> Unit,
    onOpenCalc: () -> Unit,
    onCloseTab: (String) -> Unit,
    libraryNav: String?,
    onLibraryNavConsumed: () -> Unit,
    aiPrompt: String,
    aiReply: String,
    onSettingsChanged: (AppSettings) -> Unit,
    onRestore: (File) -> Unit,
    pdfStrokes: JdbcPdfStrokeRepository,
    pdfAnnotations: JdbcPdfAnnotationRepository,
    onToast: (String) -> Unit
) {
    val paneArgs = PaneArgs(
        visited, rpc, repository, pdfRepository, serialDb, isDarkTheme, settings,
        settingsStore, tokens, cefReady, bundleReady, cefError, onRetryCef, onOpenDoc, onOpenSettings,
        onToggleTheme, onOpenCalc, onCloseTab, libraryNav, onLibraryNavConsumed,
        aiPrompt, aiReply, onSettingsChanged, onRestore, pdfStrokes, pdfAnnotations, onToast
    )
    val secondary = secondaryId?.let { id -> tabs.firstOrNull { it.id == id } }

    if (secondary == null) {
        Box(Modifier.fillMaxSize()) {
            for (tab in tabs) TabPane(tab, visible = tab.id == activeId, args = paneArgs)
        }
        return
    }

    Row(Modifier.fillMaxSize()) {
        Box(Modifier.weight(1f).fillMaxHeight()) {
            // 每個分頁只組成一次：右側那個分頁不在左側出現（同文件兩個 JCEF 會互相打架）。
            for (tab in tabs) {
                if (tab.id != secondary.id) {
                    TabPane(tab, visible = tab.id == activeId, args = paneArgs)
                }
            }
        }
        Box(
            Modifier
                .width(1.dp)
                .fillMaxHeight()
                .background(MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
        )
        Column(Modifier.weight(1f).fillMaxHeight()) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(30.dp)
                    .background(MaterialTheme.colorScheme.surface)
                    .padding(start = 10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    secondary.title,
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                var menu by remember { mutableStateOf(false) }
                Box {
                    InkIconButton(
                        icon = Icons.Filled.ArrowDropDown,
                        label = "切換右側分頁",
                        onClick = { menu = true },
                        size = 24.dp
                    )
                    DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                        for (t in tabs) {
                            if (t.id == activeId) continue
                            DropdownMenuItem(
                                text = { Text(t.title) },
                                onClick = { menu = false; onSelectSecondary(t.id) }
                            )
                        }
                    }
                }
                InkIconButton(
                    icon = Icons.Filled.Close,
                    label = "取消分割",
                    onClick = onCloseSplit,
                    size = 24.dp
                )
            }
            Box(Modifier.weight(1f)) {
                TabPane(secondary, visible = true, args = paneArgs)
            }
        }
    }
}

/** TabHost 的參數包：分割檢視時兩個 pane 共用同一份，不用傳兩次。 */
private class PaneArgs(
    val visited: Set<String>,
    val rpc: FlowRpc,
    val repository: JdbcFlowDocumentRepository,
    val pdfRepository: PdfRepository,
    val serialDb: SerialDb,
    val isDarkTheme: Boolean,
    val settings: AppSettings,
    val settingsStore: SettingsStore,
    val tokens: String,
    val cefReady: Boolean,
    val bundleReady: Boolean,
    val cefError: String?,
    val onRetryCef: () -> Unit,
    val onOpenDoc: (String, String) -> Unit,
    val onOpenSettings: () -> Unit,
    val onToggleTheme: () -> Unit,
    val onOpenCalc: () -> Unit,
    val onCloseTab: (String) -> Unit,
    val libraryNav: String?,
    val onLibraryNavConsumed: () -> Unit,
    val aiPrompt: String,
    val aiReply: String,
    val onSettingsChanged: (AppSettings) -> Unit,
    val onRestore: (File) -> Unit,
    val pdfStrokes: JdbcPdfStrokeRepository,
    val pdfAnnotations: JdbcPdfAnnotationRepository,
    val onToast: (String) -> Unit
)

@Composable
private fun TabPane(tab: WorkspaceTab, visible: Boolean, args: PaneArgs) {
    if (!visible && tab.id !in args.visited) return
    key(tab.id) {
        Box(Modifier.then(if (visible) Modifier.fillMaxSize() else Modifier.size(0.dp))) {
            val needsCef = when (tab.kind) {
                TabKind.LIBRARY, TabKind.FLOW, TabKind.PDF, TabKind.AI -> true
                else -> false
            }
            if (needsCef && (!args.cefReady || !args.bundleReady)) {
                WebLoading(args.cefError, args.onRetryCef)
            } else when (tab.kind) {
                // 整個面板留給 AI 網頁：沒有原生按鈕、沒有提示詞注入。
                TabKind.AI -> AiPanel(Modifier.fillMaxSize())
                TabKind.SETTINGS -> SettingsView(
                    settings = args.settings,
                    store = args.settingsStore,
                    onChanged = args.onSettingsChanged,
                    onRestore = args.onRestore,
                    pdfs = args.pdfRepository,
                    pdfStrokes = args.pdfStrokes,
                    pdfAnnotations = args.pdfAnnotations,
                    db = args.serialDb,
                    onToast = args.onToast
                )
                TabKind.CALC -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Surface(
                        modifier = Modifier.width(430.dp).fillMaxHeight(0.94f),
                        shape = RoundedCornerShape(16.dp),
                        tonalElevation = 6.dp,
                        shadowElevation = 12.dp
                    ) {
                        CalculatorPanel(
                            onBack = { args.onCloseTab(tab.id) },
                            initialExpr = System.getenv("INKFLOW_TEST_CALC_EXPR") ?: "",
                            autoEval = System.getenv("INKFLOW_TEST_CALC_EXPR") != null
                        )
                    }
                }
                TabKind.LIBRARY -> LibraryPane(
                    rpc = args.rpc,
                    isDarkTheme = args.isDarkTheme,
                    onOpenDoc = args.onOpenDoc,
                    onOpenSettings = args.onOpenSettings,
                    onToggleTheme = args.onToggleTheme,
                    nav = args.libraryNav,
                    onNavConsumed = args.onLibraryNavConsumed,
                    tokens = args.tokens
                )
                TabKind.FLOW -> FlowEditorPane(
                    docId = tab.docId!!,
                    repository = args.repository,
                    db = args.serialDb,
                    rpc = args.rpc,
                    isDarkTheme = args.isDarkTheme,
                    penWidth = args.settings.penWidth,
                    settings = args.settings,
                    tokens = args.tokens,
                    onBack = { args.onCloseTab(tab.id) }
                )
                TabKind.PDF -> PdfEditorPane(
                    docUri = tab.docId!!,
                    rpc = args.rpc,
                    isDarkTheme = args.isDarkTheme,
                    penWidth = args.settings.penWidth,
                    settings = args.settings,
                    tokens = args.tokens,
                    onBack = { args.onCloseTab(tab.id) },
                    onOpenCalc = args.onOpenCalc
                )
            }
        }
    }
}
