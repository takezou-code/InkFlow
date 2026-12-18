package com.vic.inkflow.flowshell

import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 第二實例 → 第一實例的轉交通道。
 *
 * 以前第二個實例只會跳「已在執行中」然後結束，使用者在檔案總管雙擊文件等於什麼都沒發生。
 * 現在第一個實例在 loopback 開一個臨時埠，把埠號寫進 `~/.inkflow/.flowshell.port`；
 * 第二個實例把參數（檔案路徑或 `__focus__`）送過去就結束，由第一個實例開分頁。
 *
 * 只綁 loopback、只接受本機連線；內容是使用者自己給的路徑，沒有額外權限。
 */
class ShellIpc private constructor(
    private val server: ServerSocket,
    private val onLines: (List<String>) -> Unit
) {
    private val running = AtomicBoolean(true)
    private val portFile = File(FlowDb.inkflowDir, ".flowshell.port")

    init {
        val tmp = File(portFile.parentFile, "${portFile.name}.tmp")
        tmp.writeText(server.localPort.toString())
        runCatching {
            Files.move(
                tmp.toPath(), portFile.toPath(),
                StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE
            )
        }.onFailure {
            tmp.copyTo(portFile, overwrite = true)
            tmp.delete()
        }
        Thread({ acceptLoop() }, "inkflow-ipc").apply { isDaemon = true }.start()
    }

    private fun acceptLoop() {
        while (running.get()) {
            try {
                server.accept().use { socket ->
                    val lines = socket.getInputStream().bufferedReader(Charsets.UTF_8)
                        .readLines().filter { it.isNotBlank() }
                    if (lines.isNotEmpty()) onLines(lines)
                }
            } catch (e: Exception) {
                if (running.get()) DebugLog.w("Ipc", "accept failed: ${e.message}")
            }
        }
    }

    fun close() {
        running.set(false)
        runCatching { server.close() }
        runCatching { portFile.delete() }
    }

    companion object {
        /** 沒有檔案要開時的要求：把既有視窗帶到前景。 */
        const val FOCUS = "__focus__"

        fun start(onLines: (List<String>) -> Unit): ShellIpc =
            ShellIpc(ServerSocket(0, 16, InetAddress.getLoopbackAddress()), onLines)

        /** 第二實例：把參數轉給已開啟的實例。成功回 true。 */
        fun forward(args: List<String>): Boolean {
            val portFile = File(FlowDb.inkflowDir, ".flowshell.port")
            if (!portFile.isFile) return false
            val port = runCatching { portFile.readText().trim().toInt() }.getOrNull() ?: return false
            return runCatching {
                Socket(InetAddress.getLoopbackAddress(), port).use { socket ->
                    socket.getOutputStream().bufferedWriter(Charsets.UTF_8).use { w ->
                        args.forEach { w.write(it); w.newLine() }
                        w.flush()
                    }
                }
                true
            }.getOrElse {
                // 舊的埠檔（上個實例崩潰留下的）沒有用，刪掉避免每次都要等連線失敗。
                runCatching { portFile.delete() }
                false
            }
        }
    }
}
