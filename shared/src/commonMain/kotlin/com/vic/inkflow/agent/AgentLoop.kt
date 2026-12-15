package com.vic.inkflow.agent

import com.vic.inkflow.data.LessonNote
import com.vic.inkflow.json.Json
import com.vic.inkflow.json.JsonValue
import com.vic.inkflow.json.asArray
import com.vic.inkflow.json.asObject
import com.vic.inkflow.json.asString
import com.vic.inkflow.schema.SchemaNode
import com.vic.inkflow.schema.SchemaProp
import com.vic.inkflow.schema.toJsonSchemaDocument
import com.vic.inkflow.schema.validate

/** What the user asked the agent to do. */
data class AgentGoal(
    /** The instruction, in the user's words. */
    val instruction: String,
    /** Optional hint about what is being worked on (a page, a selection). */
    val pageHint: String = "",
    /** The document being edited, when the agent works on a whole document. */
    val documentUri: String = "",
    /** Title of the document currently open in the editor. */
    val documentName: String = "",
    /**
     * Text of the document currently open, already excerpted by the caller
     * (a long document is cut with the omission marked, never silently
     * shortened). Empty when the user turned the document attachment off.
     */
    val documentText: String = "",
    /**
     * Recent conversation, oldest first, one turn per line
     * (`使用者：…` / `助理：…`). The agent keeps no state of its own, so a
     * follow-up question only makes sense if the earlier turns travel with it.
     */
    val history: String = ""
)

/**
 * The result of a run.
 *
 * @property note the produced note (note mode), or `null` when the run failed or ran in edit mode.
 * @property editPlan the produced edit plan (edit mode), or `null` when the run failed or ran in note mode.
 * @property steps everything that happened, in order.
 * @property rawAnswer the last raw text the model returned — kept so a failure
 *   can be shown to the user instead of a bare "it did not work".
 * @property failure why there is no output, in words the user can act on.
 */
data class AgentOutcome(
    val note: LessonNote? = null,
    val editPlan: EditPlan? = null,
    val steps: List<AgentStep>,
    val rawAnswer: String? = null,
    val failure: String? = null,
    /** The answer for a question about the project (answer mode), or `null`. */
    val answer: AgentAnswer? = null
)

/**
 * An answer to a question about a project, with its citations.
 *
 * @property markdown the answer text (Markdown).
 * @property citations human citations the model picked, e.g. `《電子學》 p.12`.
 *   They are kept as written: the app shows them, and a wrong citation is
 *   visible to the user rather than silently dropped.
 */
data class AgentAnswer(
    val markdown: String,
    val citations: List<String> = emptyList()
)

/**
 * The agent loop: goal in, note or edit plan out.
 *
 * The shape of it is dictated by what a *local* model can be relied on to do.
 * A cloud model can be handed a tool-calling protocol and will usually follow
 * it; a 7B model on a laptop will produce malformed tool calls, ignore a
 * schema, or answer in prose when asked for JSON. Two consequences run through
 * this class:
 *
 *  1. **Every answer is schema-constrained and validated.** The engine is
 *     asked to constrain generation, and the answer is checked anyway
 *     ([askStructured]). A rejected answer is retried once with the reason
 *     attached, because "your JSON had no `kind` field" is a message a model
 *     can act on.
 *  2. **Gather and compose are separate requests.** The model first looks
 *     around with tools, then writes the output in one constrained answer. A
 *     single long agentic request is where small models fall apart; two
 *     short ones is where they do fine.
 *
 * When [composeSchema] / [composeDecode] are supplied, the compose phase
 * produces an [EditPlan] instead of a [LessonNote]. When [answerMode] is set
 * (and no compose schema), it produces a cited [AgentAnswer] instead — the
 * shape used for questions about a project's imported lectures.
 *
 * Everything here is pure Kotlin with no platform dependency, so the tablet,
 * the desktop and (later) iOS run the same loop.
 */
