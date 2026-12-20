package com.vic.inkflow.ai

import com.vic.inkflow.agent.AgentGoal
import com.vic.inkflow.agent.AgentLoop
import com.vic.inkflow.agent.AgentOutcome
import com.vic.inkflow.agent.AgentStep
import com.vic.inkflow.agent.NewFlowDoc
import com.vic.inkflow.agent.OpenDocument
import com.vic.inkflow.agent.ProjectCorpus
import com.vic.inkflow.agent.ProjectPassage
import com.vic.inkflow.agent.ProjectSourceInfo
import com.vic.inkflow.agent.FlowDocCorpus
import com.vic.inkflow.agent.FlowDocInfo
import com.vic.inkflow.agent.FlowDocPassage
import com.vic.inkflow.agent.flowDocReadTools
import com.vic.inkflow.agent.projectReadTools
import com.vic.inkflow.agent.projectWriteTools
import com.vic.inkflow.ui.DEFAULT_NVIDIA_MODEL
import com.vic.inkflow.ui.LocalAiConfig
import com.vic.inkflow.ui.NVIDIA_BASE_URL
import com.vic.inkflow.ui.OpenAiAgentProvider
import com.vic.inkflow.ui.ProposedEditsState
import com.vic.inkflow.ui.mergeProposedEdits
import com.vic.inkflow.ui.validateSuggestedEdits
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/**
 * **真模型**的 AI 全流程驗收（使用者要求：裝機前由 agent 自己對真 AI 跑過完整流程）。
 *
 * 與 [com.vic.inkflow.ui.AgentWorkflowSimTest]（腳本模型，走同樣程式路徑）互補：
 * 這裡用真正的 NVIDIA OpenAI 相容端點驅動真正的 [AgentLoop] 與真正的工具
 * （propose_edit／create_flow_doc／讀講義／讀筆記），涵蓋小段編輯、空文件整份新增、
 * 附引用問答、新文件草稿四類。情境素材是確定的（fixture 講義裡埋一個可斷言的數據），
 * 所以每個情境都能機械驗收：提案通過驗證、引用格式正確、回答含事實、
 * 工具呼叫數在預算內、沒有重複呼叫。
 *
 * **金鑰**：讀 `<home>/.inkflow-agent/nvidia_key.txt`（repo 外，永不入版控）：
 * 第一行 nvapi key；第二行可選模型（預設 [DEFAULT_NVIDIA_MODEL]）。
 * 檔案不存在 → 這組測試整組略過（一般的 `ink build -Tests` 不會變紅也不會上網）；
 * 要跑真驗證就 `ink build -Tests 'com.vic.inkflow.ai.AiE2eSuite' -Cap 900`。
 *
 * 上機紀律：裝平板**之前**先跑這組；全綠才 `ink build -Install`。
 */
class AiE2eSuite {

    // ── 設定 ─────────────────────────────────────────────────────────────

    private fun e2eConfig(): LocalAiConfig? {
        val file = File(System.getProperty("user.home"), ".inkflow-agent/nvidia_key.txt")
        val lines = runCatching { file.readLines().map { it.trim() }.filter { it.isNotEmpty() } }
            .getOrNull().orEmpty()
        val key = lines.getOrNull(0) ?: return null
        if (!key.startsWith("nvapi-")) return null
        val model = lines.getOrNull(1)?.takeIf { it.isNotBlank() } ?: DEFAULT_NVIDIA_MODEL
        return LocalAiConfig(
            baseUrl = NVIDIA_BASE_URL,
            model = model,
            apiKey = key,
            reasoningEffort = ""
        )
    }

    private fun requireConfig(): LocalAiConfig {
        val cfg = e2eConfig()
        assumeTrue(
            "略過真模型 E2E：請把 nvapi key 放到 ~/.inkflow-agent/nvidia_key.txt（第一行 key，第二行可選模型）",
            cfg != null
        )
        return cfg!!
    }

    // ── fixture：確定內容的講義與筆記（可斷言）────────────────────────────

    private companion object {
        val lectureChunks = listOf(
            "第一章　電容。電容以電場形式儲存能量，平板電容的電容量 C = εA/d。" +
                "充電時電流先大後小，時間常數 τ = RC。",
            "第二章　電感與 RLC。電感以磁場形式儲存能量。" +
                "RLC 並聯電路的共振頻率是 1.7 kHz（Q 值 12），共振時阻抗最大。",
            "第三章　濾波。低通濾波器讓低頻通過；截止頻率 fc = 1/(2πRC)。"
        )

        val noteChunks = listOf(
            "共振實驗步驟：先接好 RLC 並聯電路，訊號產生器從 100 Hz 掃到 5 kHz，" +
                "示波器觀察電壓峰值。實測共振頻率 1.71 kHz，與理論 1.7 kHz 相符。"
        )
    }

    private class FakeProjectCorpus : ProjectCorpus {
        override suspend fun sources(): List<ProjectSourceInfo> = listOf(
            ProjectSourceInfo(id = 1L, title = "電子學講義", kind = "pdf", pageCount = 12, charCount = 900)
        )

