package com.vic.inkflow.ui

import com.vic.inkflow.agent.AgentGoal
import com.vic.inkflow.agent.AgentLoop
import com.vic.inkflow.agent.AgentOutcome
import com.vic.inkflow.agent.AgentProvider
import com.vic.inkflow.agent.AgentStep
import com.vic.inkflow.agent.AgentTool
import com.vic.inkflow.agent.LlmRequest
import com.vic.inkflow.agent.LlmResponse
import com.vic.inkflow.agent.LlmToolCall
import com.vic.inkflow.agent.ToolResult
import com.vic.inkflow.json.JsonValue
import com.vic.inkflow.schema.SchemaNode
import com.vic.inkflow.schema.SchemaProp
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * AI 工作流的自動模擬：用腳本化模型驅動真正的 AgentLoop，再把每一步經由
 * [agentStepLabel] 組成逐字稿文字（與 LocalAiPanel 的 onProgress 完全相同）。
 *
 * 這取代人工在平板上跑 agent：不需要真的模型、不需要網路，
 * 但走的是正式程式碼路徑（工具驗證、額度、提案拒絕、compose）。
 */
class AgentWorkflowSimTest {

    /** 依腳本回應 gather；compose（agent_answer schema）固定回一段答案。 */
    private class SimModel(
        private val script: List<LlmResponse>,
        private val answerJson: String
    ) : AgentProvider {
        override val supportsToolCalls: Boolean = true
        val requests = mutableListOf<LlmRequest>()
        private var gatherCount = 0

        override suspend fun complete(request: LlmRequest, onReasoningDelta: (String) -> Unit): LlmResponse {
            requests += request
            if (request.responseSchema?.name == "agent_answer") {
                return LlmResponse(text = answerJson)
            }
            return script.getOrElse(gatherCount) { LlmResponse(text = "") }
                .also { gatherCount++ }
        }
    }

    /** 記錄呼叫的假工具；行為由 [onRun] 決定。 */
    private class SimTool(
        override val name: String,
        override val description: String,
        override val inputSchema: SchemaNode,
        private val onRun: (JsonValue) -> ToolResult
    ) : AgentTool {
        val calls = mutableListOf<JsonValue>()
        override suspend fun run(input: JsonValue): ToolResult {
            calls += input
            return onRun(input)
        }
    }

    private fun toolCall(name: String, args: String): LlmResponse = LlmResponse(
        text = "",
        toolCalls = listOf(LlmToolCall(id = "call-$name", name = name, argumentsJson = args))
    )

    private val searchSchema = SchemaNode.Obj(listOf(SchemaProp("query", SchemaNode.Str())))
    private val readSchema = SchemaNode.Obj(listOf(SchemaProp("offset", SchemaNode.Num(integer = true))))
    private val proposeSchema = SchemaNode.Obj(
        listOf(
            SchemaProp(
                "edits",
                SchemaNode.Arr(
                    SchemaNode.Obj(
                        listOf(
                            SchemaProp("search", SchemaNode.Str()),
                            SchemaProp("replace", SchemaNode.Str())
                        )
                    )
                )
            )
        )
    )

    private val answerJson =
        """{"answer_md":"**電容** 是儲存電荷的元件。已提出 2 處修改。","citations":["《電子》 p.3"]}"""

    /** 跑一輪並收集逐字稿會看到的文字（與面板的 onProgress 同路徑）。 */
    private suspend fun runSim(
        loop: AgentLoop,
        instruction: String
    ): Pair<AgentOutcome, String> {
        val reasoning = StringBuilder()
        val outcome = loop.run(AgentGoal(instruction = instruction)) { step: AgentStep ->
            agentStepLabel(step).takeIf { it.isNotBlank() }?.let { reasoning.appendLine(it) }
        }
        return outcome to reasoning.toString()
    }