class AgentLoop(
    private val provider: AgentProvider,
    private val tools: List<AgentTool>,
    /** How many tool-calling steps the gather phase may take. */
    private val maxSteps: Int = 6,
    /** How many times a malformed answer is retried before giving up. */
    private val maxSchemaRetries: Int = 1,
    /** When non-null, the compose phase uses this schema instead of [LessonNote.schema]. */
    private val composeSchema: SchemaNode? = null,
    /** Decodes the compose answer into a value placed in [AgentOutcome.editPlan]. */
    private val composeDecode: ((JsonValue) -> Any?)? = null,
    /**
     * When true (and no [composeSchema] is set), the compose phase produces a
     * [AgentAnswer] — a cited answer to a question about the project — instead
     * of a study note.
     */
    private val answerMode: Boolean = false
) {

    /**
     * Runs the loop.
     *
     * @param onStep called for every step, as it happens — the UI renders the
     *   run as it goes rather than after it ends.
     */
    suspend fun run(goal: AgentGoal, onStep: (AgentStep) -> Unit = {}): AgentOutcome {
        val steps = mutableListOf<AgentStep>()
        val observations = mutableListOf<String>()
        val images = mutableListOf<LlmImage>()
        var rawAnswer: String? = null

        fun emit(step: AgentStep) {
            steps += step
            onStep(step)
        }

        // ── Phase 1: gather ────────────────────────────────────────────────
        //
        // Two ways to ask "what next?": native tool calling when the provider
        // supports it, otherwise the JSON action object. Basalt supports the
        // former (verified 2026-12-13), which is what keeps the gather prompt
        // from asking a 35B model to imitate a tool call in JSON.
        val nativeTools = provider.supportsToolCalls && tools.isNotEmpty()
        val toolSpecs = if (nativeTools) {
            tools.map { LlmToolSpec(it.name, it.description, it.inputSchema.toJsonSchemaDocument()) }
        } else {
            emptyList()
        }
        var usedSteps = 0
        var gathered = false
        var providerFailure: String? = null
        while (usedSteps < maxSteps && !gathered) {
            usedSteps++
            if (nativeTools) {
                val response = provider.complete(
                    LlmRequest(
                        systemPrompt = gatherNativeSystemPrompt(),
                        userPrompt = gatherUserPrompt(goal, observations),
                        images = images.toList(),
                        tools = toolSpecs
                    )
                )
                if (response.error != null) {
                    emit(AgentStep.Warning(response.error.message))
                    providerFailure = response.error.message
                    break
                }
                if (response.text.isNotBlank()) rawAnswer = response.text
                if (response.toolCalls.isEmpty()) {
                    // No tool asked for: the model considers itself done.
                    gathered = true
                    continue
                }
                for (call in response.toolCalls) {
                    val input = Json.parse(call.argumentsJson) ?: JsonValue.Null
                    runToolStep(call.name, input, call.argumentsJson, observations, images) { emit(it) }
                }
                continue
            }

            val request = LlmRequest(
                systemPrompt = gatherSystemPrompt(),
                userPrompt = gatherUserPrompt(goal, observations),
                images = images.toList(),
                responseSchema = LlmSchema("agent_step", stepSchema.toJsonSchemaDocument())
            )
            val answer = askStructured(request, stepSchema)
            if (answer.raw != null) rawAnswer = answer.raw
            if (answer.error != null) {
                emit(AgentStep.Warning(answer.error))
                providerFailure = answer.error
                break
            }
            val json = answer.value ?: break

            json.asObject?.get("thought")?.asString
                ?.takeIf { it.isNotBlank() }
                ?.let { emit(AgentStep.Thought(it)) }

            val action = json.asObject?.get("action")?.asString
            if (action != "call_tool") {
                // "gathered", or something the schema let through.
                gathered = true
                continue
            }

            val toolName = json.asObject?.get("tool")?.asString.orEmpty()
            val input = json.asObject?.get("input") ?: JsonValue.Obj(emptyMap())
            runToolStep(toolName, input, null, observations, images) { emit(it) }
        }

        // A provider that failed in the gather phase will fail in the compose
        // phase too — the server is not running, or the model cannot do what
        // was asked. Asking again would only spend another request and bury
        // the real reason under a second, vaguer error.
        if (providerFailure != null) {
            return AgentOutcome(null, null, steps, rawAnswer, providerFailure)
        }

        // ── Phase 2: compose ──────────────────────────────────────────────
        val editMode = composeSchema != null && composeDecode != null
        val answering = !editMode && answerMode
        val composeSchemaNode = when {
            editMode -> composeSchema!!
            answering -> answerSchema
            else -> LessonNote.schema
        }
        val composeSystemPromptStr = when {
            editMode -> composeEditSystemPrompt()
            answering -> composeAnswerSystemPrompt()
            else -> composeSystemPrompt()
        }
        val composeUserPromptStr = when {
            editMode -> composeEditUserPrompt(goal, observations)
            answering -> composeAnswerUserPrompt(goal, observations)
            else -> composeUserPrompt(goal, observations)
        }
        val decodeFn: (JsonValue) -> Any? = when {
            editMode -> { value: JsonValue -> composeDecode!!(value) }
            answering -> { value: JsonValue -> decodeAnswer(value) }
            else -> { value: JsonValue -> LessonNote.decode(value) }
        }

        val composeRequest = LlmRequest(
            systemPrompt = composeSystemPromptStr,
            userPrompt = composeUserPromptStr,
            images = images.toList(),
            responseSchema = LlmSchema(
                when {
                    editMode -> "edit_plan"
                    answering -> "agent_answer"
                    else -> "lesson_note"
                },
                composeSchemaNode.toJsonSchemaDocument()
            )
        )
        val answer = askStructured(composeRequest, composeSchemaNode)
        if (answer.raw != null) rawAnswer = answer.raw
        if (answer.error != null) {
            emit(AgentStep.Warning(answer.error))
            return AgentOutcome(null, null, steps, rawAnswer, answer.error)
        }

        val parsed = answer.value ?: return AgentOutcome(null, null, steps, rawAnswer, "the model returned no JSON value")
        val composed = decodeFn(parsed)
        if (composed == null) {
            val failure = when {
                editMode -> "the model did not return a usable edit plan"
                answering -> "the model did not return a usable answer"
                else -> "the model did not return a usable note"
            }
            emit(AgentStep.Warning(failure))
            return AgentOutcome(null, null, steps, rawAnswer, failure)
        }

        if (editMode) {
            return AgentOutcome(null, composed as EditPlan, steps, rawAnswer, null)
        }
        if (answering) {
            val answerValue = composed as AgentAnswer
            emit(AgentStep.AnswerProduced(answerValue))
            return AgentOutcome(null, null, steps, rawAnswer, null, answerValue)
        }
        val note = composed as LessonNote
        emit(AgentStep.NoteProduced(note))
        return AgentOutcome(note, null, steps, rawAnswer, null)
    }

    /**
     * Asks the model for an answer that fits [schema], retrying once with the
     * reason attached when it does not.
     */
    private suspend fun askStructured(
        request: LlmRequest,
        schema: SchemaNode
    ): StructuredAnswer {
        var attempt = 0
        var current = request
        var problem = "the answer was not valid JSON"

        while (true) {
            val response = provider.complete(current)
            val error = response.error
            if (error != null) {
                return StructuredAnswer(value = null, error = error.message, raw = null)
            }

            val text = response.text.trim()
            val parsed = Json.parse(text)
            if (parsed == null) {
                problem = "the answer was not valid JSON"
            } else {
                val problems = schema.validate(parsed)
                if (problems.isEmpty()) {
                    return StructuredAnswer(value = parsed, error = null, raw = text)
                }
                problem = problems.joinToString("; ")
            }

            attempt++
            if (attempt > maxSchemaRetries) {
                return StructuredAnswer(
                    value = null,
                    error = "the model did not answer in the expected shape ($problem)",
                    raw = text
                )
            }
            current = request.copy(
                userPrompt = request.userPrompt +
                    "\n\nYour previous answer was rejected: $problem.\n" +
                    "Answer again with one JSON object and nothing else."
            )
        }
    }

    private fun gatherSystemPrompt(): String {
        val toolList = if (tools.isEmpty()) {
            "- (no tools are available)"
        } else {
            tools.joinToString("\n") { tool ->
                val schema = tool.inputSchema.toJsonSchemaDocument()
                "- ${tool.name}: ${tool.description}\n  input schema: $schema"
            }
        }
        return buildString {
            appendLine("You are a study-note assistant working inside a note-taking app.")
            appendLine("This is the GATHER phase: look at the material with your tools and decide what to look at next.")
            appendLine()
            appendLine("Available tools:")
            appendLine(toolList)
            appendLine()
            appendLine("Answer with exactly one JSON object, no prose, no markdown:")
            appendLine("""{"thought": "<why>", "action": "call_tool" | "gathered", "tool": "<tool name>", "input": {<arguments>}}""")
            appendLine()
            appendLine("Rules:")
            appendLine("- Call at most one tool per answer.")
            appendLine("- Use \"action\": \"gathered\" once you have seen enough material to write the note.")
            appendLine("- If a tool returns an error, read the message and try something else.")
        }
    }

    /**
     * Runs one tool call, whichever protocol asked for it.
     *
     * @param rawArguments the model's arguments as text, when they could not be
     *   parsed; the error quotes them so the model can see what it sent.
     */
    private suspend fun runToolStep(
        toolName: String,
        input: JsonValue,
        rawArguments: String?,
        observations: MutableList<String>,
        images: MutableList<LlmImage>,
        emit: (AgentStep) -> Unit
    ) {
        val tool = tools.firstOrNull { it.name == toolName }
        if (tool == null) {
            val message = "unknown tool \"$toolName\""
            emit(AgentStep.ToolOutcome(toolName, ok = false, summary = message))
            observations += message
            return
        }

        emit(AgentStep.ToolCall(toolName, input))

        if (input is JsonValue.Null && rawArguments != null) {
            val message =
                "invalid input for $toolName: arguments were not JSON (${rawArguments.take(120)})"
            emit(AgentStep.ToolOutcome(toolName, ok = false, summary = message))
            observations += message
            return
        }

        val problems = tool.inputSchema.validate(input)
        if (problems.isNotEmpty()) {
            val message = "invalid input for $toolName: ${problems.joinToString("; ")}"
            emit(AgentStep.ToolOutcome(toolName, ok = false, summary = message))
            observations += message
            return
        }

        val result = tool.run(input)
        emit(AgentStep.ToolOutcome(toolName, result.ok, result.summary))
        observations += "${toolName}: ${result.summary}"
        result.data?.let { observations += "${toolName} data: ${Json.write(it)}" }
        images += result.images
    }

    /**
     * Gather prompt for providers with native tool calling.
     *
     * Deliberately does not describe a JSON action shape: asking for one
     * alongside a `tools` array is how a model ends up writing the call as
     * prose instead of calling it.
     */
    private fun gatherNativeSystemPrompt(): String = buildString {
        appendLine("You are a study-note assistant working inside a note-taking app.")
        appendLine("This is the GATHER phase: use your tools to look at the material before anything is written.")
        appendLine()
        appendLine("Rules:")
        appendLine("- Call at most one tool per turn.")
        appendLine("- When you have seen enough, answer with the single word GATHERED and call no tool.")
        appendLine("- If a tool returns an error, read the message and try something else.")
        appendLine("- Do not answer the task yet; the answer is written in the next phase.")
    }

    private fun gatherUserPrompt(goal: AgentGoal, observations: List<String>): String = buildString {
        appendLine("Task: ${goal.instruction}")
        if (goal.documentName.isNotBlank()) appendLine("Current document: ${goal.documentName}")
        if (goal.pageHint.isNotBlank()) appendLine("Material: ${goal.pageHint}")
        if (goal.history.isNotBlank()) {
            appendLine()
            appendLine("Earlier in this conversation:")
            appendLine(goal.history)
        }
        if (goal.documentText.isNotBlank()) {
            appendLine()
            appendLine("Current document text (quote from this when the task changes the document):")
            appendLine(goal.documentText)
        }
        if (observations.isEmpty()) {
            appendLine("You have not looked at anything yet.")
        } else {
            appendLine()
            appendLine("What you have seen so far:")
            observations.forEach { appendLine("- $it") }
        }
    }

    private fun composeSystemPrompt(): String = buildString {
        appendLine("You are a study-note assistant. This is the COMPOSE phase: write the note.")
        appendLine()
        appendLine("Answer with exactly one JSON object, no prose, no markdown:")
        appendLine("""{"title": "<short title>", "blocks": [ ...blocks... ]}""")
        appendLine()
        appendLine("Every block has the same shape:")
        appendLine("""{"kind": "heading" | "paragraph" | "bullet" | "example" | "flashcard" | "quiz", "text": "<main text>", "detail": "<optional second half>", "options": ["<option>"], "answerIndex": 0}""")
        appendLine()
        appendLine("Rules:")
        appendLine("- \"detail\" is the example's answer or the flashcard's back.")
        appendLine("- \"options\" and \"answerIndex\" are for a quiz block only; answerIndex is 0-based.")
        appendLine("- Write in the language of the material. Keep each block short enough to read on a page.")
        appendLine("- Use headings to organise, bullets to summarise, one example to demonstrate, flashcards to drill, and a quiz to test.")
    }

    private fun composeUserPrompt(goal: AgentGoal, observations: List<String>): String = buildString {
        appendLine("Task: ${goal.instruction}")
        if (goal.pageHint.isNotBlank()) appendLine("Material: ${goal.pageHint}")
        appendLine()
        if (observations.isEmpty()) {
            appendLine("You were not able to look at any material. Write the note from the task alone, and do not invent specifics.")
        } else {
            appendLine("Material you gathered:")
            observations.forEach { appendLine("- $it") }
        }
    }

    /** System prompt for edit mode: the agent proposes document-level edits. */
    private fun composeEditSystemPrompt(): String = buildString {
        appendLine("You are a document editor working inside a note-taking app.")
        appendLine("This is the COMPOSE phase: propose edits to the document based on what you have gathered.")
        appendLine()
        appendLine("Answer with exactly one JSON object, no prose, no markdown:")
        appendLine("""{"ops": [ ...operations... ]}""")
        appendLine()
        appendLine("Every operation has the same shape:")
        appendLine("""{"op": "upsert_text" | "delete_text" | "upsert_stroke" | "delete_stroke", ...fields...}""")
        appendLine()
        appendLine("For upsert_text: op, pageIndex (0-based), text, modelX, modelY, fontSize (default 16), " +
            "colorArgb (default black), boxWidth, alignment (0=left,1=centre,2=right), id (optional, to replace).")
        appendLine("For delete_text: op, id (required).")
        appendLine("For upsert_stroke / delete_stroke: not yet implemented — do not emit.")
        appendLine()
        appendLine("Rules:")
        appendLine("- Each op targets one object by id (delete) or creates/replaces one object (upsert).")
        appendLine("- baseVersion / baseNonce are optional optimistic-locking tokens; omit if unknown.")
        appendLine("- Write in the language of the material.")
        appendLine("- Only emit ops you are confident about; better fewer correct ops than many wrong ones.")
    }

    /** User prompt for edit mode: describes the task and gathered material. */
    private fun composeEditUserPrompt(goal: AgentGoal, observations: List<String>): String = buildString {
        appendLine("Task: ${goal.instruction}")
        if (goal.documentUri.isNotBlank()) appendLine("Document: ${goal.documentUri}")
        if (goal.pageHint.isNotBlank()) appendLine("Material: ${goal.pageHint}")
        appendLine()
        if (observations.isEmpty()) {
            appendLine("You have not looked at anything yet. Propose edits from the task alone, and do not invent specifics.")
        } else {
            appendLine("Material you gathered:")
            observations.forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("Propose the edit operations as JSON.")
    }

    /** System prompt for answer mode: answer the question from gathered material, with citations. */
    private fun composeAnswerSystemPrompt(): String = buildString {
        appendLine("You are a study assistant answering a question about a project's imported lectures.")
        appendLine("This is the COMPOSE phase: answer the question using only the material you gathered.")
        appendLine()
        appendLine("Answer with exactly one JSON object, no prose, no markdown:")
        appendLine("""{"answer_md": "<the answer, in Markdown>", "citations": ["《title》 p.3"]}""")
        appendLine()
        appendLine("Rules:")
        appendLine("- Answer in the language of the material.")
        appendLine("- Every factual claim needs a citation copied from the passage headers (the 《》 p. part).")
        appendLine("- Never cite a source or page you did not see.")
        appendLine("- The user's current document is supplied with the question; when they say \"this document\", that is what they mean.")
        appendLine("- Do not repeat the whole document back; short quotations only.")
        appendLine("- If the gathered material does not contain the answer, say so plainly and say what to search for.")
        appendLine("- Keep it short enough to read on a tablet.")
    }

    /** User prompt for answer mode. */
    private fun composeAnswerUserPrompt(goal: AgentGoal, observations: List<String>): String = buildString {
        appendLine("Question: ${goal.instruction}")
        if (goal.documentName.isNotBlank()) appendLine("Current document: ${goal.documentName}")
        if (goal.pageHint.isNotBlank()) appendLine("Context: ${goal.pageHint}")
        if (goal.history.isNotBlank()) {
            appendLine()
            appendLine("Earlier in this conversation (for follow-ups):")
            appendLine(goal.history)
        }
        if (goal.documentText.isNotBlank()) {
            appendLine()
            appendLine("Current document text:")
            appendLine(goal.documentText)
        }
        appendLine()
        if (observations.isEmpty()) {
            appendLine("You did not look at any material. Say that you need the lecture notes, and do not invent an answer.")
        } else {
            appendLine("Material you gathered:")
            observations.forEach { appendLine("- $it") }
        }
        appendLine()
        appendLine("Answer the question with citations.")
    }

    /** Reads an answer-mode compose result; `null` when it is not usable. */
    private fun decodeAnswer(value: JsonValue): AgentAnswer? {
        val fields = value.asObject ?: return null
        val markdown = fields["answer_md"]?.asString?.trim().orEmpty()
        if (markdown.isEmpty()) return null
        val citations = fields["citations"]?.asArray
            ?.mapNotNull { it.asString?.trim()?.takeIf(String::isNotEmpty) }
            ?.distinct()
            ?: emptyList()
        return AgentAnswer(markdown, citations)
    }

    private data class StructuredAnswer(
        val value: JsonValue?,
        val error: String?,
        val raw: String?
    )

    private companion object {
        /**
         * The shape of a gather-phase answer.
         *
         * `input` is free-form here: the tool's own schema is checked against
         * the input before the tool runs, and the tool's schema is in the
         * prompt. Making the step schema list every tool's input shape would
         * need `oneOf`, which the local engines translate badly.
         */
        val stepSchema: SchemaNode = SchemaNode.Obj(
            listOf(
                SchemaProp(
                    name = "thought",
                    schema = SchemaNode.Str(),
                    description = "Why this is the next step."
                ),
                SchemaProp(
                    name = "action",
                    schema = SchemaNode.Str(listOf("call_tool", "gathered")),
                    description = "Call a tool, or stop gathering."
                ),
                SchemaProp(
                    name = "tool",
                    schema = SchemaNode.Str(),
                    description = "The tool to call, when action is call_tool.",
                    required = false
                ),
                SchemaProp(
                    name = "input",
                    schema = SchemaNode.Any,
                    description = "The tool's arguments, when action is call_tool.",
                    required = false
                )
            )
        )

        /**
         * The shape of an answer-mode compose answer.
         *
         * `citations` is free-form text on purpose: the tool summaries already
         * produce the one shape the app displays (`《title》 p.N`), and asking a
         * small model to reconstruct a structured citation from ids invites
         * invented ids. A citation that names a source the run never read is a
         * visible mistake, which is better than a silently wrong link.
         */
        val answerSchema: SchemaNode = SchemaNode.Obj(
            listOf(
                SchemaProp(
                    name = "answer_md",
                    schema = SchemaNode.Str(),
                    description = "The answer, in Markdown."
                ),
                SchemaProp(
                    name = "citations",
                    schema = SchemaNode.Arr(SchemaNode.Str()),
                    description = "Cited passages, e.g. 《title》 p.3. Only cite what was read.",
                    required = false
                )
            )
        )
    }
}
