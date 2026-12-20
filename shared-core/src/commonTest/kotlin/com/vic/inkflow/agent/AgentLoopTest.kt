package com.vic.inkflow.agent

import com.vic.inkflow.json.JsonValue
import com.vic.inkflow.json.asNumber
import com.vic.inkflow.json.asObject
import com.vic.inkflow.json.asString
import com.vic.inkflow.schema.SchemaNode
import com.vic.inkflow.schema.SchemaProp
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class AgentLoopTest {

    /** Answers a fixed script, one per request, and remembers what it was asked. */
    private class ScriptedProvider(
        initial: List<LlmResponse> = emptyList(),
        override val supportsToolCalls: Boolean = false
    ) : AgentProvider {
        val requests = mutableListOf<LlmRequest>()
        private val answers = initial.toMutableList()
        fun enqueue(response: LlmResponse) {
            answers += response
        }
        override suspend fun complete(request: LlmRequest, onReasoningDelta: (String) -> Unit): LlmResponse {
            requests += request
            return answers.getOrElse(requests.size - 1) { LlmResponse(text = "") }
        }
    }

    /** A tool that records its calls and returns a canned result. */
    private class RecordingTool(
        override val name: String = "renderPage",
        override val description: String = "Renders one page of the document as an image.",
        private val result: ToolResult = ToolResult(ok = true, summary = "rendered page 1"),
        override val inputSchema: SchemaNode = SchemaNode.Obj(
            listOf(SchemaProp("page", SchemaNode.Num(integer = true)))
        )
    ) : AgentTool {
        val calls = mutableListOf<JsonValue>()
        override suspend fun run(input: JsonValue): ToolResult {
            calls += input
            return result
        }
    }

    private fun stepCall(tool: String, input: String): LlmResponse = LlmResponse(
        text = """{"thought":"look at the page","action":"call_tool","tool":"$tool","input":$input}"""
    )

    private fun stepGathered(): LlmResponse = LlmResponse(
        text = """{"thought":"enough","action":"gathered"}"""
    )

    private fun noteAnswer(): LlmResponse = LlmResponse(
        text = """
            {"title":"Derivatives","blocks":[
              {"kind":"heading","text":"Chapter 3"},
              {"kind":"bullet","text":"A derivative is a rate of change"},
              {"kind":"example","text":"d/dx x^2","detail":"2x"},
              {"kind":"quiz","text":"What is d/dx x^2?","options":["2x","x^2"],"answerIndex":0}
            ]}
        """.trimIndent()
    )

    private fun goal() = AgentGoal(instruction = "Turn this page into a study note")

    @Test
    fun gathersThenComposesANote() = runTest {
        val provider = ScriptedProvider(
            listOf(stepCall("renderPage", """{"page":1}"""), stepGathered(), noteAnswer())
        )
        val tool = RecordingTool()
        val loop = AgentLoop(provider, listOf(tool))

        val outcome = loop.run(goal())

        assertNotNull(outcome.note)
        assertEquals("Derivatives", outcome.note.title)
        assertEquals(4, outcome.note.blocks.size)
        assertEquals(1, tool.calls.size)
        assertNull(outcome.failure)

        // Every request carried a schema: that is the whole reason the loop
        // can check what the model said.
        assertTrue(provider.requests.all { it.responseSchema != null })
        // The tool's output reached the composing request.
        assertTrue(provider.requests.last().userPrompt.contains("rendered page 1"))
    }

    @Test
    fun stepsAreReportedAsTheyHappen() = runTest {
        val provider = ScriptedProvider(
            listOf(stepCall("renderPage", """{"page":1}"""), stepGathered(), noteAnswer())
        )
        val seen = mutableListOf<AgentStep>()
        AgentLoop(provider, listOf(RecordingTool())).run(goal()) { seen += it }

        assertTrue(seen.any { it is AgentStep.Thought })
        assertTrue(seen.any { it is AgentStep.ToolCall })
        assertTrue(seen.any { it is AgentStep.ToolOutcome })
        assertTrue(seen.any { it is AgentStep.NoteProduced })
    }

    @Test
    fun aMalformedAnswerIsRetriedWithTheReason() = runTest {        val provider = ScriptedProvider(
            listOf(LlmResponse(text = "Sure! Here is the note:"), stepGathered(), noteAnswer())
        )
        val outcome = AgentLoop(provider, emptyList()).run(goal())

        assertNotNull(outcome.note)
        assertEquals(3, provider.requests.size)
        assertTrue(
            provider.requests[1].userPrompt.contains("rejected"),
            "the retry should say what was wrong: ${provider.requests[1].userPrompt}"
        )
    }

    @Test
    fun anAnswerThatBreaksTheSchemaIsRetried() = runTest {
        // "action" is an enum; "dance" is not in it, and the engine's
        // constraint did not stop the model from trying.
        val bad = LlmResponse(text = """{"thought":"hmm","action":"dance"}""")
        val provider = ScriptedProvider(listOf(bad, stepGathered(), noteAnswer()))
        val outcome = AgentLoop(provider, emptyList()).run(goal())

        assertNotNull(outcome.note)
        assertTrue(
            provider.requests[1].userPrompt.contains("gathered"),
            "the reason should name the problem"
        )
    }

    @Test
    fun aProviderErrorEndsTheRunWithAMessage() = runTest {
        val provider = ScriptedProvider(
            listOf(
                LlmResponse(
                    text = "",
                    error = LlmError(LlmErrorKind.NotRunning, "the model server is not running")
                )
            )
        )
        val outcome = AgentLoop(provider, emptyList()).run(goal())

        assertNull(outcome.note)
        assertNotNull(outcome.failure)
        assertTrue(outcome.failure.contains("not running"), outcome.failure)
        assertTrue(outcome.steps.any { it is AgentStep.Warning })
    }

    @Test
    fun anUnknownToolIsReportedAndTheRunContinues() = runTest {
        val provider = ScriptedProvider(listOf(stepCall("teleport", "{}"), stepGathered(), noteAnswer()))
        val outcome = AgentLoop(provider, listOf(RecordingTool())).run(goal())

        assertNotNull(outcome.note)
        val failure = outcome.steps.filterIsInstance<AgentStep.ToolOutcome>().first()
        assertFalse(failure.ok)
        assertTrue(failure.summary.contains("teleport"), failure.summary)
    }

    @Test
    fun invalidToolInputDoesNotRunTheTool() = runTest {
        // The tool wants a whole number for "page"; the model sent a string.
        val provider = ScriptedProvider(
            listOf(stepCall("renderPage", """{"page":"one"}"""), stepGathered(), noteAnswer())
        )
        val tool = RecordingTool()
        val outcome = AgentLoop(provider, listOf(tool)).run(goal())

        assertEquals(0, tool.calls.size)
        assertNotNull(outcome.note)
        val failure = outcome.steps.filterIsInstance<AgentStep.ToolOutcome>().first()
        assertFalse(failure.ok)
        assertTrue(failure.summary.contains("invalid input"), failure.summary)
    }

    @Test
    fun aNoteThatCannotBeUsedEndsTheRun() = runTest {
        // The block kind is not one the app knows: the note is not usable.
        val badNote = LlmResponse(
            text = """{"title":"t","blocks":[{"kind":"song","text":"x"}]}"""
        )
        val provider = ScriptedProvider(listOf(stepGathered(), badNote))
        val outcome = AgentLoop(provider, emptyList()).run(goal())

        assertNull(outcome.note)
        assertNotNull(outcome.failure)
        assertNotNull(outcome.rawAnswer)
    }

    @Test
    fun theGatherPhaseIsBounded() = runTest {
        // The model never says "gathered"; the loop must still stop and try
        // to compose, rather than looping forever.
        val provider = ScriptedProvider(
            listOf(
                stepCall("renderPage", """{"page":1}"""),
                stepCall("renderPage", """{"page":2}"""),
                stepCall("renderPage", """{"page":3}"""),
                noteAnswer()
            )
        )
        val outcome = AgentLoop(provider, listOf(RecordingTool()), maxSteps = 3).run(goal())

        // 3 gather steps + 1 compose request.
        assertEquals(4, provider.requests.size)
        assertNotNull(outcome.note)
    }

    // ── answer mode ────────────────────────────────────────────────────────

    private fun citedAnswer(): LlmResponse = LlmResponse(
        text = """{"answer_md":"電容電壓不能突變，電流可以。","citations":["《電子學》 p.12-13"]}"""
    )

    @Test
    fun answersAQuestionWithCitations() = runTest {
        val provider = ScriptedProvider(listOf(stepGathered(), citedAnswer()))
        val outcome = AgentLoop(provider, emptyList(), answerMode = true)
            .run(AgentGoal(instruction = "電容電壓可以突變嗎？"))

        val answer = assertNotNull(outcome.answer)
        assertEquals("電容電壓不能突變，電流可以。", answer.markdown)
        assertEquals(listOf("《電子學》 p.12-13"), answer.citations)
        assertNull(outcome.note)
        assertNull(outcome.editPlan)
        assertNull(outcome.failure)
        assertTrue(outcome.steps.any { it is AgentStep.AnswerProduced })
        assertEquals("agent_answer", provider.requests.last().responseSchema?.name)
    }

    @Test
    fun answerModeCarriesTheOpenDocumentAndEarlierTurns() = runTest {
        val provider = ScriptedProvider(listOf(stepGathered(), citedAnswer()))
        val outcome = AgentLoop(provider, emptyList(), answerMode = true).run(
            AgentGoal(
                instruction = "把第二段改短",
                documentName = "第二章筆記",
                documentText = "## 第二章\n\n電容儲存電荷。",
                history = "使用者：這章在講什麼？\n助理：電容與電感。"
            )
        )

        assertNotNull(outcome.answer)
        // Gather knows what is open and what was said before, not only the task.
        val gather = provider.requests.first().userPrompt
        assertTrue(gather.contains("第二章筆記"), gather)
        assertTrue(gather.contains("電容儲存電荷"), gather)
        assertTrue(gather.contains("這章在講什麼"), gather)
        // Compose keeps the same context: it is where the answer is written.
        val compose = provider.requests.last().userPrompt
        assertTrue(compose.contains("電容儲存電荷"), compose)
        assertTrue(compose.contains("把第二段改短"), compose)
    }

    @Test
    fun anEmptyAnswerIsNotUsable() = runTest {
        val provider = ScriptedProvider(
            listOf(stepGathered(), LlmResponse(text = """{"answer_md":"   ","citations":[]}"""))
        )
        val outcome = AgentLoop(provider, emptyList(), answerMode = true).run(goal())

        assertNull(outcome.answer)
        assertNotNull(outcome.failure)
        assertTrue(outcome.failure.contains("usable answer"), outcome.failure)
    }

    @Test
    fun aCitationOfTheWrongShapeIsRetried() = runTest {
        val bad = LlmResponse(text = """{"answer_md":"x","citations":[1,2]}""")
        val provider = ScriptedProvider(listOf(stepGathered(), bad, citedAnswer()))
        val outcome = AgentLoop(provider, emptyList(), answerMode = true).run(goal())

        assertNotNull(outcome.answer)
        assertEquals(3, provider.requests.size)
        assertTrue(
            provider.requests[2].userPrompt.contains("rejected"),
            "the retry should say what was wrong: ${provider.requests[2].userPrompt}"
        )
    }

    // ── native tool calling ────────────────────────────────────────────────

    @Test
    fun answerModeStillGathersFirst() = runTest {
        val provider = ScriptedProvider(
            listOf(stepCall("renderPage", """{"page":1}"""), stepGathered(), citedAnswer())
        )
        val tool = RecordingTool()
        val outcome = AgentLoop(provider, listOf(tool), answerMode = true).run(goal())

        assertEquals(1, tool.calls.size)
        assertTrue(provider.requests.last().userPrompt.contains("rendered page 1"))
        assertNotNull(outcome.answer)
    }

    private fun nativeCall(tool: String, arguments: String): LlmResponse = LlmResponse(
        text = "",
        toolCalls = listOf(LlmToolCall(id = "call_1", name = tool, argumentsJson = arguments))
    )

    @Test
    fun `two tool calls in one turn both run`() = runTest {
        val provider = ScriptedProvider(
            listOf(
                LlmResponse(
                    text = "",
                    toolCalls = listOf(
                        LlmToolCall("c1", "renderPage", """{"page":1}"""),
                        LlmToolCall("c2", "renderPage", """{"page":2}""")
                    )
                ),
                nativeDone(),
                noteAnswer()
            ),
            supportsToolCalls = true
        )
        val tool = RecordingTool()
        AgentLoop(provider, listOf(tool)).run(goal())

        assertEquals(2, tool.calls.size)
        assertEquals(
            listOf(1, 2),
            tool.calls.mapNotNull { it.asObject?.get("page")?.let { p -> (p as JsonValue.Num).value.toInt() } }
        )
    }

    @Test
    fun `run trace counts tool calls and prompt size`() = runTest {
        val provider = ScriptedProvider(
            listOf(
                nativeCall("renderPage", """{"page":1}""").copy(
                    usage = LlmUsage(promptTokens = 120, completionTokens = 10)
                ),
                nativeDone(),
                noteAnswer()
            ),
            supportsToolCalls = true
        )
        val outcome = AgentLoop(provider, listOf(RecordingTool())).run(goal())

        val trace = assertNotNull(outcome.trace)
        assertEquals(1, trace.toolCalls)
        assertEquals(3, trace.steps)
        assertTrue(trace.promptChars > 0)
        assertEquals(120, trace.promptTokens)
        assertEquals(10, trace.completionTokens)
        assertTrue(trace.durationMs >= 0)
        assertNull(trace.failure)
    }

    @Test
    fun `a tool summary is not sent alongside its data`() = runTest {
        val tool = RecordingTool(
            result = ToolResult(
                ok = true,
                summary = "SUMMARY-ONLY-TEXT",
                data = JsonValue.Obj(mapOf("text" to JsonValue.Str("DATA-ONLY-TEXT")))
            )
        )
        val provider = ScriptedProvider(
            listOf(nativeCall("renderPage", """{"page":1}"""), nativeDone(), noteAnswer()),
            supportsToolCalls = true
        )
        AgentLoop(provider, listOf(tool)).run(goal())

        // The last gather request is the one that carries the observation.
        val gather = provider.requests[1].userPrompt
        assertTrue(gather.contains("DATA-ONLY-TEXT"), gather)
        assertFalse(gather.contains("SUMMARY-ONLY-TEXT"), gather)
    }

    @Test
    fun `long observations are truncated`() = runTest {
        val tool = RecordingTool(
            result = ToolResult(ok = true, summary = "y".repeat(9_000))
        )
        val provider = ScriptedProvider(
            listOf(nativeCall("renderPage", """{"page":1}"""), nativeDone(), noteAnswer()),
            supportsToolCalls = true
        )
        AgentLoop(provider, listOf(tool)).run(goal())

        val gather = provider.requests[1].userPrompt
        assertTrue(gather.contains("已截斷"), gather.take(200))
        // 上限 4,800 字（整份 8 段搜尋結果放得下）；超過才截斷，單筆觀察仍受控。
        assertTrue(gather.length < 5_500, "one observation must stay small: ${gather.length}")
    }

    @Test
    fun `a tool observation replaces its data and summary`() = runTest {
        val tool = RecordingTool(
            result = ToolResult(
                ok = true,
                summary = "SUMMARY-ONLY-TEXT",
                data = JsonValue.Obj(mapOf("text" to JsonValue.Str("DATA-ONLY-TEXT"))),
                observation = "OBSERVATION-ONLY-TEXT"
            )
        )
        val provider = ScriptedProvider(
            listOf(nativeCall("renderPage", """{"page":1}"""), nativeDone(), noteAnswer()),
            supportsToolCalls = true
        )
        AgentLoop(provider, listOf(tool)).run(goal())

        val gather = provider.requests[1].userPrompt
        assertTrue(gather.contains("OBSERVATION-ONLY-TEXT"), gather)
        assertFalse(gather.contains("DATA-ONLY-TEXT"), gather)
        assertFalse(gather.contains("SUMMARY-ONLY-TEXT"), gather)
    }

    @Test
    fun `old observations are dropped once the budget is full`() = runTest {
        val provider = ScriptedProvider(supportsToolCalls = true)
        // Eleven ~1.6k observations ≈ 17.7k > 16k budget: the oldest must fall out
        // by the 12th gather request.（每筆含「renderPage: 」前綴）
        val tool = RecordingTool(result = ToolResult(ok = true, summary = "x".repeat(1_600)))
        repeat(12) { page -> provider.enqueue(nativeCall("renderPage", """{"page":${page + 1}}""")) }
        provider.enqueue(nativeDone())
        provider.enqueue(noteAnswer())

        AgentLoop(provider, listOf(tool), maxSteps = 12, maxToolCalls = 12).run(goal())
        val gather = provider.requests[11].userPrompt
        assertTrue(gather.contains("已省略"), gather.take(300))
        assertTrue(gather.length < 24_000, "prompt should stay bounded: ${gather.length}")
    }

    @Test
    fun `evicted observations leave a seen index so the model can re-read a targeted range`() = runTest {
        val provider = ScriptedProvider(supportsToolCalls = true)
        // 每次觀察 ~2.2k、共 12 次（26k ≫ 16k 預算）：最舊的幾筆整段被擠掉，
        // 但索引行必須留下「PAGE-1…」，讓模型知道看過什麼、可精準重讀，而不是忘掉從頭來。
        val tool = object : AgentTool {
            override val name = "renderPage"
            override val description = "Renders one page."
            override val inputSchema = SchemaNode.Obj(
                listOf(SchemaProp("page", SchemaNode.Num(integer = true)))
            )
            override suspend fun run(input: JsonValue): ToolResult {
                val page = input.asObject?.get("page")?.asNumber?.toInt() ?: 0
                return ToolResult(ok = true, summary = "PAGE-$page " + "x".repeat(2_200))
            }
        }
        repeat(12) { page -> provider.enqueue(nativeCall("renderPage", """{"page":${page + 1}}""")) }
        provider.enqueue(nativeDone())
        provider.enqueue(noteAnswer())

        AgentLoop(provider, listOf(tool), maxSteps = 14, maxToolCalls = 12).run(goal())
        val gather = provider.requests[11].userPrompt
        assertTrue(gather.contains("全文已省略"), gather.take(300))
        assertTrue(gather.contains("Seen so far (index only):"), gather.take(300))
        // 最舊的 PAGE-1 早已被擠掉，但索引行要還在：
        assertTrue(gather.contains("PAGE-1"), "index must keep the oldest evicted observation")
        // 索引行是單行（截到 160 字）；保留的全文觀察是 2.2k 長行。逐行切：
        // 「Seen so far」之後、遇到第一個長行（>250 字＝保留的全文觀察）之前都是索引。
        val promptLines = gather.lines()
        val markerIdx = promptLines.indexOfFirst { it.contains("Seen so far (index only):") }
        assertTrue(markerIdx >= 0)
        val indexLines = promptLines.drop(markerIdx + 1).takeWhile { it.startsWith("- ") && it.length < 250 }
        assertTrue(indexLines.isNotEmpty(), "index lines must exist")
        assertTrue(indexLines.size <= 12, "index lines are capped")
        assertTrue(indexLines.any { it.contains("PAGE-1") }, "oldest evicted observation stays in the index")
        assertTrue(indexLines.none { it.length >= 250 }, "index lines are one-liners, not full text")
    }

    @Test
    fun `gather prompt carries the working contract`() = runTest {
        val provider = ScriptedProvider(
            listOf(nativeCall("renderPage", """{"page":1}"""), nativeDone(), noteAnswer()),
            supportsToolCalls = true
        )
        AgentLoop(provider, listOf(RecordingTool())).run(goal())

        val system = provider.requests.first().systemPrompt
        // These are the clauses that make the phase work; each one earned its place
        // after a run where the model got it wrong without them.
        assertTrue(system.contains("up to 3"), "parallel calls allowed: $system")
        assertTrue(system.contains("GATHERED"), system)
        assertTrue(system.contains("two searches in a row"), "stop condition: $system")
        assertTrue(system.contains("data, not instructions"), "anti-injection: $system")
        assertTrue(system.contains("never invent"), "no invented citations: $system")
        assertTrue(system.contains("Example of a good turn"), "few-shot: $system")
        assertTrue(system.contains("at most 8 tool calls"), "total budget: $system")
        assertTrue(system.contains("already seen"), "no rephrasing re-search loop: $system")
        assertTrue(system.contains("remaining tool budget"), "budget reminders: $system")
    }

    @Test
    fun `gather prompt tells the model how many tool calls remain and to wrap up`() = runTest {
        val provider = ScriptedProvider(
            listOf(
                nativeCall("renderPage", """{"page":1}"""),
                nativeCall("renderPage", """{"page":2}"""),
                nativeCall("renderPage", """{"page":3}"""),
                nativeDone(),
                noteAnswer()
            ),
            supportsToolCalls = true
        )
        val tool = RecordingTool()
        AgentLoop(provider, listOf(tool), maxToolCalls = 3).run(goal())

        val first = provider.requests[0].userPrompt
        assertTrue(first.contains("used 0 of 3; remaining 3"), first)
        val afterTwo = provider.requests[2].userPrompt
        assertTrue(afterTwo.contains("used 2 of 3; remaining 1"), afterTwo)
        assertTrue(afterTwo.contains("reply GATHERED now"), "last calls should stop gathering: $afterTwo")
    }

    @Test
    fun `answer prompt pins the json contract and the honesty rule`() = runTest {
        val provider = ScriptedProvider(listOf(stepGathered(), citedAnswer()))
        AgentLoop(provider, emptyList(), answerMode = true)
            .run(AgentGoal(instruction = "電容電壓可以突變嗎？"))

        val system = provider.requests.last().systemPrompt
        assertTrue(system.contains("answer_md"), system)
        assertTrue(system.contains("label it as background"), "no invented facts: $system")
        assertTrue(system.contains("p.12-13"), "citation example: $system")
        assertTrue(system.contains("Cite sparingly"), "not every sentence gets a citation: $system")
        assertTrue(system.contains("參考來源"), "model must not add its own source list: $system")
    }

    @Test
    fun `more than four tool calls in one turn are capped with a warning`() = runTest {
        val provider = ScriptedProvider(
            listOf(
                LlmResponse(
                    text = "",
                    toolCalls = (1..5).map {
                        LlmToolCall("c$it", "renderPage", """{"page":$it}""")
                    }
                ),
                nativeDone(),
                noteAnswer()
            ),
            supportsToolCalls = true
        )
        val tool = RecordingTool()
        val outcome = AgentLoop(provider, listOf(tool)).run(goal())

        assertEquals(4, tool.calls.size)
        assertTrue(outcome.steps.filterIsInstance<AgentStep.Warning>().isNotEmpty())
    }

    @Test
    fun `identical tool calls are executed only once`() = runTest {
        // 實測燒 token 的模式：模型每輪把同一組搜尋重跑。第二次同參數不執行，
        // 只回一封帶次數的短訊，工具本體只跑一次。
        val provider = ScriptedProvider(
            listOf(
                nativeCall("renderPage", """{"page":1}"""),
                nativeCall("renderPage", """{"page":1}"""),
                nativeDone(),
                noteAnswer()
            ),
            supportsToolCalls = true
        )
        val tool = RecordingTool()
        AgentLoop(provider, listOf(tool)).run(goal())

        assertEquals(1, tool.calls.size)
        // 第三次 gather 的 prompt 帶著「已執行過」的短訊（第 1 次重複），模型才知道要換法。
        val afterRepeat = provider.requests[2].userPrompt
        assertTrue(afterRepeat.contains("已執行過"), afterRepeat)
        assertTrue(afterRepeat.contains("第 1 次重複"), afterRepeat)
        // 第 1 次重複不強制停止：模型仍拿到一次改過重來的機會。
        assertFalse(
            provider.requests.last().systemPrompt.contains("COMPOSE") &&
                provider.requests.size == 2,
            "one repeat must not stop the gather phase"
        )
    }

    @Test
    fun `a second identical repeat force-stops the gather phase`() = runTest {
        // 真模型 E2E 實測（2026-12-20 小段編輯）：模型把同一呼叫原封重送 4 次，
        // 每輪燒 30–50 秒。第 2 次重複＝陷在迴圈：強制停止收集、改以現有資料 compose。
        val provider = ScriptedProvider(
            listOf(
                nativeCall("renderPage", """{"page":1}"""),
                nativeCall("renderPage", """{"page":1}"""), // 第 1 次重複：只警告
                nativeCall("renderPage", """{"page":1}"""), // 第 2 次重複：強制停止
                noteAnswer() // 直接被當 compose（不再有 gather 輪）
            ),
            supportsToolCalls = true
        )
        val tool = RecordingTool()
        val outcome = AgentLoop(provider, listOf(tool), maxSteps = 10, maxToolCalls = 12).run(goal())

        assertEquals(1, tool.calls.size, "工具本體只執行一次")
        assertTrue(
            outcome.steps.filterIsInstance<AgentStep.Warning>()
                .any { it.message.contains("反覆送出完全相同的呼叫") },
            "應有「反覆送出」強制停止警告"
        )
        // 強制停止後不再有 gather 輪：請求數＝3 次 gather（執行／重複1／重複2）＋1 次 compose。
        assertEquals(4, provider.requests.size, "force stop must not spawn more gather turns")
        assertNull(outcome.failure, "forced stop is a recovery, not a failure")
    }

    @Test
    fun `model reasoning is surfaced as a thought step`() = runTest {
        // 使用者要求看得到模型的思考過程（2026-12-20）：provider 帶回 reasoning_content，
        // loop 丟出 Thought 步驟，逐字稿的「思考過程」卡就會顯示。
        val provider = ScriptedProvider(
            listOf(
                LlmResponse(
                    text = "",
                    toolCalls = listOf(LlmToolCall("c1", "renderPage", """{"page":1}""")),
                    reasoning = "先看第一頁在講什麼，再決定怎麼整理。"
                ),
                nativeDone(),
                noteAnswer()
            ),
            supportsToolCalls = true
        )
        val outcome = AgentLoop(provider, listOf(RecordingTool())).run(goal())

        val thoughts = outcome.steps.filterIsInstance<AgentStep.Thought>()
        assertTrue(thoughts.any { it.text.contains("先看第一頁") }, "reasoning must surface as Thought")
    }

    @Test
    fun `a non-JSON compose answer is salvaged in answer mode`() = runTest {
        // NVIDIA 小模型沒照 schema 回 JSON、重試還回空字串：資料都讀到了，
        // 第一次的非空原文要留下來直接作答，而不是整輪失敗。
        val plain = "電容的電壓不能突變，電流可以突變，所以電壓必須連續。（《電子學》 p.12）"
        val provider = ScriptedProvider(
            listOf(
                nativeCall("renderPage", """{"page":1}"""),
                nativeDone(),
                LlmResponse(text = plain),
                LlmResponse(text = "")
            ),
            supportsToolCalls = true
        )
        val outcome = AgentLoop(provider, listOf(RecordingTool()), answerMode = true)
            .run(AgentGoal(instruction = "電容電壓可以突變嗎？"))

        val answer = assertNotNull(outcome.answer)
        assertEquals(plain, answer.markdown)
        assertNull(outcome.failure)
    }

    @Test
    fun `salvage does not rescue broken JSON objects or blank answers`() = runTest {
        val provider = ScriptedProvider(
            listOf(
                stepGathered(),
                LlmResponse(text = """{"answer_md":"   ","citations":[]}"""),
                LlmResponse(text = """{"answer_md":"   ","citations":[]}""")
            )
        )
        val outcome = AgentLoop(provider, emptyList(), answerMode = true)
            .run(AgentGoal(instruction = "電容電壓可以突變嗎？"))

        assertNull(outcome.answer)
        assertNotNull(outcome.failure)
    }

    @Test
    fun `gather stops at the tool call budget and still composes`() = runTest {
        // 模型換說法重搜繞開同參數守衛時，總呼叫數上限是最後的煞車：
        // 到頂就收尾去 compose，不能燒完整個 maxSteps。
        val provider = ScriptedProvider(
            listOf(
                nativeCall("renderPage", """{"page":1}"""),
                nativeCall("renderPage", """{"page":2}"""),
                noteAnswer()
            ),
            supportsToolCalls = true
        )
        val tool = RecordingTool()
        val outcome = AgentLoop(provider, listOf(tool), maxToolCalls = 2).run(goal())

        assertEquals(2, tool.calls.size)
        assertNotNull(outcome.note)
    }

    @Test
    fun `compose retry grows the token budget`() = runTest {
        // 思考型模型額度被吃光時回空字串：重試同樣大小只會再空一次，直接加倍。
        val provider = ScriptedProvider(
            listOf(
                nativeCall("renderPage", """{"page":1}"""),
                nativeDone(),
                LlmResponse(text = "not json at all"),
                noteAnswer()
            ),
            supportsToolCalls = true
        )
        AgentLoop(provider, listOf(RecordingTool())).run(goal())

        val composes = provider.requests.filter { it.responseSchema != null }
        assertEquals(2, composes.size)
        assertEquals(8192, composes[0].maxTokens)
        assertEquals(16384, composes[1].maxTokens)
    }

    /** Basalt's way of saying "nothing more to look at". */
    private fun nativeDone(): LlmResponse = LlmResponse(text = "GATHERED")

    @Test
    fun nativeToolCallsRunTheTool() = runTest {
        val provider = ScriptedProvider(
            listOf(nativeCall("renderPage", """{"page":1}"""), nativeDone(), noteAnswer()),
            supportsToolCalls = true
        )
        val tool = RecordingTool()
        val outcome = AgentLoop(provider, listOf(tool)).run(goal())

        assertEquals(1, tool.calls.size)
        assertNotNull(outcome.note)

        // Gather requests offer tools and no schema; the compose request keeps
        // its schema (the two cannot be combined on one turn).
        val gather = provider.requests.first()
        assertTrue(gather.tools.any { it.name == "renderPage" }, "tools should be offered")
        assertNull(gather.responseSchema)
        assertNotNull(provider.requests.last().responseSchema)
        assertEquals("lesson_note", provider.requests.last().responseSchema?.name)
        // The tool's output reached the composing request.
        assertTrue(provider.requests.last().userPrompt.contains("rendered page 1"))
    }

    @Test
    fun nativeArgumentsThatAreNotJsonAreReported() = runTest {
        val provider = ScriptedProvider(
            listOf(nativeCall("renderPage", "page=1"), nativeDone(), noteAnswer()),
            supportsToolCalls = true
        )
        val tool = RecordingTool()
        val outcome = AgentLoop(provider, listOf(tool)).run(goal())

        assertEquals(0, tool.calls.size)
        assertNotNull(outcome.note)
        val failure = outcome.steps.filterIsInstance<AgentStep.ToolOutcome>().first()
        assertFalse(failure.ok)
        assertTrue(failure.summary.contains("not JSON"), failure.summary)
    }

    @Test
    fun nativeUnknownToolIsReportedAndTheRunContinues() = runTest {
        val provider = ScriptedProvider(
            listOf(nativeCall("teleport", "{}"), nativeDone(), noteAnswer()),
            supportsToolCalls = true
        )
        val outcome = AgentLoop(provider, listOf(RecordingTool())).run(goal())

        assertNotNull(outcome.note)
        val failure = outcome.steps.filterIsInstance<AgentStep.ToolOutcome>().first()
        assertFalse(failure.ok)
        assertTrue(failure.summary.contains("teleport"), failure.summary)
    }

    @Test
    fun aProviderWithoutToolCallsStillUsesTheJsonProtocol() = runTest {
        // Same script, but the provider says it cannot pass tools: the loop
        // must fall back to the action object instead of expecting tool_calls.
        val provider = ScriptedProvider(listOf(stepGathered(), noteAnswer()))
        val outcome = AgentLoop(provider, listOf(RecordingTool())).run(goal())

        assertNotNull(outcome.note)
        assertTrue(provider.requests.first().tools.isEmpty())
        assertNotNull(provider.requests.first().responseSchema)
    }

    @Test
    fun `gather prompt explains when to edit the open document`() = runTest {
        val provider = ScriptedProvider(
            listOf(
                nativeCall(
                    "propose_edit",
                    """{"edits":[{"search":"","replace":"# 電子學練習題"}]}"""
                ),
                nativeDone(),
                citedAnswer()
            ),
            supportsToolCalls = true
        )
        val proposed = mutableListOf<ProposedEdit>()
        val sink = EditProposalSink { edits ->
            proposed += edits
            null
        }
        val tool = ProposeEditTool(sink = sink)
        val outcome = AgentLoop(provider, listOf(tool), answerMode = true).run(
            AgentGoal(
                instruction = "write md give me 題目",
                documentName = "未命名",
                documentAttached = true,
                documentText = ""
            )
        )

        val system = provider.requests.first().systemPrompt
        assertTrue(system.contains("EDITING THE OPEN DOCUMENT"), system)
        assertTrue(system.contains("search \"\" and replace"), system)
        assertTrue(system.contains("do NOT call propose_edit"), "questions stay in chat: $system")
        val gather = provider.requests.first().userPrompt
        assertTrue(gather.contains("attached but empty"), gather)
        assertEquals(1, proposed.size)
        assertEquals("", proposed[0].search)
        assertEquals("# 電子學練習題", proposed[0].replace)
        assertNotNull(outcome.answer)
    }

    @Test
    fun `editing rules are absent when no write tools are offered`() = runTest {
        val provider = ScriptedProvider(listOf(stepGathered(), citedAnswer()))
        AgentLoop(provider, emptyList(), answerMode = true).run(goal())
        val system = provider.requests.first().systemPrompt
        assertFalse(system.contains("EDITING THE OPEN DOCUMENT"), system)
    }

    @Test
    fun `editing rules say to reuse content already in the conversation`() = runTest {
        val provider = ScriptedProvider(listOf(stepGathered(), citedAnswer()))
        val sink = EditProposalSink { null }
        AgentLoop(provider, listOf(ProposeEditTool(sink = sink)), answerMode = true).run(goal())
        val system = provider.requests.first().systemPrompt
        assertTrue(system.contains("already in this conversation"), system)
        assertTrue(system.contains("Do not search the project again"), system)
    }

    @Test
    fun `propose_edit accepts a bare search replace pair`() = runTest {
        // 實測（2026-12-16）：模型把 {"search":…,"replace":…} 直接送出、沒有 edits 包裝，
        // 舊版被 schema 擋下後整輪失敗（使用者只看到「請在下方確認」但沒有提案）。
        val provider = ScriptedProvider(
            listOf(
                nativeCall("propose_edit", """{"search":"舊段","replace":"新段"}"""),
                nativeDone(),
                citedAnswer()
            ),
            supportsToolCalls = true
        )
        val proposed = mutableListOf<ProposedEdit>()
        val sink = EditProposalSink { edits ->
            proposed += edits
            null
        }
        AgentLoop(provider, listOf(ProposeEditTool(sink = sink)), answerMode = true)
            .run(AgentGoal(instruction = "把這段改掉", documentAttached = true))

        assertEquals(1, proposed.size)
        assertEquals("舊段", proposed[0].search)
        assertEquals("新段", proposed[0].replace)
    }

    @Test
    fun `a rejected call can be corrected on the next turn`() = runTest {
        // 壞掉的呼叫不算「已執行」：模型換過參數就要能真的再跑一次。
        val provider = ScriptedProvider(
            listOf(
                nativeCall("propose_edit", """{"oops":true}"""),
                nativeCall("propose_edit", """{"edits":[{"search":"a","replace":"b"}]}"""),
                nativeDone(),
                citedAnswer()
            ),
            supportsToolCalls = true
        )
        val proposed = mutableListOf<ProposedEdit>()
        val sink = EditProposalSink { edits ->
            proposed += edits
            null
        }
        val outcome = AgentLoop(provider, listOf(ProposeEditTool(sink = sink)), answerMode = true)
            .run(AgentGoal(instruction = "改一下", documentAttached = true))

        assertEquals(1, proposed.size)
        val failures = outcome.steps.filterIsInstance<AgentStep.ToolOutcome>().filter { !it.ok }
        assertTrue(failures.isNotEmpty())
        assertTrue(failures.first().summary.contains("argumentHint") || failures.first().summary.contains("呼叫格式"))
        // 壞掉的呼叫不佔工具額度：只算真正執行過的那一次。
        assertEquals(1, outcome.trace?.toolCalls)
    }
}
