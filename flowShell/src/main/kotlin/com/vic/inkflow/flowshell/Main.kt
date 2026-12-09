package com.vic.inkflow.flowshell

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.application
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.rememberWindowState
import com.vic.inkflow.ui.theme.InkDarkScheme
import com.vic.inkflow.ui.theme.InkLightScheme
import javax.swing.JOptionPane
import kotlin.system.exitProcess

/**
 * InkFlow Flow（M3 新殼）入口：Compose Desktop 薄殼 ＋ JCEF windowed。
 *
 * 啟動順序（D7）：
 *  1. SingleInstanceGuard — 鎖檔 ~/.inkflow/.flowshell.lock；第二實例直接拒絕。
 *  2. FlowDb — 直連 ~/.inkflow/inkflow.db；legacy/第二殼正在寫 → busy 失敗 → 拒絕啟動。
 *  3. CefHost — windowed 模式（native IME 通路）；natives 從 classpath 解壓，零下載。
 *
 * Flow 文件不做跨端同步（D4）。legacy 桌面包完全不受影響。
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
    runCatching {
        java.io.File(FlowDb.inkflowDir, "webui-debug.log").appendText(
            "[${java.time.Instant.now()}] shell start, args=${args.joinToString(" ")}\n"
        )
    }

    // 1) 新殼單例
    val guard = SingleInstanceGuard(FlowDb.inkflowDir)
    if (!guard.acquired) {
        JOptionPane.showMessageDialog(
            null,
            "InkFlow Flow 已經在執行中。若沒看到視窗，請從工作管理員結束 InkFlow Flow 後再試。",
            "InkFlow Flow",
            JOptionPane.ERROR_MESSAGE
        )
        exitProcess(1)
    }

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
        guard.close()
        exitProcess(1)
    }
    val repository = JdbcFlowDocumentRepository(db.connection)
    val strokeRepository = JdbcFlowStrokeRepository(db.connection)
    val pdfRepository = PdfRepository(db.connection)
    val pdfStrokeRepository = JdbcPdfStrokeRepository(db.connection)
    val libraryRepository = LibraryRepository(db.connection)
    val pdfAnnotationRepository = JdbcPdfAnnotationRepository(db.connection)
    val pdfOps = PdfOps(pdfRepository)
    // 每日自動備份（失敗不影響啟動，BackupService 內部已 runCatching）。
    BackupService.autoBackupIfDue(SettingsStore().load())
    val rpc = FlowRpc(
        repository, strokeRepository, pdfRepository, pdfStrokeRepository, libraryRepository,
        pdfAnnotationRepository, pdfOps
    )

    // 3) JCEF（windowed）——在主視窗出現前完成安裝/啟動，失敗就明確報錯
    try {
        CefHost.ensureStarted()
    } catch (e: Exception) {
        JOptionPane.showMessageDialog(
            null,
            "JCEF 初始化失敗：${e.message}\n\n（natives 從安裝包內置，無需下載；請檢查磁碟空間與防毒軟體攔截）",
            "InkFlow Flow",
            JOptionPane.ERROR_MESSAGE
        )
        db.close()
        guard.close()
        exitProcess(1)
    }

    application {
        Window(
            onCloseRequest = {
                CefHost.shutdown()
                db.close()
                guard.close()
                exitApplication()
            },
            title = "InkFlow Flow",
            state = rememberWindowState(placement = WindowPlacement.Maximized)
        ) {
            val settingsStore = remember { SettingsStore() }
            var settings by remember { mutableStateOf(settingsStore.load()) }
            var showSettings by remember { mutableStateOf(System.getenv("INKFLOW_TEST_SETTINGS") == "1") }
            val dark = when (settings.mode()) {
                ThemeMode.SYSTEM -> isSystemInDarkTheme()
                ThemeMode.LIGHT -> false
                ThemeMode.DARK -> true
            }
            MaterialTheme(colorScheme = if (dark) InkDarkScheme else InkLightScheme) {
                // 啟動後延遲產生健康報告（等 bundle/DB 都就緒），供外部直接判讀是否正常。
                LaunchedEffect(Unit) {
                    kotlinx.coroutines.delay(3000)
                    Diagnostics.writeReport()
                }
                // Compose Desktop 的 Window 背景不會自動跟 MaterialTheme；
                // 少了這層 Surface 就會「白底 + 深色主題的淺色字」＝看不到。
                Surface(color = MaterialTheme.colorScheme.background, modifier = Modifier.fillMaxSize()) {
                var openFlowId by remember { mutableStateOf<String?>(null) }
                var openPdfUri by remember { mutableStateOf<String?>(initialPdfUri) }
                var showAi by remember { mutableStateOf(System.getenv("INKFLOW_TEST_AI") == "1") }
            var aiPrompt by remember { mutableStateOf("") }
            var aiReply by remember { mutableStateOf("") }
            rpc.onAiText = { aiPrompt = it }
            rpc.onAiReply = { aiReply = it }
            var showCalc by remember { mutableStateOf(System.getenv("INKFLOW_TEST_CALC") == "1") }
                rpc.onOpenAi = { showAi = true }
                val pdfUri = openPdfUri
                val flowId = openFlowId
                // 一次只顯示一個畫面：JCEF 是 heavyweight Swing 元件，
                // 兩個 browser 疊在同一畫面時圖層順序會失控（書庫穿透到編輯器上、Compose 返回列被蓋住）。
                // 返回時只 close browser、不 dispose client/router（見 FlowEditorPane 註解），就不會 crash。
                when {
                    showCalc -> CalculatorPanel(
                        onBack = { showCalc = false },
                        initialExpr = System.getenv("INKFLOW_TEST_CALC_EXPR") ?: "",
                        autoEval = System.getenv("INKFLOW_TEST_CALC_EXPR") != null
                    )
                    showAi -> AiPanel(onBack = { showAi = false }, initialPrompt = aiPrompt, reply = aiReply, rpc = rpc)
                    showSettings -> SettingsView(
                        settings = settings,
                        store = settingsStore,
                        onBack = { showSettings = false },
                        onChanged = { settings = it },
                        onRestore = { stagedDb ->
                            db.close()
                            runCatching { stagedDb.copyTo(FlowDb.defaultDbFile(), overwrite = true) }
                            JOptionPane.showMessageDialog(
                                null, "還原完成，請重新啟動 InkFlow Flow。", "InkFlow Flow",
                                JOptionPane.INFORMATION_MESSAGE
                            )
                            exitProcess(0)
                        },
                        pdfs = pdfRepository,
                        pdfStrokes = pdfStrokeRepository,
                        pdfAnnotations = pdfAnnotationRepository
                    )
                    pdfUri != null -> PdfEditorPane(
                        docUri = pdfUri,
                        rpc = rpc,
                        isDarkTheme = dark,
                        penWidth = settings.penWidth,
                        settings = settings,
                        onBack = { openPdfUri = null },
                        onOpenCalc = { showCalc = true }
                    )
                    flowId != null -> FlowEditorPane(
                        docId = flowId,
                        repository = repository,
                        rpc = rpc,
                        isDarkTheme = dark,
                        penWidth = settings.penWidth,
                        settings = settings,
                        onBack = { openFlowId = null }
                    )
                    else -> LibraryPane(
                        rpc = rpc,
                        isDarkTheme = dark,
                        onOpenDoc = { id, kind ->
                            DebugLog.w("Main", "open doc $id kind=$kind")
                            if (kind == "pdf") openPdfUri = id else openFlowId = id
                        },
                        onOpenSettings = { showSettings = true },
                        onToggleTheme = {
                            val next = if (settings.mode() == ThemeMode.DARK) ThemeMode.LIGHT else ThemeMode.DARK
                            settings = settings.copy(theme = next.name)
                            settingsStore.save(settings)
                        }
                    )
                }
                }
            }
        }
    }
}
