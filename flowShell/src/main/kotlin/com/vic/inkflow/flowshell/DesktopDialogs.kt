package com.vic.inkflow.flowshell

import java.io.File
import javax.swing.JFileChooser
import javax.swing.SwingUtilities
import javax.swing.filechooser.FileNameExtensionFilter

/**
 * Swing 檔案對話框（桌面殼唯一的「原生 UI 副作用」）。
 *
 * 必須在 EDT 執行；JCEF 的 JS 橋呼叫來自非 EDT，所以由這裡統一
 * `invokeAndWait`，呼叫端不必再各自記得。
 */
object DesktopDialogs {

    fun pickPdfFile(): File? = onEdt {
        var chosen: File? = null
        JFileChooser().apply {
            dialogTitle = "選擇要匯入的 PDF"
            fileSelectionMode = JFileChooser.FILES_ONLY
            fileFilter = FileNameExtensionFilter("PDF 檔案 (*.pdf)", "pdf")
            isMultiSelectionEnabled = false
            if (showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chosen = selectedFile
        }
        chosen
    }

    fun pickJsonFile(): File? = onEdt {
        var chosen: File? = null
        JFileChooser().apply {
            dialogTitle = "選擇設定檔"
            fileSelectionMode = JFileChooser.FILES_ONLY
            fileFilter = FileNameExtensionFilter("JSON 設定檔 (*.json)", "json")
            if (showOpenDialog(null) == JFileChooser.APPROVE_OPTION) chosen = selectedFile
        }
        chosen
    }

    fun pickSaveFile(
        suggestedName: String? = null,
        title: String = "匯出／分享文件"
    ): File? = onEdt {
        var chosen: File? = null
        JFileChooser().apply {
            dialogTitle = title
            if (!suggestedName.isNullOrBlank()) selectedFile = File(suggestedName)
            if (showSaveDialog(null) == JFileChooser.APPROVE_OPTION) chosen = selectedFile
        }
        chosen
    }

    private fun <T> onEdt(block: () -> T): T {
        if (SwingUtilities.isEventDispatchThread()) return block()
        var result: T? = null
        var failure: Throwable? = null
        SwingUtilities.invokeAndWait {
            try {
                result = block()
            } catch (t: Throwable) {
                failure = t
            }
        }
        failure?.let { throw it }
        @Suppress("UNCHECKED_CAST")
        return result as T
    }
}
