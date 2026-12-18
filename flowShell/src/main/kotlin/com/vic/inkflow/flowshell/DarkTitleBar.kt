package com.vic.inkflow.flowshell

import com.sun.jna.Library
import com.sun.jna.Native
import com.sun.jna.Pointer
import com.sun.jna.platform.win32.User32
import com.sun.jna.ptr.IntByReference
import java.awt.Frame

/**
 * Windows 深色標題列。
 *
 * jpackage／Compose Desktop 的視窗是原生裝飾，標題列由 DWM 畫；它預設跟隨系統
 * （使用者系統是淺色時，深色 App 上面就頂著一條白條）。這裡用 DWM 的
 * `DWMWA_USE_IMMERSIVE_DARK_MODE` 讓它跟 App 主題一致。
 *
 * 失敗（非 Windows、舊系統、JNA 缺席）一律靜默降級：標題列顏色不值得擋啟動。
 */
object DarkTitleBar {

    private interface DwmApi : Library {
        fun DwmSetWindowAttribute(hwnd: Pointer, attr: Int, value: Pointer, size: Int): Int
    }

    fun apply(window: Frame, dark: Boolean) {
        if (!System.getProperty("os.name").lowercase().contains("windows")) return
        runCatching {
            val hwnd = User32.INSTANCE.FindWindow(null, window.title) ?: return
            val dwm = Native.load("dwmapi", DwmApi::class.java)
            val value = IntByReference(if (dark) 1 else 0)
            // 20 = DWMWA_USE_IMMERSIVE_DARK_MODE（Win10 2004+）；更舊的版本編號是 19。
            if (dwm.DwmSetWindowAttribute(hwnd.pointer, 20, value.pointer, 4) != 0) {
                dwm.DwmSetWindowAttribute(hwnd.pointer, 19, value.pointer, 4)
            }
        }.onFailure { DebugLog.w("TitleBar", "深色標題列套用失敗：${it.message}") }
    }
}
