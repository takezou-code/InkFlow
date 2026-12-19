package com.vic.inkflow.ui

import android.content.SharedPreferences
import android.util.Log
import com.vic.inkflow.data.ProjectSourceEntity
import com.vic.inkflow.data.repository.InkFlowRepositories
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.withContext

/**
 * 概覽產生的進度（只給 UI 顯示，不是資料）。
 *
 * 為什麼要有它：一份掃描講義可能切成數十包，每包一次模型呼叫（實測 15～18 秒），
 * 只寫「產生概覽中…」的話使用者看到的是畫面當掉。至少要能看到「第幾包／共幾包」。
 */
data class OverviewProgress(
    val sourceIndex: Int = 0,
    val sourceTotal: Int = 0,
    val title: String = "",
    val packIndex: Int = 0,
    val packTotal: Int = 0,
    val composing: Boolean = false,
    /** 別的資料夾正在跑，這一輪在等鎖。 */
    val queued: Boolean = false
)

/** 產生結果：哪些來源的摘要失敗（概覽照樣產生，只是不含它們）。 */
data class OverviewResult(val failedTitles: List<String> = emptyList())

private const val TAG = "ProjectOverview"

/** 快篩每包最多嘗試幾次（含首次）；退避同 agent（1.5s→3s），走 [retryDelayMs]。 */
private const val MAX_ATTEMPTS = 3

/**
 * Project 概覽生成：逐份摘要（map-reduce）→ 資料夾概覽合成。
 *
 * 站台會自動判斷目前可行的 HTTP 供應商（[probeOverviewStation]：依設定偏好先試 NVIDIA／本地，
 * 探測失敗就自動改試另一站，全不可用才回報原因）：
 * 單份文件切成 ≤7000 字 packs 逐包摘要，
 * 再合成為該份的 summary_md；資料夾概覽由所有 ready 來源的摘要合成。
 *
 * 單份摘要失敗不會讓整輪放棄（記進 [OverviewResult.failedTitles] 讓 UI 顯示並可重試）；
 * 已產生的單份摘要會保留，下次只補缺的。
 *
 * 資料夾層級的概覽合成失敗仍然整輪丟例外：那是唯一的輸出，寫半份沒有意義。
 */
