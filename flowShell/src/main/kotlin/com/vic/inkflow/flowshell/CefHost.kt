package com.vic.inkflow.flowshell

import me.friwi.jcefmaven.CefAppBuilder
import org.cef.CefApp
import org.cef.callback.CefCommandLine
import org.cef.handler.CefAppHandlerAdapter
import java.io.File
import java.nio.file.Files

/**
 * JCEF（D3）：windowed 模式（native IME 通路），禁用 OSR。
 *
 * 安裝目錄 = ~/.inkflow/jcef（跨工作目錄穩定；與 legacy 共機時互不干擾）。
 * natives 直接在 classpath 上（jcef-natives-windows-amd64 依賴，171MB），
 * 首啟由 jcefmaven 從 classpath 解壓安裝——零下載、無首啟網路依賴（D3）。
 */
object CefHost {

    private var app: CefApp? = null

    fun ensureStarted(): CefApp {
        app?.let { return it }
        val installDir = installDir()
        Files.createDirectories(installDir.toPath())
        // webui 從 file:// 載入；PDF.js 的 wasm/cmaps/standard_fonts 也在同一個本機目錄。
        // 沒有這個 switch 時 CEF 用 CORS 擋掉 XHR（"origin null"），
        // 結果 JPX/JPEG2000 圖片全部解不出來（OpenJPEG failed to initialize）。
        // 必須在 build() 之前註冊（CefAppBuilder.setAppHandler 也是走這個 API）。
        CefApp.addAppHandler(object : CefAppHandlerAdapter(emptyArray<String>()) {
            override fun onBeforeCommandLineProcessing(
                processType: String?, commandLine: CefCommandLine?
            ) {
                commandLine?.appendSwitch("allow-file-access-from-files")
            }
        })
        val builder = CefAppBuilder().apply {
            setInstallDir(installDir)
            getCefSettings().windowless_rendering_enabled = false
            getCefSettings().persist_session_cookies = true
        }
        val built = try {
            builder.build()
        } catch (e: Exception) {
            throw IllegalStateException("JCEF 初始化失敗：${e.message}", e)
        }
        app = built
        return built
    }

    private fun installDir(): File {
        // 開發煙霧測試可覆寫：FLOWSHELL_JCEF_DIR 指向已解壓的 JCEF 目錄
        val override = System.getenv("FLOWSHELL_JCEF_DIR")
        if (!override.isNullOrBlank()) return File(override)
        return File(System.getProperty("user.home"), ".inkflow${File.separator}jcef")
    }

    fun shutdown() {
        // 用我們持有的實例，不用全域 getInstance()——避免誤殺別人建的實例
        try {
            app?.dispose()
        } catch (_: Exception) {
            // 關閉路徑不再拋
        } finally {
            app = null
        }
    }
}
