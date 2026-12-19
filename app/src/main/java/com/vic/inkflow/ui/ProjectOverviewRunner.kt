package com.vic.inkflow.ui

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex

/**
 * 概覽生成的 app 層級執行器（不綁任何畫面的 composition）。
 *
 * 為什麼存在：舊版生成跑在 [ProjectSourcesSection] 的 `rememberCoroutineScope` 上——
 * 離開書庫（NavHost 導到編輯器／設定）或切頁籤，scope 就被取消，十幾分鐘的批次跟著中斷。
 * 這裡改用 singleton scope 承接：離開畫面繼續跑，畫面只觀察 [runState]、按鈕只送
 * [start]／[cancel]。講義摘要在生成過程中逐份落庫，就算 process 被系統殺掉，
 * 下次重跑也從缺的續、不從頭來（WorkManager 級的存活超出本次範圍）。
 *
 * 一次只跑一個資料夾（與舊版相同的排隊語意）：多個資料夾同時要跑時，後到的
 * 顯示「等待其他講義的概覽完成…」。這道 gate 放這裡而不是只靠 generator 自己那道，
 * 是因為 generator 由畫面 `remember` 出——離開書庫再回來會換新實例，實例的 gate
 * 互不相干；跑的先後序必須由活得比畫面久的 runner 說了算。
 */
object ProjectOverviewRunner {

    /** 一個資料夾的概覽執行狀態（畫面只讀這個）。 */
    data class RunState(
        val running: Boolean = false,
        val progress: OverviewProgress? = null,
        val error: String? = null,
        val failedTitles: List<String> = emptyList()
    )

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val gate = Mutex()
    private val states = MutableStateFlow<Map<String, RunState>>(emptyMap())
    private val jobs = HashMap<String, Job>()

    /** 觀察某資料夾的執行狀態（畫面 `collectAsState` 用；沒在跑就是預設值）。 */
    fun runState(folderId: String): Flow<RunState> =
        states.map { it[folderId] ?: RunState() }

    /**
     * 開始（或重新）產生某資料夾的概覽。
     * 同資料夾還在跑時是 no-op；重新 start 會把 error／failedTitles 清掉。
     */
    fun start(folderId: String, generator: ProjectOverviewGenerator) {
        synchronized(this) {
            if (jobs[folderId]?.isActive == true) return
            states.update { m -> m + (folderId to RunState(running = true)) }
            jobs[folderId] = scope.launch { runLocked(folderId, generator) }
        }
    }

    /** 取消某資料夾正在跑（或排隊中）的概覽；沒在跑就是 no-op。 */
    fun cancel(folderId: String) {
        synchronized(this) { jobs.remove(folderId) }?.cancel()
    }

    /**
     * 資料層的背景觸發點（匯入／OCR 完成、resumePending 續跑完成）：
     * 概覽過期才開跑，不過期不浪費。已在跑的資料夾 [start] 是 no-op，
     * 所以多份講義先後完成也不會重複跑。
     */
    suspend fun autoStartIfStale(folderId: String, generator: ProjectOverviewGenerator) {
        if (runCatching { generator.isStale(folderId) }.getOrDefault(false)) {
            start(folderId, generator)
        }
    }

    private suspend fun runLocked(folderId: String, generator: ProjectOverviewGenerator) {
        // 取消可能發生在還沒拿到鎖的時候：那時不能 unlock（鎖是別人的）。
        var locked = false
        try {
            if (!gate.tryLock()) {
                setProgress(folderId, OverviewProgress(queued = true))
                gate.lock()
            }
            locked = true
            val result = generator.generate(folderId) { progress ->
                updateState(folderId) { it.copy(progress = progress) }
            }
            updateState(folderId) {
                it.copy(running = false, progress = null, error = null, failedTitles = result.failedTitles)
            }
        } catch (e: CancellationException) {
            updateState(folderId) { it.copy(running = false, progress = null) }
            throw e
        } catch (e: Throwable) {
            updateState(folderId) {
                it.copy(
                    running = false,
                    progress = null,
                    error = e.message?.takeIf { message -> message.isNotBlank() } ?: "概覽產生失敗"
                )
            }
        } finally {
            if (locked) gate.unlock()
            synchronized(this) { jobs.remove(folderId) }
        }
    }

    private fun setProgress(folderId: String, progress: OverviewProgress) {
        updateState(folderId) { it.copy(running = true, progress = progress) }
    }

    private fun updateState(folderId: String, transform: (RunState) -> RunState) {
        states.update { m -> m + (folderId to transform(m[folderId] ?: RunState())) }
    }
}
