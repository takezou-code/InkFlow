package com.vic.inkflow.flowshell

import java.io.File
import java.net.JarURLConnection

/**
 * 把 jar/classes 裡的整個 `webui/` 解到本機快取。
 *
 * 必須解「整個目錄」而不是單一 index.html：PDF.js 的 cmaps（169 個 .bcmap）
 * 與 standard_fonts（16 個 .pfb）是用相對路徑抓的，少了它們 CJK 文字層會亂碼。
 *
 * 效能：bundle 沒變就直接跳過（用 jar 的修改時間＋大小當版本簽章）。
 * 呼叫端必須在背景執行緒呼叫——這是數 MB 的檔案 IO，不是 UI 工作。
 */
object WebBundle {

    fun extract(target: File) {
        val loader = Thread.currentThread().contextClassLoader
        val url = loader.getResource("webui/")
            ?: error("webui bundle 不在 classpath（:flowShell processResources 沒跑或 dist/ 未產出）")

        val signature = runCatching { signatureOf(url) }.getOrDefault("unknown")
        val marker = File(target, ".bundle-sig")
        if (marker.isFile && marker.readText() == signature && File(target, "index.html").isFile) {
            return // 已是最新，零 IO
        }

        DebugLog.w("WebBundle", "url=$url target=${target.absolutePath} sig=$signature")
        target.mkdirs()
        if (url.protocol == "jar") {
            val conn = url.openConnection() as JarURLConnection
            conn.jarFile.use { jar ->
                for (entry in jar.entries()) {
                    if (entry.isDirectory || !entry.name.startsWith("webui/")) continue
                    val out = File(target, entry.name.removePrefix("webui/"))
                    out.parentFile.mkdirs()
                    jar.getInputStream(entry).use { input ->
                        out.outputStream().use { input.copyTo(it) }
                    }
                }
            }
        } else {
            val source = File(url.toURI())
            source.copyRecursively(target, overwrite = true)
        }
        marker.writeText(signature)
        DebugLog.w(
            "WebBundle",
            "index=${File(target, "index.html").isFile} pdf=${File(target, "pdf.html").isFile}"
        )
    }

    /** jar 的 mtime＋size；開發模式（classes 目錄）用檔案樹的最新 mtime。 */
    private fun signatureOf(url: java.net.URL): String =
        if (url.protocol == "jar") {
            (url.openConnection() as JarURLConnection).jarFile.use {
                val jar = File(it.name)
                "${jar.lastModified()}-${jar.length()}"
            }
        } else {
            File(url.toURI()).walkTopDown().filter { it.isFile }
                .maxOfOrNull { it.lastModified() }?.toString() ?: "dir"
        }
}