        override suspend fun search(query: String, limit: Int): List<ProjectPassage> {
            val terms = query.split(' ', '　', '，').filter { it.length >= 2 }
            val hits = lectureChunks.withIndex().filter { (_, text) -> terms.any { it in text } }
            return hits.take(limit).map { (idx, text) ->
                ProjectPassage(
                    sourceId = 1L,
                    title = "電子學講義",
                    chunkIndex = idx,
                    pageStart = idx * 4 + 1,
                    pageEnd = idx * 4 + 4,
                    heading = "第${idx + 1}章",
                    text = text,
                    score = 1.0
                )
            }
        }

        override suspend fun read(sourceId: Long, fromChunk: Int, count: Int): List<ProjectPassage> =
            lectureChunks.drop(fromChunk).take(count).mapIndexed { i, text ->
                ProjectPassage(
                    sourceId = 1L,
                    title = "電子學講義",
                    chunkIndex = fromChunk + i,
                    pageStart = (fromChunk + i) * 4 + 1,
                    pageEnd = (fromChunk + i) * 4 + 4,
                    heading = "第${fromChunk + i + 1}章",
                    text = text
                )
            }
    }

    private class FakeFlowDocCorpus : FlowDocCorpus {
        override suspend fun docs(): List<FlowDocInfo> = listOf(
            FlowDocInfo(id = "note-1", title = "共振實驗筆記", charCount = noteChunks.sumOf { it.length }, updatedAt = 1L)
        )

        override suspend fun search(query: String, limit: Int): List<FlowDocPassage> {
            val terms = query.split(' ', '　', '，').filter { it.length >= 2 }
            val hit = terms.any { it in noteChunks[0] }
            return if (hit) {
                listOf(
                    FlowDocPassage(
                        docId = "note-1",
                        title = "共振實驗筆記",
                        chunkIndex = 0,
                        text = noteChunks[0]
                    )
                )
            } else {
                emptyList()
            }
        }

        override suspend fun read(docId: String, fromChunk: Int, count: Int): List<FlowDocPassage> =
            noteChunks.drop(fromChunk).take(count).mapIndexed { i, text ->
                FlowDocPassage(
                    docId = "note-1",
                    title = "共振實驗筆記",
                    chunkIndex = fromChunk + i,
                    text = text
                )
            }
    }

    // ── 執行器：與 runProjectAgent 同一條接線 ────────────────────────────

    private data class RunReport(
        val outcome: AgentOutcome,
        val state: ProposedEditsState,
        val newDoc: NewFlowDoc?,
        val refusedRepeats: Int,
        val durationMs: Long
    ) {
        val toolCalls: Int get() = outcome.trace?.toolCalls ?: 0
        val failureText: String
            get() = outcome.failure?.let { f -> "failure=$f raw=${outcome.rawAnswer?.take(200) ?: "none"}" }
                ?: "no failure"
    }

    private suspend fun runAgent(
        cfg: LocalAiConfig,
        instruction: String,
        document: String,
        documentAttached: Boolean = true
    ): RunReport {
        val started = System.currentTimeMillis()
        var proposed = ProposedEditsState()
        var newDoc: NewFlowDoc? = null
        var refusedRepeats = 0
        val openDoc = OpenDocument("電子學筆記", document.length) { offset, length ->
            if (offset >= document.length) "" else document.substring(offset, (offset + length).coerceAtMost(document.length))
        }
        val writeTools = if (documentAttached) {
            projectWriteTools(
                editSink = { edits ->
                    val merged = mergeProposedEdits(document, proposed, edits)
                    proposed = merged.state
                    merged.error
                },
                docSink = { draft ->
                    newDoc = draft
                    null
                },
                openDocument = openDoc
            )
        } else {
            emptyList()
        }
        val outcome = AgentLoop(
            provider = OpenAiAgentProvider(cfg),
            tools = projectReadTools(FakeProjectCorpus()) +
                flowDocReadTools(FakeFlowDocCorpus()) +
                writeTools,
            maxSteps = 10,
            maxToolCalls = 12,
            answerMode = true
        ).run(
            AgentGoal(
                instruction = instruction,
                documentName = "電子學筆記",
                documentText = if (documentAttached) document.take(1_600) else "",
                documentAttached = documentAttached
            )
        ) { step ->
            if (step is AgentStep.ToolOutcome && !step.ok && step.summary.contains("已執行過")) {
                refusedRepeats++
            }
        }
        return RunReport(outcome, proposed, newDoc, refusedRepeats, System.currentTimeMillis() - started)
    }

