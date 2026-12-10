package com.vic.inkflow.ui

import android.content.SharedPreferences
import com.vic.inkflow.data.ProjectSourceEntity
import com.vic.inkflow.data.repository.InkFlowRepositories
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Project 概覽生成：逐份摘要（map-reduce）→ 資料夾概覽合成。
 *
 * 全部走既有本地模型通道（Basalt/Qwen4）：單份文件切成 ≤7000 字 packs 逐包摘要，
 * 再合成為該份的 summary_md；資料夾概覽由所有 ready 來源的摘要合成。
 * 失敗就整輪放棄（不寫入半成品；已產生的單份摘要保留，下次只補缺的）。
 */
class ProjectOverviewGenerator(
    private val repos: InkFlowRepositories,
    private val prefs: SharedPreferences
) {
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

    suspend fun generate(folderId: String) = withContext(Dispatchers.IO) {
        val config = LocalAiConfig.read(prefs)
        check(config.ready) { "本地模型尚未設定（位址/模型）" }
        val sources = readySources(folderId)
        if (sources.isEmpty()) {
            repos.projectOverviews.delete(folderId)
            return@withContext
        }
        for (source in sources) {
            if (source.summaryMd.isNullOrBlank()) {
                runCatching { summarizeSource(source, config) }
                    .onSuccess { summary ->
                        if (!summary.isNullOrBlank()) repos.projectSources.setSummary(source.id, summary)
                    }
            }
        }
        val refreshed = readySources(folderId)
        val folderName = repos.folders.getAllFolders().first()
            .firstOrNull { it.id == folderId }?.name ?: folderId
        val entries = refreshed.map { s ->
            s.title to (s.summaryMd?.takeIf { it.isNotBlank() } ?: "（摘要尚未產生，${s.charCount} 字）")
        }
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
    }

    private suspend fun summarizeSource(source: ProjectSourceEntity, config: LocalAiConfig): String? {
        val chunks = repos.projectSources.chunksForSource(source.id)
        if (chunks.isEmpty()) return null
        val packs = ProjectOverviewPrompts.packTexts(chunks.map { it.text })
        val packSummaries = ArrayList<String>()
        for (pack in packs) {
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
        var full = ""
        LocalAiClient.chat(config, messages, temperature = 0.2, maxTokens = maxTokens).collect { event ->
            when (event) {
                is LocalAiEvent.Done -> full = event.full
                is LocalAiEvent.Failed -> throw IllegalStateException(event.message)
                else -> Unit
            }
        }
        val text = full.trim()
        check(text.isNotBlank()) { "模型回覆為空（生成被截斷），請重試" }
        return text
    }
}

object ProjectOverviewPrompts {
    const val SOURCE_SUMMARY_SYSTEM =
        "你是講義整理器。用繁體中文，輸出 600 字以內的重點摘要，結構：主題、涵蓋章節、" +
            "關鍵結論與公式名稱、重要名詞。只寫摘要內容，不要客套話，不要虛構沒讀到的內容。"
    const val OVERVIEW_SYSTEM =
        "你是課程整理器。用繁體中文寫一份資料夾概覽（Markdown，800 字以內），結構：" +
            "## 主題總覽\n## 文件地圖（每份一兩句：是什麼、涵蓋什麼）\n## 關鍵結論\n## 尚未涵蓋的問題。" +
            "只根據給的摘要寫，不要編造摘要以外的內容。"

    const val PACK_MAX_CHARS = 7_000
    const val OVERVIEW_INPUT_CAP = 11_000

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

    fun buildSourceSummaryPrompt(title: String, packText: String): String =
        "【講義標題】$title\n【內容】\n${packText.take(PACK_MAX_CHARS)}"

    fun buildFinalSummaryPrompt(title: String, packSummaries: List<String>): String =
        "【講義標題】$title\n下面是這份講義各部分的摘要，請合成一份完整摘要（600 字以內）。\n" +
            packSummaries.joinToString("\n\n") { it.take(800) }.take(OVERVIEW_INPUT_CAP)

    fun buildOverviewPrompt(folderName: String, entries: List<Pair<String, String>>): String =
        buildString {
            appendLine("【資料夾】$folderName")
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
