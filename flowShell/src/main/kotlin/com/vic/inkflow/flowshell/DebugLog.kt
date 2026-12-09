package com.vic.inkflow.flowshell

import java.io.File
import java.time.Instant

/** 統一本機除錯日誌：~/.inkflow/webui-debug.log。 */
object DebugLog {
    private val file = File(FlowDb.inkflowDir, "webui-debug.log")

    fun w(tag: String, message: String) {
        runCatching {
            file.parentFile.mkdirs()
            file.appendText("[${Instant.now()}] [$tag] $message\n", Charsets.UTF_8)
        }
    }

    fun w(tag: String, err: Throwable) {
        w(tag, err.stackTraceToString())
    }
}
