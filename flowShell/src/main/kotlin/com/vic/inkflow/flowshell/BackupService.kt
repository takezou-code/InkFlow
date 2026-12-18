package com.vic.inkflow.flowshell

import java.io.File
import java.io.IOException
import java.sql.DriverManager
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

/**
 * Windows 版備份／還原（Android BackupManager 的對等簡化版）：
 * 把 inkflow.db、settings.json、documents 資料夾內的 pdf 打成一份 .inkbak（zip）。
 * 還原時先把 DB 解到暫存，交給 Main 在 close DB 後覆寫並重啟，避免邊開邊寫壞庫。
 */
object BackupService {
    fun create(): String {
        val dir = File(FlowDb.inkflowDir, "backups").apply { mkdirs() }
        val out = File(dir, "inkflow-${System.currentTimeMillis()}.inkbak")
        // DB 快照：FlowDb 開的是 WAL（見 FlowDb init），直接 zip 主檔會漏掉 -wal 裡
        // 已提交的資料，甚至備到寫到一半的狀態。VACUUM INTO 用讀交易取一致快照，
        // 不必停寫也不動原庫，順便壓實。
        val snapshot = File(dir, ".snapshot-${System.currentTimeMillis()}.db")
        try {
            val dbFile = FlowDb.defaultDbFile()
            if (dbFile.isFile) {
                DriverManager.getConnection("jdbc:sqlite:${dbFile.absolutePath}").use { conn ->
                    conn.createStatement().use { st ->
                        val path = snapshot.absolutePath.replace('\\', '/').replace("'", "''")
                        st.execute("VACUUM INTO '$path'")
                    }
                }
            }
            ZipOutputStream(out.outputStream().buffered()).use { zip ->
                add(zip, snapshot, "inkflow.db")
                val settings = File(FlowDb.inkflowDir, "settings.json")
                if (settings.isFile) add(zip, settings, "settings.json")
                File(FlowDb.inkflowDir, "documents").listFiles { f -> f.extension.equals("pdf", true) }
                    ?.forEach { add(zip, it, "documents/${it.name}") }
            }
        } finally {
            snapshot.delete()
        }
        DebugLog.w("Backup", "created ${out.path} (${out.length()} bytes)")
        return out.path
    }

    /**
     * 每日自動備份（Android AutoBackupScheduler 對等）：24 小時內做過就跳過，
     * 備份後依 keepCount 清掉舊檔。失敗不影響啟動。
     */
    fun autoBackupIfDue(settings: AppSettings) {
        if (!settings.autoBackup) return
        val dir = File(FlowDb.inkflowDir, "backups")
        val marker = File(dir, ".last-auto")
        val now = System.currentTimeMillis()
        if (marker.isFile && now - marker.lastModified() < 24 * 60 * 60 * 1000L) return
        runCatching {
            create()
            marker.writeText(now.toString())
            val keep = settings.backupKeepCount.coerceIn(1, 20)
            dir.listFiles { f -> f.name.startsWith("inkflow-") && f.name.endsWith(".inkbak") }
                ?.sortedByDescending { it.lastModified() }
                ?.drop(keep)
                ?.forEach { it.delete() }
            DebugLog.w("Backup", "auto backup done, keep=$keep")
        }.onFailure { DebugLog.w("Backup", it) }
    }

    /**
     * 還原上限：正常備份是 DB＋PDF，壓縮比個位數；100 倍與 8 GiB 硬上限
     * 擋的是 zip bomb（幾 MB 解出上百 GB 把磁碟灌爆）。
     */
    private const val MAX_RESTORE_BYTES = 8L * 1024 * 1024 * 1024
    private const val MAX_COMPRESSION_RATIO = 100L
    private const val RESTORE_COPY_BUFFER = 64 * 1024

    /** 回傳解出來的 DB 檔案（Main 負責關庫→覆寫→重啟）；其餘檔案直接就地還原。 */
    fun restore(file: File): File? {
        val staging = File(FlowDb.inkflowDir, ".restore-${System.currentTimeMillis()}").apply { mkdirs() }
        val limit = minOf(
            MAX_RESTORE_BYTES,
            maxOf(64L * 1024 * 1024, file.length() * MAX_COMPRESSION_RATIO)
        )
        var total = 0L
        try {
            ZipInputStream(file.inputStream().buffered()).use { zip ->
                var entry: ZipEntry?
                while (zip.nextEntry.also { entry = it } != null) {
                    val e = entry ?: continue
                    if (e.isDirectory) continue
                    val safe = e.name.replace("\\", "/").removePrefix("/")
                    if (safe.contains("..")) continue
                    val root = if (safe == "inkflow.db") staging else FlowDb.inkflowDir
                    val dest = File(root, safe)
                    // 絕對路徑（C:/…、//server/…）會讓 File(parent, child) 無視 parent。
                    if (!dest.canonicalPath.startsWith(root.canonicalFile.path + File.separator)) {
                        continue
                    }
                    dest.parentFile.mkdirs()
                    dest.outputStream().use { out ->
                        val buf = ByteArray(RESTORE_COPY_BUFFER)
                        while (true) {
                            val n = zip.read(buf)
                            if (n <= 0) break
                            total += n
                            if (total > limit) {
                                throw IOException("備份檔解壓超過上限（疑似 zip bomb）")
                            }
                            out.write(buf, 0, n)
                        }
                    }
                    zip.closeEntry()
                }
            }
        } catch (t: Throwable) {
            staging.deleteRecursively()
            throw t
        }
        val db = File(staging, "inkflow.db")
        DebugLog.w("Backup", "restored from ${file.path}, db=${db.isFile}")
        return db.takeIf { it.isFile }
    }

    private fun add(zip: ZipOutputStream, file: File, name: String) {
        if (!file.isFile) return
        zip.putNextEntry(ZipEntry(name))
        file.inputStream().use { it.copyTo(zip) }
        zip.closeEntry()
    }
}