    @Test
    fun `提案被拒後會重試，步驟文字依序進逐字稿`() = runTest {
        var proposeCount = 0
        val search = SimTool("project_search", "搜尋講義", searchSchema) {
            ToolResult(ok = true, summary = "「電容」找到 3 段：…")
        }
        val read = SimTool("read_current_document", "讀目前文件", readSchema) {
            ToolResult(ok = true, summary = "《電子》第 0–2600 字（全長 15808）")
        }
        val propose = SimTool("propose_edit", "提出修改", proposeSchema) {
            proposeCount++
            if (proposeCount == 1) {
                ToolResult(
                    ok = false,
                    summary = "第 1 處的 SEARCH 是空的，但文件不是空的；請從文件原文逐字複製 SEARCH"
                )
            } else {
                ToolResult(ok = true, summary = "已提出 2 處修改，等使用者確認後才會寫入（尚未寫入）。")
            }
        }
        val model = SimModel(
            listOf(
                toolCall("project_search", """{"query":"電容"}"""),
                toolCall("read_current_document", """{"offset":0}"""),
                toolCall("propose_edit", """{"edits":[{"search":"","replace":"x"}]}"""),
                toolCall(
                    "propose_edit",
                    """{"edits":[{"search":"a","replace":"b"},{"search":"c","replace":"d"}]}"""
                ),
                LlmResponse(text = "") // 不再呼叫工具 → gathered
            ),
            answerJson
        )
        val loop = AgentLoop(
            provider = model,
            tools = listOf(search, read, propose),
            maxSteps = 10,
            maxToolCalls = 12,
            answerMode = true
        )

        val (outcome, reasoning) = runSim(loop, "這份文件在講什麼？順便改錯字")

        // 提案被拒一次、重試成功：同一輪真正跑了兩次。
        assertEquals(2, propose.calls.size)
        assertNull(outcome.failure)
        assertNotNull(outcome.answer)
        assertTrue(outcome.answer!!.markdown.contains("電容"))
        assertEquals(1, outcome.answer!!.citations.size)

        val lines = reasoning.trim().lines()
        assertEquals("▸ 搜尋「電容」", lines[0])
        assertTrue(lines[1].startsWith("✓ 「電容」找到 3 段"))
        assertEquals("▸ 翻閱目前文件（第 0 字起）", lines[2])
        assertTrue(lines[3].startsWith("✓ 《電子》第 0–2600 字"))
        assertEquals("▸ 提出修改（1 處）", lines[4])
        assertTrue(lines[5].startsWith("✗ 第 1 處的 SEARCH 是空的"))
        assertEquals("▸ 提出修改（2 處）", lines[6])
        assertTrue(lines[7].startsWith("✓ 已提出 2 處修改"))
        // 沒有爆額度，不該出現警告。
        assertFalse(lines.any { it.startsWith("⚠ 已達工具額度") })
    }

    @Test
    fun `工具額度用完仍會強制整理回答`() = runTest {
        val search = SimTool("project_search", "搜尋講義", searchSchema) {
            ToolResult(ok = true, summary = "找到 1 段")
        }
        val model = SimModel(
            listOf(
                toolCall("project_search", """{"query":"a"}"""),
                toolCall("project_search", """{"query":"b"}"""),
                toolCall("project_search", """{"query":"c"}"""),
                toolCall("project_search", """{"query":"d"}""")
            ),
            answerJson
        )
        val loop = AgentLoop(
            provider = model,
            tools = listOf(search),
            maxSteps = 10,
            maxToolCalls = 3,
            answerMode = true
        )

        val (outcome, reasoning) = runSim(loop, "找一個東西")

        // 第四個呼叫不執行：第三個之後就停下來整理回答。
        assertEquals(3, search.calls.size)
        assertTrue(reasoning.contains("⚠ 已達工具額度（3 次）"))
        assertNotNull(outcome.answer)
        assertNull(outcome.failure)
        assertEquals(3, outcome.trace?.toolCalls)
    }
}
