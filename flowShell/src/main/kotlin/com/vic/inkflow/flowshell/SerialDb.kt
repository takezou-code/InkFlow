package com.vic.inkflow.flowshell

import java.io.Closeable
import java.sql.Connection
import java.util.concurrent.Callable
import java.util.concurrent.ExecutionException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicReference

/**
 * 所有 JDBC 存取的唯一入口：單執行緒序列化。
 *
 * 為什麼需要：桌面殼有四個地方會碰同一條 `inkflow.db` 連線——
 * CEF 訊息路由執行緒（每個 JS RPC）、Compose UI 執行緒（設定頁同步/備份）、
 * IO 排程器（首頁與編輯器載入）、以及同步 pull。`java.sql.Connection` 不是執行緒安全的，
 * 筆跡 repo 還會切 `autoCommit` 做交易；兩條執行緒交錯就會互相 commit/rollback 對方的交易。
 *
 * 規則：repository 的每個公開方法都必須在 [io] 內被呼叫（repository 會用
 * [checkOnDbThread] 斷言，違反直接拋錯，而不是默默競態）。同執行緒重入直接執行，
 * 不會死鎖。
 */
class SerialDb(val connection: Connection, private val direct: Boolean = false) : Closeable {

    private val executor = Executors.newSingleThreadExecutor { r ->
        Thread(r, "inkflow-db").apply { isDaemon = true }
    }
    private val owner = AtomicReference<Thread?>(null)

    @Volatile
    private var closed = false

    fun <T> io(block: () -> T): T {
        // 測試直通模式，或重入（已經在 DB 執行緒上，例如 RPC 內再呼叫 helper）就直接跑。
        if (direct || owner.get() === Thread.currentThread()) return block()
        check(!closed) { "資料庫連線已關閉" }
        try {
            return executor.submit(Callable {
                owner.set(Thread.currentThread())
                try {
                    block()
                } finally {
                    owner.set(null)
                }
            }).get()
        } catch (e: ExecutionException) {
            // 還原原始例外型別（FlowDocumentException 等），不要包成 ExecutionException。
            throw e.cause ?: e
        } catch (e: RejectedExecutionException) {
            throw IllegalStateException("資料庫連線已關閉", e)
        }
    }

    /** repository 每次取用連線前呼叫：保證只有 DB 執行緒能碰它。 */
    fun checkOnDbThread() {
        if (direct) return
        check(owner.get() === Thread.currentThread()) {
            "資料庫存取必須經 SerialDb.io（目前執行緒：${Thread.currentThread().name}）"
        }
    }

    override fun close() {
        if (closed) return
        closed = true
        executor.shutdown()
        connection.close()
    }

    companion object {
        /**
         * 測試專用：不序列化、不檢查執行緒，讓 repo 行為測試維持原本的直接呼叫寫法。
         * 序列化本身由 SerialDbConcurrencyTest 用真正的 [SerialDb] 驗證。
         */
        fun direct(connection: Connection): SerialDb = SerialDb(connection, direct = true)
    }
}