    private fun assertEfficient(name: String, report: RunReport, maxToolCalls: Int = 8) {
        println(
            "[E2E] $name ok=${report.outcome.failure == null} tools=${report.toolCalls} " +
                "steps=${report.outcome.trace?.steps} ms=${report.durationMs} " +
                "edits=${report.state.edits.size} newDoc=${report.newDoc != null}"
        )
        // 同組參數重複呼叫：第 1 次被拒後模型應改；第 2 次被拒＝強制停止收集（AgentLoop 機制）。
        // 上限 2＝每組參數最多被拒 2 次；再多的重複輪根本不會發生。
        assertTrue(
            "$name：重複被拒應 ≤ 2（機制上限；實測 ${report.refusedRepeats}）",
            report.refusedRepeats <= 2
        )
        assertTrue(
            "$name：工具呼叫數應 ≤ $maxToolCalls（實測 ${report.toolCalls}）",
            report.toolCalls in 1..maxToolCalls
        )
        assertTrue(
            "$name：單情境應在 240 秒內（實測 ${report.durationMs / 1000}s）",
            report.durationMs < 240_000
        )
    }

    private fun requireNoFailure(name: String, report: RunReport) {
        assertNull(
            "$name：agent 不該失敗。${report.failureText}",
            report.outcome.failure
        )
    }

    // ── 情境 ─────────────────────────────────────────────────────────────

    @Test
    fun `E2E 小段編輯 - 指示改一句 - 提案通過驗證`() = runBlocking {
        val cfg = requireConfig()
        val doc = "# 電子學筆記\n\n電容儲存電場能量。\n\n電感儲存磁場能量。\n"
        val report = runAgent(
            cfg,
            "把「電容儲存電場能量。」這一句改寫成「電容以電場形式儲存能量，E = ½CV²。」，其他內容不要動。" +
                "用 propose_edit 提出，SEARCH 要逐字複製原文。",
            document = doc
        )
        requireNoFailure("小段編輯", report)
        assertTrue("小段編輯：應有編輯提案（edits=${report.state.edits.size}）", report.state.edits.isNotEmpty())
        assertEquals(
            "小段編輯：提案必須通過與正式 UI 相同的驗證（SEARCH 唯一命中）：" +
                "${validateSuggestedEdits(doc, report.state.edits)}",
            null,
            validateSuggestedEdits(doc, report.state.edits)
        )
        assertTrue(
            "小段編輯：REPLACE 應含指定的新內容：${report.state.edits.firstOrNull()?.replace?.take(80)}",
            report.state.edits.any { it.replace.contains("電場形式") }
        )
        assertEfficient("小段編輯", report)
    }

    @Test
    fun `E2E 空文件整份新增 - search 空字串提案`() = runBlocking {
        val cfg = requireConfig()
        val report = runAgent(
            cfg,
            "這份文件是空的。請用 propose_edit（search 留空字串）寫一份〈電容與電感〉的筆記：" +
                "三個段落（## 標題），第一段講電容、第二段講電感、第三段講兩者的差異。",
            document = ""
        )
        requireNoFailure("整份新增", report)
        val whole = report.state.edits.firstOrNull { it.search.isEmpty() }
        assertNotNull("整份新增：空文件應有一處 search=\"\" 的提案", whole)
        assertTrue(
            "整份新增：至少 100 字（實測 ${whole!!.replace.length}）",
            whole.replace.length > 100
        )
        assertEfficient("整份新增", report)
    }

    @Test
    fun `E2E 問答附引用 - 讀講義與筆記回答事實`() = runBlocking {
        val cfg = requireConfig()
        val report = runAgent(
            cfg,
            "專案裡的講義說 RLC 並聯電路的共振頻率是多少？筆記裡的實測值又是多少？請引用來源回答。",
            document = "# 電子學筆記\n\n（問題與目前文件內容無關。）",
            documentAttached = true
        )
        requireNoFailure("問答引用", report)
        val answer = report.outcome.answer
        assertNotNull("問答引用：answer 模式應有回答", answer)
        assertTrue(
            "問答引用：回答應含講義裡的事實 1.7：${answer!!.markdown.take(120)}",
            answer.markdown.contains("1.7")
        )
        assertTrue(
            "問答引用：回答應含筆記裡的實測值 1.71：${answer.markdown.take(200)}",
            answer.markdown.contains("1.71")
        )
        assertTrue(
            "問答引用：至少一條引用（講義或筆記）：${answer.citations}",
            answer.citations.any { it.contains("電子學講義") || it.contains("共振實驗筆記") }
        )
        assertEfficient("問答引用", report)
    }

    @Test
    fun `E2E 新文件提案 - create_flow_doc 草稿`() = runBlocking {
        val cfg = requireConfig()
        val report = runAgent(
            cfg,
            "根據專案裡的《共振實驗筆記》，用 create_flow_doc 起草一份《共振實驗報告》：" +
                "三段（目的、方法、結果），結果要引用實測共振頻率。",
            document = "# 電子學筆記\n\n（目前文件不需要修改。）",
            documentAttached = true
        )
        requireNoFailure("新文件提案", report)
        val draft = report.newDoc
        assertNotNull("新文件提案：應有草稿", draft)
        assertTrue("新文件提案：標題應含「報告」：${draft!!.title}", draft.title.contains("報告"))
        assertTrue(
            "新文件提案：草稿至少 80 字（實測 ${draft.markdown.length}）",
            draft.markdown.length > 80
        )
        assertEfficient("新文件提案", report)
    }
}
