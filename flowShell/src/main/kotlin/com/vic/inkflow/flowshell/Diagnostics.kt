package com.vic.inkflow.flowshell

import java.io.File
import java.sql.DriverManager
import java.time.Instant

/**
 * 產生可判讀的健康報告，把 app 是否正常工作的證據集中成一份文字檔。
 * 路徑：~/.inkflow/health-report.txt；每次啟動 3 秒後更新。
 */
object Diagnostics {
    fun writeReport(): File {
        val dir = FlowDb.inkflowDir
        val db = FlowDb.defaultDbFile()
        val cache = File(dir, "webcache")
        val log = File(dir, "webui-debug.log")
        val lines = ArrayList<String>()
        lines += "InkFlow Flow health report - ${Instant.now()}"
        lines += "=".repeat(60)
        lines += "[App] ${System.getProperty("os.name")} / Java ${System.getProperty("java.version")}"
        lines += "[DB] ${db.path} exists=${db.isFile} size=${if (db.isFile) db.length() else 0}"
        runCatching {
            DriverManager.getConnection("jdbc:sqlite:${db.absolutePath}").use { c ->
                c.createStatement().use { st ->
                    st.executeQuery("PRAGMA user_version").use { rs ->
                        if (rs.next()) lines += "[DB] user_version=${rs.getInt(1)}"
                    }
                    for (table in listOf("flow_documents", "flow_strokes", "pdf_strokes", "pdf_annotations", "documents")) {
                        st.executeQuery("SELECT count(*) FROM $table").use { rs ->
                            if (rs.next()) lines += "[DB] $table rows=${rs.getInt(1)}"
                        }
                    }
                }
            }
        }.onFailure { lines += "[DB] ERROR ${it.message}" }
        lines += "[Bundle] index=${File(cache, "index.html").isFile} pdf=${File(cache, "pdf.html").isFile} library=${File(cache, "library.html").isFile}"
        lines += "[Bundle] wasm=${File(cache, "wasm").listFiles()?.size ?: 0} cmaps=${File(cache, "cmaps").listFiles()?.size ?: 0} fonts=${File(cache, "standard_fonts").listFiles()?.size ?: 0}"
        lines += "[Backup] count=${File(dir, "backups").listFiles { it.name.endsWith(".inkbak") }?.size ?: 0}"
        lines += "[Settings] ${File(dir, "settings.json").let { if (it.isFile) it.readText().take(300) else "default" }}"
        lines += "[Log] ${log.path} size=${if (log.isFile) log.length() else 0}"
        if (log.isFile) {
            val all = log.readLines()
            lines += "[Log] lines=${all.size} errors=${all.count { it.contains("CRASH") || it.contains("FAIL") }}"
            all.takeLast(15).forEach { lines += "  $it" }
        }
        val out = File(dir, "health-report.txt")
        out.writeText(lines.joinToString("\n"))
        DebugLog.w("Diagnostics", "health report -> ${out.path}")
        return out
    }
}