class ProjectOverviewGenerator(
    private val repos: InkFlowRepositories,
    private val prefs: SharedPreferences
) {
    /**
     * 書庫畫面上每個資料夾卡片都會自動產生概覽，而模型伺服器只有兩個 slot。
     * 一次只讓一個資料夾跑，其餘排隊——否則所有資料夾同時送請求，全部變慢且難以判斷。
     */
    private val gate = Mutex()

    suspend fun readySources(folderId: String): List<ProjectSourceEntity> {
        val ids = (repos.folders.getFolderAndDescendantIds(folderId) + folderId).distinct()
        return repos.projectSources.listForFolders(ids)
            .filter { it.status == ProjectSourceEntity.STATUS_READY }
    }

    /** 來源集合變了（新增/刪除/摘要更新）hash 就變，概覽即 stale。 */
    fun sourceHash(sources: List<ProjectSourceEntity>): String =
        flowDocHash(sources.joinToString("|") { "${it.id}:${it.updatedAt}:${it.status}:${it.summaryMd?.length ?: 0}" })

    suspend fun isStale(folderId: String): Boolean {
        val sources = readySources(folderId)
        if (sources.isEmpty()) return false
        val overview = repos.projectOverviews.get(folderId) ?: return true
        return overview.sourceHash != sourceHash(sources)
    }

    suspend fun generate(
        folderId: String,
        onProgress: (OverviewProgress) -> Unit = {}
    ): OverviewResult {
        if (!gate.tryLock()) {
            onProgress(OverviewProgress(queued = true))
            // 被取消時這裡就會丟 CancellationException，還沒進 try，所以不會誤放鎖。
            gate.lock()
        }
        try {
            return generateLocked(folderId, onProgress)
        } finally {
            gate.unlock()
        }
    }

    private suspend fun generateLocked(
        folderId: String,
        onProgress: (OverviewProgress) -> Unit
    ): OverviewResult = withContext(Dispatchers.IO) {
        val sources = readySources(folderId)
        if (sources.isEmpty()) {
            repos.projectOverviews.delete(folderId)
            return@withContext OverviewResult()
        }
        // 自動判斷目前真正可用的供應商（NVIDIA／本地 OpenAI 相容），依設定偏好順序探測；
        // 不再只看 key 有沒有填——填了但連不上就改試另一站，全掛才回報原因。
        val probe = probeOverviewStation(prefs)
        val station = probe.station ?: throw IllegalStateException(
            if (probe.failures.isEmpty()) {
                "沒有可用的 AI 供應商（請在設定頁設定 NVIDIA 或本地模型）"
            } else {
                "沒有可用的 AI 供應商：${probe.failures.joinToString("；")}"
            }
        )
        val config = station.config
        Log.i(TAG, "station=${station.id} model=${config.model} base=${config.baseUrl}")
        val failed = ArrayList<String>()
        sources.forEachIndexed { index, source ->
            if (source.summaryMd.isNullOrBlank()) {
                try {
                    val summary = summarizeSource(source, config) { pack, packTotal ->
                        onProgress(
                            OverviewProgress(
                                sourceIndex = index + 1,
                                sourceTotal = sources.size,
                                title = source.title,
                                packIndex = pack,
                                packTotal = packTotal
                            )
                        )
                    }
                    if (!summary.isNullOrBlank()) repos.projectSources.setSummary(source.id, summary)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    Log.w(TAG, "summary failed: ${source.title}", e)
                    failed += source.title
                }
            }
        }
        val refreshed = readySources(folderId)
        val folderName = repos.folders.getAllFolders().first()
            .firstOrNull { it.id == folderId }?.name ?: folderId
        val entries = refreshed.map { s ->
            s.title to (s.summaryMd?.takeIf { it.isNotBlank() } ?: "（摘要尚未產生，${s.charCount} 字）")
        }
        onProgress(OverviewProgress(composing = true))
        val overview = collect(
            config,
            listOf(
                LocalAiMessage("system", ProjectOverviewPrompts.OVERVIEW_SYSTEM),
                LocalAiMessage("user", ProjectOverviewPrompts.buildOverviewPrompt(folderName, entries))
            ),
            maxTokens = 900
        )
        repos.projectOverviews.upsert(
            folderId = folderId,
            overviewMd = overview,
            sourceCount = refreshed.size,
            totalChars = refreshed.sumOf { it.charCount },
            sourceHash = sourceHash(refreshed)
        )
        OverviewResult(failedTitles = failed)
    }

    /**
     * 單份講義的摘要。
     *
     * 長講義（掃描 PDF 尤其）會切成很多包；全部摘要等於讓使用者等十幾分鐘。
     * 概覽只需要「這份在講什麼」的地圖，實際細節問答走 [ProjectSearch] 檢索，
     * 所以超過 [ProjectOverviewPrompts.MAX_SUMMARY_PACKS] 包就按頁序均勻抽樣。
     */
    private suspend fun summarizeSource(
        source: ProjectSourceEntity,
        config: LocalAiConfig,
        onPack: (done: Int, total: Int) -> Unit = { _, _ -> }
    ): String? {
        val chunks = repos.projectSources.chunksForSource(source.id)
        if (chunks.isEmpty()) return null
        val packs = ProjectOverviewPrompts.samplePacks(
            ProjectOverviewPrompts.packTexts(chunks.map { it.text })
        )
        val packSummaries = ArrayList<String>()
        packs.forEachIndexed { i, pack ->
            onPack(i + 1, packs.size)
            packSummaries += collect(
                config,
                listOf(
                    LocalAiMessage("system", ProjectOverviewPrompts.SOURCE_SUMMARY_SYSTEM),
                    LocalAiMessage("user", ProjectOverviewPrompts.buildSourceSummaryPrompt(source.title, pack))
                ),
                maxTokens = 500
            )
        }
        if (packSummaries.size == 1) return packSummaries.first()
        return collect(
            config,
            listOf(
                LocalAiMessage("system", ProjectOverviewPrompts.SOURCE_SUMMARY_SYSTEM),
                LocalAiMessage(
                    "user",
                    ProjectOverviewPrompts.buildFinalSummaryPrompt(source.title, packSummaries)
                )
            ),
            maxTokens = 600
        )
    }

    private suspend fun collect(
        config: LocalAiConfig,
        messages: List<LocalAiMessage>,
        maxTokens: Int
    ): String {
        // NVIDIA 免費額度約 40 RPM；快篩是整批循序呼叫，踩限流就退避重試（同 agent 的節奏），
        // 不要一份講義失敗就整批放棄。取消一定往外抛（批次可停）。
        var attempt = 0
        while (true) {
            attempt++
            try {
                var full = ""
                LocalAiClient.chat(config, messages, temperature = 0.2, maxTokens = maxTokens)
                    .collect { event ->
                        when (event) {
                            is LocalAiEvent.Done -> full = event.full
                            is LocalAiEvent.Failed -> throw IllegalStateException(event.message)
                            else -> Unit
                        }
                    }
                val text = full.trim()
                check(text.isNotBlank()) { "模型回覆為空（生成被截斷）" }
                return text
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                if (attempt >= MAX_ATTEMPTS) throw e
                val waitMs = retryDelayMs(attempt, null)
                Log.w(TAG, "collect failed attempt=$attempt (${e.message}), retry in ${waitMs}ms")
                delay(waitMs)
            }
        }
    }
}

