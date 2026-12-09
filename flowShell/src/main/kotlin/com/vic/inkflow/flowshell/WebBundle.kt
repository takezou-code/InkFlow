package com.vic.inkflow.flowshell

import java.io.File
import java.net.JarURLConnection

/**
 * M4a/M4b：把 jar/classes 裡的整個 `webui/` 解到本機快取。
 *
 * 必須解「整個目錄」而不是單一 index.html：PDF.js 的 cmaps（169 個 .bcmap）
 * 與 standard_fonts（16 個 .pfb）是用相對路徑抓的，少了它們 CJK 文字層會亂碼。
 */
object WebBundle {

    fun extract(target: File) {
        val loader = Thread.currentThread().contextClassLoader
        val url = loader.getResource("webui/")
            ?: error("webui bundle 不在 classpath（:flowShell processResources 沒跑或 dist/ 未產出）")
        DebugLog.w("WebBundle", "url=$url target=${target.absolutePath}")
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
        DebugLog.w("WebBundle", "index=${File(target, "index.html").isFile} pdf=${File(target, "pdf.html").isFile}")
    }
}
