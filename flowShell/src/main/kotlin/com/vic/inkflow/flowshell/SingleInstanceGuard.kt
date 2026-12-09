package com.vic.inkflow.flowshell

import java.io.File
import java.nio.channels.FileChannel
import java.nio.file.Files
import java.nio.file.StandardOpenOption

/**
 * D7 啟動互斥（新殼側）：鎖檔 ~/.inkflow/.flowshell.lock。
 *
 * - 第二個新殼實例：tryLock 拿不到 → 拒絕啟動（明確報錯）。
 * - legacy 桌面版不認得此鎖——無法靠它偵測。legacy 同時開著只能靠
 *   [FlowDb] 開 DB 時的 busy_timeout + BEGIN IMMEDIATE canary 偵測
 *   （它正持有寫鎖時才會失敗）。不是完全互斥，見 README 說明。
 */
class SingleInstanceGuard(private val inkflowDir: File) : AutoCloseable {

    private val channel: FileChannel?
    private val lock: java.nio.channels.FileLock?

    val acquired: Boolean get() = lock != null

    init {
        Files.createDirectories(inkflowDir.toPath())
        val lockFile = File(inkflowDir, LOCK_FILE_NAME)
        val ch = FileChannel.open(
            lockFile.toPath(),
            StandardOpenOption.CREATE,
            StandardOpenOption.WRITE
        )
        val lk = try {
            ch.tryLock()
        } catch (e: java.nio.channels.OverlappingFileLockException) {
            // 同 JVM 內第二個視窗（同一進程）→ 視為未取得
            null
        } catch (e: java.io.IOException) {
            null
        }
        if (lk == null) {
            // 未取得：別漏 file handle（程序結束前會再關一次，冪等）
            runCatching { ch.close() }
            channel = null
            lock = null
        } else {
            channel = ch
            lock = lk
        }
    }

    override fun close() {
        try {
            lock?.release()
        } finally {
            channel?.close()
        }
    }

    companion object {
        const val LOCK_FILE_NAME = ".flowshell.lock"
    }
}