object ProjectOverviewPrompts {
    const val SOURCE_SUMMARY_SYSTEM =
        "你是講義整理器。用繁體中文，輸出 600 字以內的重點摘要，結構：主題、涵蓋章節、" +
            "關鍵結論與公式名稱、重要名詞。只寫摘要內容，不要客套話，不要虛構沒讀到的內容。"
    const val OVERVIEW_SYSTEM =
        "你是課程整理器。用繁體中文寫一份專案概覽（Markdown，800 字以內），結構：" +
            "## 主題總覽\n## 文件地圖（每份一兩句：是什麼、涵蓋什麼）\n## 關鍵結論\n## 尚未涵蓋的問題。" +
            "只根據給的摘要寫，不要編造摘要以外的內容。"

    const val PACK_MAX_CHARS = 7_000
    const val OVERVIEW_INPUT_CAP = 11_000

    /**
     * 單份講義最多摘要幾包。
     *
     * 掃描 PDF 的切塊是「一頁一塊」，500 頁就是 500 塊 → 約 70 包；全部摘要要
     * 70 × 15 秒 ≈ 18 分鐘，而概覽只是地圖（細節問答走檢索）。8 包 ≈ 2 分鐘，
     * 取樣按頁序均勻分布，頭尾必取。
     */
    const val MAX_SUMMARY_PACKS = 8

    /** 把 chunk 文字依序裝包，每包 ≤ PACK_MAX_CHARS（單塊超長直接自成一包）。 */
    fun packTexts(texts: List<String>): List<String> {
        val packs = ArrayList<String>()
        val buf = StringBuilder()
        fun flush() {
            if (buf.isNotEmpty()) {
                packs += buf.toString()
                buf.clear()
            }
        }
        for (t in texts) {
            if (t.length > PACK_MAX_CHARS) {
                flush()
                packs += t
                continue
            }
            if (buf.isNotEmpty() && buf.length + t.length + 2 > PACK_MAX_CHARS) flush()
            if (buf.isNotEmpty()) buf.append("\n\n")
            buf.append(t)
        }
        flush()
        return packs
    }

    /** 超過 [max] 包就按順序均勻抽樣（第一包與最後一包一定在）。 */
    fun samplePacks(packs: List<String>, max: Int = MAX_SUMMARY_PACKS): List<String> {
        if (max <= 0) return emptyList()
        if (packs.size <= max) return packs
        if (max == 1) return listOf(packs.first())
        val out = ArrayList<String>(max)
        val step = (packs.size - 1).toDouble() / (max - 1)
        var last = -1
        for (i in 0 until max) {
            val idx = Math.round(i * step).toInt().coerceIn(0, packs.size - 1)
            if (idx == last) continue
            out += packs[idx]
            last = idx
        }
        return out
    }

    fun buildSourceSummaryPrompt(title: String, packText: String): String =
        "【講義標題】$title\n【內容】\n${packText.take(PACK_MAX_CHARS)}"

    fun buildFinalSummaryPrompt(title: String, packSummaries: List<String>): String =
        "【講義標題】$title\n下面是這份講義各部分的摘要，請合成一份完整摘要（600 字以內）。\n" +
            packSummaries.joinToString("\n\n") { it.take(800) }.take(OVERVIEW_INPUT_CAP)

    fun buildOverviewPrompt(folderName: String, entries: List<Pair<String, String>>): String =
        buildString {
            appendLine("【專案】$folderName")
            appendLine("【各份文件摘要】")
            var used = 0
            for ((title, summary) in entries) {
                val block = "- 《$title》：${summary.take(900)}"
                if (used + block.length > OVERVIEW_INPUT_CAP && used > 0) break
                appendLine(block)
                used += block.length
            }
        }
}
