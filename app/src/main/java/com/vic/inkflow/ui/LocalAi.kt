package com.vic.inkflow.ui

import android.content.SharedPreferences
import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonElement
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.FlowCollector
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.nio.charset.StandardCharsets

/**
 * 本地模型（OpenAI 相容 API）的設定與客戶端。
 *
 * 為什麼不接進 [AiProvider]：那一組是「用 WebView 開網站、靠 DOM 圈選」的驅動；
 * 本地模型是 HTTP API，沒有網頁、沒有 DOM。硬塞進 enum 會讓 PDF 編輯器也出現
 * 一格開不起來的 AI。Flow 編輯器另外給它一個原生面板（[LocalAiPanel]），
 * 回覆仍是純 Markdown，照樣走既有的預覽＋`inkAppendMarkdown` 管線。
 *
 * 預設端點是中性本機位址（LM Studio 預設埠）；實際伺服器位址由設定頁填，
 * 也可改成 `http://區網IP:1234/v1` 或自己的 HTTPS 入口。
 */

const val KEY_LOCAL_AI_BASE_URL = "local_ai_base_url"
const val KEY_LOCAL_AI_MODEL = "local_ai_model"
const val KEY_LOCAL_AI_API_KEY = "local_ai_api_key"
const val KEY_LOCAL_AI_EFFORT = "local_ai_effort"

/** 中性預設端點（LM Studio 本機預設）；不是任何人的私有主機位址。 */
const val DEFAULT_LOCAL_AI_BASE_URL = "http://localhost:1234/v1"

/**
 * 預設模型：Basalt 引擎的 Qwen4-35B-A3B（MoE，NVFP4）。
 * 實測（同一份文件、同樣任務，prompt-lab 紀錄）：縮短／新增／刪除／對話改寫／
 * 對話問答 6/6 PASS，SEARCH 幾乎逐字，單趟 2.7～5.9 秒；比 LM Studio 的
 * qwen3.5-9b 與 lfm2.5-8b 都穩。舊預設值在 [LocalAiConfig.read] 會被視為
 * 「從沒選過模型」，自動升級成這裡的預設。
 */
const val DEFAULT_LOCAL_AI_MODEL = "Qwen4-35B-A3B"

/**
 * 預設思考強度＝關。
 * 實測 qwen3.5-9b（LM Studio）在 effort=low 下，一個「這份文件在講什麼」就思考
 * 33 秒並把 1600 tokens 吃滿、正文零字。Basalt 引擎自己管 thinking budget，
 * 這個參數它會忽略；留著對其他引擎（LM Studio）仍有意義。要思考可到設定打開。
 */
const val DEFAULT_LOCAL_AI_EFFORT = "none"

/** 舊版預設模型：讀到這些值代表使用者沒有自己選過，跟著新預設升級。 */
val LEGACY_DEFAULT_LOCAL_AI_MODELS: Set<String> = setOf(
    "lfm2.5-8b-a1b",
    "qwen/qwen3.5-9b"
)

/** NVIDIA NIM 雲端端點（OpenAI 相容、Bearer `nvapi-` key）：與本地 Basalt 走同一條客戶端，設定存自己一格。 */
const val KEY_NVIDIA_API_KEY = "nvidia_api_key"
const val KEY_NVIDIA_MODEL = "nvidia_model"
const val KEY_NVIDIA_EFFORT = "nvidia_reasoning_effort"
const val NVIDIA_BASE_URL = "https://integrate.api.nvidia.com/v1"

/** NVIDIA 站預設模型：支援 function calling 與結構化輸出（agent 讀筆記 compose 階段需要後者）。 */
/**
 * NVIDIA 站預設模型：支援 function calling 與結構化輸出（agent 讀筆記 compose 階段需要後者）。
 *
 * 2026-12-20：舊預設 `meta/llama-3.3-70b-instruct` 被 NVIDIA 下架（HTTP 410 Gone，
 * 官方 EOL 2026-08-26）——真模型 E2E 首跑就抓到。換成實測可用的
 * `qwen/qwen4-35b-a3b`（平板上 agent／聊天都在用）。
 */
const val DEFAULT_NVIDIA_MODEL = "qwen/qwen4-35b-a3b"

/** 舊版 NVIDIA 預設模型：讀到這些值代表使用者沒有自己選過，跟著新預設升級。 */
val LEGACY_DEFAULT_NVIDIA_MODELS: Set<String> = setOf(
    "meta/llama-3.3-70b-instruct"
)

/** 思考強度：速度與品質的取捨（LM Studio 會轉給模型的 reasoning_effort）。 */
val LOCAL_AI_EFFORT_OPTIONS: List<Pair<String, String>> = listOf(
    "none" to "關閉思考",
    "low" to "快速",
    "medium" to "標準"
)

/**
 * Flow 文件寫作助理的系統提示。
 *
 * 刻意短：實測 8B 本地模型（lfm2.5-8b）規則一多就開始互相打架——
 * 長清單換來的是空輸出、忘記格式、或把 SEARCH 改寫成自己的話。
 * 對笨模型，少而具體（只留「繁中＋Markdown＋SEARCH/REPLACE 要逐字」）比多而嚴謹有效。
 * 提示詞變更請用 `webui` 外的 prompt-lab 對真模型重跑再上。
 */
const val LOCAL_AI_SYSTEM_PROMPT = """你是 InkFlow 文件助理，用繁體中文回答；內容要能直接貼進 Markdown，數學用 LaTeX。
要修改文件時，輸出取代區塊（可多個）：
<<<<<<< SEARCH
逐字複製文件裡的一段（一個字都不能改、只出現一次）
=======
新的繁體中文內容
>>>>>>> REPLACE
文件目前是空的時，SEARCH 留空、REPLACE 放整份內容。
不要解釋格式、不要重貼整份文件；只是問問題或要你列出內容時直接回答，不要放區塊，也不要客套話。"""

/**
 * 對話模式自動附上文件的長度上限。
 * 全文超過就只附前後段並標示省略——不假裝讀過全文，也不要為了塞全文把模型 context 撐爆。
 */
internal const val AUTO_DOC_MAX_CHARS = 48_000
internal const val AUTO_DOC_HEAD = 24_000
internal const val AUTO_DOC_TAIL = 8_000

/** 送給模型的歷史則數上限（配合對話摘要，只看最近幾輪）。 */
internal const val CHAT_HISTORY_KEEP = 12

/**
 * Agent 看「目前文件」的上限：比單輪聊天（48,000）小很多，因為同一輪還要塞
 * 概覽＋檢索到的筆記段落，Basalt 的 32k context 撐不住兩個長文件。
 * 超過就附前後段並標示省略字數（不假裝讀過全文）。
 */
internal const val AGENT_DOC_MAX_CHARS = 12_000
internal const val AGENT_DOC_HEAD = 9_000
internal const val AGENT_DOC_TAIL = 3_000

/** Agent 帶進去的對話歷史上限（字元；追問靠它，不能無限長）。 */
internal const val AGENT_HISTORY_MAX_CHARS = 12_000
internal const val AGENT_HISTORY_MSG_CAP = 800

/**
 * 上一則助理回覆的上限：比一般訊息大很多。
 *
 * 實測（2026-12-16）：使用者說「整理到文件中」，而上一則回覆有 15 題 Markdown。
 * 舊上限把它截成 800 字，模型看不到完整內容，只好重新搜 5 輪講義（64k prompt tokens）
 * 最後還沒寫成。追問要「把它寫進文件」時，內容必須是完整的。
 */
internal const val AGENT_HISTORY_LAST_ANSWER_CAP = 8_000

/** 給 agent 的文件本體：上限內原樣，超過附前後段並標示省略。 */
internal fun agentDocExcerpt(doc: String): String {
    if (doc.isBlank()) return ""
    if (doc.length <= AGENT_DOC_MAX_CHARS) return doc
    val omitted = doc.length - AGENT_DOC_HEAD - AGENT_DOC_TAIL
    return doc.take(AGENT_DOC_HEAD) +
        "\n\n…（中間省略 $omitted 字；要讀這段就用 read_current_document 指定 offset）…\n\n" +
        doc.takeLast(AGENT_DOC_TAIL)
}

/**
 * 把最近幾輪對話排成一行一則的文字（舊→新），超過 [cap] 時從最舊的開始丟。
 *
 * agent 每輪是獨立的請求，沒有這個它看不到「那第三點呢」指的是什麼。
 */
internal fun agentHistoryText(
    items: List<LocalChatMessage>,
    cap: Int = AGENT_HISTORY_MAX_CHARS
): String {
    val usable = recentChatHistory(
        items.filter { it.error == null && it.content.isNotBlank() && (it.kind == "chat" || it.kind == "edit") }
    )
    if (usable.isEmpty()) return ""
    // 最後一則助理回覆給大字數：使用者接著說「把它寫進文件」時，模型要拿到原文。
    val lastAnswerIndex = usable.indexOfLast { it.role == "assistant" }
    val kept = ArrayDeque<String>()
    var used = 0
    for (index in usable.indices.reversed()) {
        val message = usable[index]
        val role = if (message.role == "user") "使用者" else "助理"
        val messageCap = if (index == lastAnswerIndex) AGENT_HISTORY_LAST_ANSWER_CAP else AGENT_HISTORY_MSG_CAP
        val body = message.content.trim().let {
            if (it.length <= messageCap) it else it.take(messageCap) + "…"
        }
        val line = "$role：$body"
        if (used + line.length > cap && kept.isNotEmpty()) break
        kept.addFirst(line)
        used += line.length + 1
    }
    return kept.joinToString("\n")
}

/** agent 草擬的新文件（面板顯示確認卡用）。 */
internal data class NewDocDraft(val title: String, val markdown: String)

/**
 * 解析 `kind = "newdoc"` 訊息裡的新文件草稿；壞掉或空白回 null（卡不顯示，不留半截）。
 *
 * 用 Gson 而不是 org.json：JVM 單測把 org.json 設成空殼（isReturnDefaultValues），
 * 解析器在測試裡會一律回 null，等於這條路沒辦法被釘住（同 FlowAiImport 的教訓）。
 */
internal fun parseNewDocDraft(payloadJson: String?): NewDocDraft? = runCatching {
    val obj = com.google.gson.JsonParser.parseString(payloadJson).asJsonObject
    val title = obj.get("title")?.asString.orEmpty().trim()
    val markdown = obj.get("markdown")?.asString.orEmpty()
    if (title.isBlank() || markdown.isBlank()) null else NewDocDraft(title, markdown)
}.getOrNull()

/** 新文件卡的內容預覽：前幾行，太長截斷（完整內容在建立後才進編輯器）。 */
internal fun newDocPreview(markdown: String, maxChars: Int = 240): String {
    val flat = markdown.trim()
    if (flat.length <= maxChars) return flat
    val cut = flat.take(maxChars)
    return cut.substringBeforeLast('\n', cut).trimEnd() + "…"
}

/** 自動讀文件：上限內全文；超過附前後段並標示省略。回 null 代表沒有可附的內容。 */
internal fun buildAutoDocContext(doc: String): String? {
    if (doc.isBlank()) return null
    if (doc.length <= AUTO_DOC_MAX_CHARS) return "目前文件內容：\n$doc"
    val omitted = doc.length - AUTO_DOC_HEAD - AUTO_DOC_TAIL
    return "目前文件內容（文件很長，中間省略 $omitted 字）：\n" +
        doc.take(AUTO_DOC_HEAD) + "\n\n…（中間省略）…\n\n" + doc.takeLast(AUTO_DOC_TAIL)
}

/**
 * 只送最近 [keep] 則歷史，且第一則必須是 user——
 * 從中間切會把「問題」和它的回答拆開，模型會看到沒有前因的答案。
 */
internal fun recentChatHistory(
    items: List<LocalChatMessage>,
    keep: Int = CHAT_HISTORY_KEEP
): List<LocalChatMessage> {
    if (items.size <= keep) return items
    var start = items.size - keep
    while (start > 0 && items[start].role != "user") start--
    return items.drop(start)
}

/** 「編輯文件」模式的系統提示：只回搜尋／取代區塊，讓原生端逐段 diff。 */
const val LOCAL_AI_EDIT_SYSTEM_PROMPT = """你是文件編輯器。用繁體中文，只輸出取代區塊，不要解釋：
<<<<<<< SEARCH
逐字複製文件裡的一段（一個字都不能改；帶上下文讓它只出現一次）
=======
新的內容（數學用 LaTeX；留空代表刪除）
>>>>>>> REPLACE
要新增內容時，SEARCH 放相鄰原文，REPLACE 保留原文再接新內容。可輸出多個區塊。"""

/** 壓縮器的系統提示：只輸出濃縮後的重點，不重演對話。 */
const val LOCAL_AI_COMPACT_SYSTEM_PROMPT = """你是對話整理器。把給你的舊對話濃縮成重點條列（繁體中文，500 字以內）。
必須保留：使用者的偏好與決定、已經改過文件的內容、未完成的事項、關鍵名詞與結論。
不要客套話，不要逐字重演對話，不要虛構沒有的內容。"""

/** 觸發壓縮的門檻：可整理訊息 ≥ 12 則，或總字數 ≥ 8000。 */
internal const val COMPACT_MIN_MESSAGES = 12
internal const val COMPACT_MIN_CHARS = 8_000
/** 壓縮後保留的最近訊息則數（送模型的歷史另受 CHAT_HISTORY_KEEP 上限保護）。 */
internal const val COMPACT_KEEP_RECENT = 8
/** 壓縮素材的單則上限與總量上限（控制摘要請求的 token，不是逐字稿的）。 */
internal const val COMPACT_MSG_CAP = 1_500
internal const val COMPACT_INPUT_CAP = 12_000

/** 壓縮計畫：`toSummarize` 是要被吃掉的舊訊息（`messages` 的子集，用 id 對齊移除）。 */
internal data class CompactionPlan(val toSummarize: List<LocalChatMessage>)

/**
 * 計算要不要壓縮、壓縮哪些。
 *
 * 只考慮「可整理」的訊息：chat/edit、已完成、沒有 error——失敗的半成品不值得進摘要，
 * 但它們會留在逐字稿裡（DB 的 trimTo(200) 負責最終上限）。
 * 切點必須落在 user 訊息上：把「問題」跟它的回答拆開，摘要會失去因果。
 */
internal fun compactionPlan(
    items: List<LocalChatMessage>,
    keep: Int = COMPACT_KEEP_RECENT,
    minMessages: Int = COMPACT_MIN_MESSAGES,
    minChars: Int = COMPACT_MIN_CHARS
): CompactionPlan? {
    val usable = items.filter {
        it.error == null && it.content.isNotBlank() && (it.kind == "chat" || it.kind == "edit")
    }
    // 門檻是「或」：訊息太多（則數）或太長（字數）任一達標就整理。
    if (usable.size < minMessages && usable.sumOf { it.content.length } < minChars) return null
    var cut = usable.size - keep
    if (cut <= 0) return null
    while (cut > 0 && usable[cut].role != "user") cut--
    if (cut <= 0) return null
    return CompactionPlan(usable.take(cut))
}

/** 壓縮請求的輸入：舊摘要（若有）＋ 被移除的訊息（最新的放最後、最舊的先截斷）。 */
internal fun buildCompactPrompt(
    prevSummary: String?,
    removed: List<LocalChatMessage>
): String = buildString {
    if (!prevSummary.isNullOrBlank()) {
        appendLine("【前一次的摘要（先併入，再讀新訊息）】")
        appendLine(prevSummary)
        appendLine()
    }
    appendLine("【將被整理的舊對話】")
    // 總量上限：超出時從最舊的開始丟——越新的訊息對「接下來要聊什麼」越重要。
    val lines = removed.map { m ->
        val who = if (m.role == "user") "user" else "assistant"
        val body = if (m.content.length > COMPACT_MSG_CAP) {
            m.content.take(COMPACT_MSG_CAP) + "…（截斷）"
        } else {
            m.content
        }
        "$who: $body"
    }
    var used = 0
    val kept = ArrayDeque<String>()
    for (line in lines.reversed()) {
        if (used + line.length > COMPACT_INPUT_CAP && kept.isNotEmpty()) break
        kept.addFirst(line)
        used += line.length
    }
    kept.forEach { appendLine(it) }
}

/** 一位使用者的本地模型設定。 */
data class LocalAiConfig(
    val baseUrl: String,
    val model: String,
    val apiKey: String = "",
    val reasoningEffort: String = DEFAULT_LOCAL_AI_EFFORT
) {
    val ready: Boolean get() = baseUrl.isNotBlank() && model.isNotBlank()

    companion object {
        fun read(prefs: SharedPreferences): LocalAiConfig {
            val base = prefs.getString(KEY_LOCAL_AI_BASE_URL, DEFAULT_LOCAL_AI_BASE_URL)
                ?: DEFAULT_LOCAL_AI_BASE_URL
            val model = prefs.getString(KEY_LOCAL_AI_MODEL, DEFAULT_LOCAL_AI_MODEL)
                ?.takeUnless { it in LEGACY_DEFAULT_LOCAL_AI_MODELS } ?: DEFAULT_LOCAL_AI_MODEL
            val key = prefs.getAiSecret(KEY_LOCAL_AI_API_KEY)
            val effort = prefs.getString(KEY_LOCAL_AI_EFFORT, DEFAULT_LOCAL_AI_EFFORT)
                ?: DEFAULT_LOCAL_AI_EFFORT
            return LocalAiConfig(
                baseUrl = normalizeLocalAiBaseUrl(base).orEmpty(),
                model = model.trim(),
                apiKey = key.trim(),
                reasoningEffort = effort
            )
        }
    }
}

/** NVIDIA 站可選的思考強度；預設不送（相容性最穩，沿用舊行為）。 */
val NVIDIA_REASONING_EFFORT_OPTIONS: List<Pair<String, String>> = listOf(
    "" to "不送（預設）",
    "low" to "low",
    "medium" to "medium",
    "high" to "high"
)

fun readNvidiaReasoningEffort(prefs: SharedPreferences): String =
    prefs.getString(KEY_NVIDIA_EFFORT, "")?.takeIf { v -> NVIDIA_REASONING_EFFORT_OPTIONS.any { it.first == v } } ?: ""

/**
 * NVIDIA 站的設定：endpoint 固定。
 *
 * `reasoning_effort` 預設不送（空白）以維持相容性：部分後端對不認得的參數會 400。
 * 使用者在設定頁選了才送（見 [KEY_NVIDIA_EFFORT]）。
 */
fun nvidiaLocalAiConfig(prefs: SharedPreferences): LocalAiConfig = LocalAiConfig(
    baseUrl = NVIDIA_BASE_URL,
    model = prefs.getString(KEY_NVIDIA_MODEL, DEFAULT_NVIDIA_MODEL)
        ?.takeUnless { it.trim() in LEGACY_DEFAULT_NVIDIA_MODELS }
        ?.trim()
        ?: DEFAULT_NVIDIA_MODEL,
    apiKey = prefs.getAiSecret(KEY_NVIDIA_API_KEY).trim(),
    reasoningEffort = readNvidiaReasoningEffort(prefs)
)

/** 抽屜循環裡 NVIDIA 這一站存不存在：以 key 為準（模型有預設值，填了 key 就有這一站）。 */
fun nvidiaStationConfigured(prefs: SharedPreferences): Boolean =
    prefs.getAiSecret(KEY_NVIDIA_API_KEY).isNotBlank()

/** 講義概覽快篩（ProjectOverviewGenerator）走哪一站：設定頁可選 NVIDIA／本地。 */
const val KEY_OVERVIEW_STATION = "overview_station"
const val OVERVIEW_STATION_NVIDIA = "nvidia"
const val OVERVIEW_STATION_LOCAL = "local"

/** 概覽快篩用的一個可行 HTTP 站台（網頁 AI 是 WebView DOM 驅動，不能跑背景批次）。 */
data class OverviewStation(
    val id: String,
    val label: String,
    val config: LocalAiConfig
)

const val OVERVIEW_STATION_ID_NVIDIA = "nvidia"
const val OVERVIEW_STATION_ID_LOCAL = "local"

/**
 * 概覽快篩實際用 NVIDIA 嗎：設定選 NVIDIA（或未設定，預設 NVIDIA）**且** key 已填。
 *
 * 這是同步的偏好判斷（相容舊呼叫端）；實際生成走 [probeOverviewStation] 自動探測，
 * 選了但連不上會改試另一站。
 */
fun overviewUsesNvidia(prefs: SharedPreferences): Boolean =
    prefs.getString(KEY_OVERVIEW_STATION, OVERVIEW_STATION_NVIDIA) != OVERVIEW_STATION_LOCAL &&
        nvidiaStationConfigured(prefs)

/** 概覽快篩的偏好設定（同步、不探測）；實際生成用 [probeOverviewStation]。 */
fun overviewStationConfig(prefs: SharedPreferences): LocalAiConfig =
    if (overviewUsesNvidia(prefs)) nvidiaLocalAiConfig(prefs) else LocalAiConfig.read(prefs)

/**
 * 目前「理論上可行」的 HTTP 站台，依設定偏好排序：
 * - 預設（NVIDIA）：NVIDIA（有填並有 key）→ 本地；
 * - 設定選本地：本地 → NVIDIA（有填並有 key）。
 * 只列 ready 的站台；網頁 AI 不在候選內。
 */
fun overviewStationCandidates(prefs: SharedPreferences): List<OverviewStation> {
    val local = LocalAiConfig.read(prefs)
    val nvidia = nvidiaLocalAiConfig(prefs)
    val localStation = OverviewStation(
        id = OVERVIEW_STATION_ID_LOCAL,
        label = "本地模型",
        config = local
    ).takeIf { local.ready }
    val nvidiaStation = OverviewStation(
        id = OVERVIEW_STATION_ID_NVIDIA,
        label = "NVIDIA",
        config = nvidia
    ).takeIf { nvidiaStationConfigured(prefs) && nvidia.ready }
    val preferLocal =
        prefs.getString(KEY_OVERVIEW_STATION, OVERVIEW_STATION_NVIDIA) == OVERVIEW_STATION_LOCAL
    return if (preferLocal) {
        listOfNotNull(localStation, nvidiaStation)
    } else {
        listOfNotNull(nvidiaStation, localStation)
    }
}

/** 自動探測結果：station＝可用的第一站（null＝全部不可用）；failures＝各站不可用原因。 */
data class OverviewStationProbe(
    val station: OverviewStation?,
    val failures: List<String>
)

/**
 * 探測目前真正可用的概覽供應商：依 [overviewStationCandidates] 順序呼叫 `/models`；
 * 連得上且模型清單含目前模型（或清單空＝伺服器不列）就選它，其餘記下原因試下一站。
 * 全部不可用回 station=null，讓 UI 顯示兩站各自失敗原因。
 */
suspend fun probeOverviewStation(prefs: SharedPreferences): OverviewStationProbe {
    val candidates = overviewStationCandidates(prefs)
    if (candidates.isEmpty()) {
        return OverviewStationProbe(
            station = null,
            failures = listOf("尚未設定 NVIDIA key，本地模型位址／模型也不完整")
        )
    }
    val failures = ArrayList<String>()
    for (station in candidates) {
        val result = LocalAiClient.listModels(station.config)
        val models = result.getOrNull()
        if (models == null) {
            val reason = result.exceptionOrNull()?.message?.takeIf { it.isNotBlank() } ?: "無法連線"
            failures += "${station.label}：$reason"
            continue
        }
        if (models.isNotEmpty() && station.config.model !in models) {
            failures += "${station.label}：找不到模型 ${station.config.model}"
            continue
        }
        return OverviewStationProbe(station, failures)
    }
    return OverviewStationProbe(station = null, failures = failures)
}

/**
 * 網頁 AI 沒有「系統訊息」這一層，格式說明必須直接塞進 prompt。
 * 文件不截斷（與本地一致）；過長時模型可能失敗，UI 另行提示。
 */
fun buildWebEditPrompt(doc: String, instruction: String): String =
    LOCAL_AI_EDIT_SYSTEM_PROMPT + "\n\n" + buildEditPrompt(doc, instruction)

/** 對話中的一則訊息；串流時 content 會逐步長大。 */
data class LocalChatMessage(
    val role: String,
    val content: String = "",
    val reasoning: String = "",
    val streaming: Boolean = false,
    val error: String? = null,
    val id: Long = System.nanoTime(),
    /** Room 主鍵（0＝尚未落庫；串流中的助理訊息在完成後才寫入）。 */
    val dbId: Long = 0,
    /** `chat` 或 `edit`。 */
    val kind: String = "chat",
    /** 編輯提案的原始搜尋／取代 JSON（kind=edit 時才有）。 */
    val editsJson: String? = null,
    val applied: Boolean = false,
    /** agent run 的過程紀錄 JSON（M6b；`agentTraceLine()` 讀成一行小字）。 */
    val agentTrace: String? = null,
    /**
     * 這則訊息（尤其編輯提案）是哪份文件時期產生的。
     * null＝畫面上尚未落庫的進行中訊息，視為目前文件；v44 共享專案對話靠它擋跨文件預覽／套用。
     */
    val ownerDocId: String? = null
)

data class LocalAiMessage(val role: String, val content: String)

/**
 * Project（資料夾）上下文注入結果：overview + 來源清單 + 本次搜尋到的 chunks。
 * text 併入同一則 system；citations 是實際命中的「來源 p.頁」清單，附在回答尾巴。
 */
data class ProjectBlock(
    val text: String = "",
    val citations: List<String> = emptyList(),
    val sourceCount: Int = 0,
    /** v44：同專案（最上層資料夾含子孫）其他非空 alive Flow 筆記數（唯讀參考）。 */
    val documentCount: Int = 0
)

sealed interface LocalAiEvent {
    /** 模型「思考」片段；只拿來顯示進度，不會寫進文件。 */
    data class Reasoning(val text: String) : LocalAiEvent

    /** 正式回覆片段。 */
    data class Delta(val text: String) : LocalAiEvent

    /** 串流結束，附上完整（已正規化 LaTeX 分隔符）的 Markdown。 */
    data class Done(val full: String) : LocalAiEvent

    data class Failed(val message: String) : LocalAiEvent
}

/**
 * 把使用者輸入的位址整理成「OpenAI 相容 API 的根」：
 * - 沒寫 scheme 就補 https
 * - 去掉尾端斜線
 * - 若貼了完整 endpoint（/chat/completions、/models）就退回根
 * - 沒有 /v1 就補上（LM Studio、Ollama 的預設路徑）
 */
fun normalizeLocalAiBaseUrl(raw: String?): String? {
    var s = raw?.trim().orEmpty()
    if (s.isEmpty()) return null
    if (!s.startsWith("http://", ignoreCase = true) &&
        !s.startsWith("https://", ignoreCase = true)
    ) {
        s = "https://$s"
    }
    s = s.trimEnd('/')
    s = s.removeSuffix("/chat/completions").removeSuffix("/models").trimEnd('/')
    if (!s.contains("/v1")) s = "$s/v1"
    return s.takeIf { it.length > "https://".length }
}

/**
 * Qwen 系模型常把行內數學寫成 `\(…\)`、區塊寫成 `\[…\]`；
 * webui 的 KaTeX 只認 `$…$`／`$$…$$`。在寫入前統一，避免顯示成一堆反斜線。
 */
fun normalizeLatexDelimiters(text: String): String {
    if (text.isEmpty()) return text
    val dollar = "\$"
    var out = text.replace(
        Regex("""\\\[(.+?)\\\]""", RegexOption.DOT_MATCHES_ALL)
    ) { dollar + dollar + it.groupValues[1] + dollar + dollar }
    out = out.replace(
        Regex("""\\\((.+?)\\\)""", RegexOption.DOT_MATCHES_ALL)
    ) { dollar + it.groupValues[1] + dollar }
    return out
}

/**
 * OpenAI 相容 API 的最小客戶端。
 *
 * 只用 `HttpURLConnection`（Android 內建）＋Gson（專案已有），不新增依賴。
 * 串流走 SSE；伺服器若無視 `stream` 直接回一整包 JSON，也能解析。
 * 所有 suspend 函式自帶 `withContext(IO)`（資料層紀律）。
 */
object LocalAiClient {
    private const val TAG = "LocalAi"
    private const val CONNECT_TIMEOUT_MS = 8_000
    private const val READ_TIMEOUT_MS = 300_000
    private val gson = Gson()

    /** 列出伺服器上的模型；連線測試也走這支。DNS／5xx 這類暫時性錯誤會短暫重試再放棄。 */
    suspend fun listModels(config: LocalAiConfig): Result<List<String>> =
        withContext(Dispatchers.IO) {
            if (config.baseUrl.isBlank()) {
                return@withContext Result.failure(IllegalStateException("尚未設定伺服器位址"))
            }
            var lastError: Throwable? = null
            for (attempt in 1..TRANSIENT_ATTEMPTS) {
                try {
                    val conn = open(config, "/models", "GET")
                    try {
                        val code = conn.responseCode
                        val text = readAll(if (code in 200..299) conn.inputStream else conn.errorStream)
                        if (code !in 200..299) {
                            val message = httpErrorMessage(code, errorSuffix(text))
                            if (isRetryableStatus(code) && attempt < TRANSIENT_ATTEMPTS) {
                                lastError = IllegalStateException(message)
                                android.util.Log.w(TAG, "listModels http $code, retry $attempt")
                                delay(transientRetryDelayMs(attempt))
                                continue
                            }
                            return@withContext Result.failure(IllegalStateException(message))
                        }
                        val data = runCatching {
                            JsonParser.parseString(text).asJsonObject.getAsJsonArray("data")
                        }.getOrNull()
                            ?: return@withContext Result.failure(
                                IllegalStateException("回應缺少 data（不是 OpenAI 相容端點？）")
                            )
                        val models = data.mapNotNull { el ->
                            runCatching { el.asJsonObject.get("id")?.asString }.getOrNull()
                        }.filter { it.isNotBlank() && !it.contains("embed", ignoreCase = true) }
                        android.util.Log.i(TAG, "models=${models.size} base=${config.baseUrl}")
                        return@withContext Result.success(models)
                    } finally {
                        runCatching { conn.disconnect() }
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    lastError = t
                    if (isRetryableThrowable(t) && attempt < TRANSIENT_ATTEMPTS) {
                        android.util.Log.w(TAG, "listModels transient failure: ${friendlyError(t)}, retry $attempt")
                        delay(transientRetryDelayMs(attempt))
                        continue
                    }
                    return@withContext Result.failure(t)
                }
            }
            Result.failure(lastError ?: IllegalStateException("連線失敗"))
        }

    /** 暫時性錯誤的短重試次數（DNS 抖一下、閘道 502 不用讓整輪失敗）。 */
    private const val TRANSIENT_ATTEMPTS = 3

    private fun transientRetryDelayMs(attempt: Int): Long = attempt * 1_000L

    internal fun isRetryableStatus(code: Int): Boolean = code == 429 || code in 500..599

    /** 拒絕連線＝伺服器沒開，重試只是白等；DNS／逾時／IO 中斷值得再試。 */
    internal fun isRetryableThrowable(t: Throwable): Boolean = when (t) {
        is java.net.ConnectException -> false
        is java.net.UnknownHostException -> true
        is java.net.SocketTimeoutException -> true
        is java.io.IOException -> true
        else -> false
    }

    /** 串流對話。呼叫端負責在協程裡 collect；取消時會中斷 HTTP。 */
    fun chat(
        config: LocalAiConfig,
        messages: List<LocalAiMessage>,
        temperature: Double = 0.2,
        maxTokens: Int = 1600
    ): Flow<LocalAiEvent> = flow {
        if (!config.ready) {
            emit(LocalAiEvent.Failed("尚未設定本地模型（位址或模型為空）"))
            return@flow
        }
        android.util.Log.i(
            TAG,
            "chat model=${config.model} effort=${config.reasoningEffort} msgs=${messages.size} base=${config.baseUrl}"
        )
        // 暫時性錯誤（DNS 抖一下、502、逾時）在還沒吐任何內容前重試；已開始串流就不重試避免重複。
        var lastFailure: String? = null
        for (attempt in 1..TRANSIENT_ATTEMPTS) {
            var opened: HttpURLConnection? = null
            var produced = false
            try {
                val conn = open(config, "/chat/completions", "POST")
                opened = conn
                val job = currentCoroutineContext()[Job]
                job?.invokeOnCompletion { runCatching { conn.disconnect() } }

                conn.doOutput = true
                conn.setRequestProperty("Accept", "text/event-stream")
                val body = buildBody(config, messages, temperature, maxTokens)
                conn.outputStream.use { it.write(body.toByteArray(StandardCharsets.UTF_8)) }

                val code = conn.responseCode
                if (code !in 200..299) {
                    val detail = errorSuffix(readAll(conn.errorStream))
                    android.util.Log.w(TAG, "http $code$detail")
                    val message = httpErrorMessage(code, detail)
                    if (isRetryableStatus(code) && attempt < TRANSIENT_ATTEMPTS) {
                        lastFailure = message
                        delay(transientRetryDelayMs(attempt))
                        continue
                    }
                    emit(LocalAiEvent.Failed(message))
                    return@flow
                }

                if (conn.contentType.orEmpty().contains("text/event-stream", ignoreCase = true)) {
                    readSse(conn) { produced = true }
                } else {
                    readWhole(conn) { produced = true }
                }
                return@flow
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (!currentCoroutineContext().isActive) {
                    throw CancellationException("local ai request cancelled").apply { initCause(t) }
                }
                val message = friendlyError(t)
                if (!produced && isRetryableThrowable(t) && attempt < TRANSIENT_ATTEMPTS) {
                    lastFailure = message
                    android.util.Log.w(TAG, "chat transient failure: $message, retry $attempt")
                    delay(transientRetryDelayMs(attempt))
                    continue
                }
                android.util.Log.w(TAG, "chat failed: $message", t)
                emit(LocalAiEvent.Failed(message))
                return@flow
            } finally {
                runCatching { opened?.disconnect() }
            }
        }
        emit(LocalAiEvent.Failed(lastFailure ?: "連線失敗"))
    }.flowOn(Dispatchers.IO)

    private suspend fun FlowCollector<LocalAiEvent>.readSse(
        conn: HttpURLConnection,
        onProduced: () -> Unit
    ) {
        val full = StringBuilder()
        conn.inputStream.bufferedReader(StandardCharsets.UTF_8).use { reader ->
            while (currentCoroutineContext().isActive) {
                val line = reader.readLine() ?: break
                if (!line.startsWith("data:")) continue
                val payload = line.substring(5).trim()
                if (payload.isEmpty() || payload == "[DONE]") continue
                val obj = runCatching { JsonParser.parseString(payload).asJsonObject }.getOrNull()
                    ?: continue
                val delta = runCatching {
                    obj.getAsJsonArray("choices")?.firstOrNull()?.asJsonObject
                        ?.getAsJsonObject("delta")
                }.getOrNull() ?: continue

                delta.get("reasoning_content").asStringOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let { onProduced(); emit(LocalAiEvent.Reasoning(it)) }
                delta.get("content").asStringOrNull()
                    ?.takeIf { it.isNotEmpty() }
                    ?.let {
                        onProduced()
                        full.append(it)
                        emit(LocalAiEvent.Delta(it))
                    }
            }
        }
        val text = normalizeLatexDelimiters(full.toString()).trim()
        android.util.Log.i(TAG, "done chars=${text.length}")
        emit(LocalAiEvent.Done(text))
    }
    private suspend fun FlowCollector<LocalAiEvent>.readWhole(
        conn: HttpURLConnection,
        onProduced: () -> Unit
    ) {
        val text = readAll(conn.inputStream)
        val obj = runCatching { JsonParser.parseString(text).asJsonObject }.getOrNull()
        val message = runCatching {
            obj?.getAsJsonArray("choices")?.firstOrNull()?.asJsonObject
                ?.getAsJsonObject("message")
        }.getOrNull()
        if (message == null) {
            emit(LocalAiEvent.Failed("無法解析伺服器回應"))
            return
        }
        message.get("reasoning_content").asStringOrNull()
            ?.takeIf { it.isNotEmpty() }
            ?.let { onProduced(); emit(LocalAiEvent.Reasoning(it)) }
        val content = message.get("content").asStringOrNull().orEmpty()
        if (content.isNotEmpty()) {
            onProduced()
            emit(LocalAiEvent.Delta(content))
        }
        val normalized = normalizeLatexDelimiters(content).trim()
        android.util.Log.i(TAG, "done(non-stream) chars=${normalized.length}")
        emit(LocalAiEvent.Done(normalized))
    }

    /** 開連線：timeout 與 Authorization 都在這裡，串流與 agent provider 共用同一條規則。 */
    internal fun open(config: LocalAiConfig, path: String, method: String): HttpURLConnection {
        val conn = URL(config.baseUrl.trimEnd('/') + path).openConnection() as HttpURLConnection
        conn.requestMethod = method
        conn.connectTimeout = CONNECT_TIMEOUT_MS
        conn.readTimeout = READ_TIMEOUT_MS
        conn.doInput = true
        conn.setRequestProperty("Content-Type", "application/json; charset=utf-8")
        if (config.apiKey.isNotBlank()) {
            conn.setRequestProperty("Authorization", "Bearer ${config.apiKey}")
        }
        return conn
    }

    private fun buildBody(
        config: LocalAiConfig,
        messages: List<LocalAiMessage>,
        temperature: Double,
        maxTokens: Int
    ): String {
        val root = JsonObject()
        root.addProperty("model", config.model)
        root.addProperty("stream", true)
        root.addProperty("temperature", temperature)
        root.addProperty("max_tokens", maxTokens)
        if (config.reasoningEffort.isNotBlank()) {
            root.addProperty("reasoning_effort", config.reasoningEffort)
        }
        val arr = JsonArray()
        messages.forEach { m ->
            val o = JsonObject()
            o.addProperty("role", m.role)
            o.addProperty("content", m.content)
            arr.add(o)
        }
        root.add("messages", arr)
        return gson.toJson(root)
    }

    internal fun readAll(stream: InputStream?): String =
        stream?.bufferedReader(StandardCharsets.UTF_8)?.use { it.readText() }.orEmpty()

    internal fun errorSuffix(text: String): String {
        if (text.isBlank()) return ""
        val msg = runCatching {
            JsonParser.parseString(text).asJsonObject
                .getAsJsonObject("error")?.get("message")?.asString
        }.getOrNull() ?: text.take(300)
        return "：${msg.take(300)}"
    }

    /**
     * HTTP 狀態碼給人話。410/404＝模型端點上這顆模型已下架（實測 NVIDIA 把
     * `meta/llama-3.3-70b-instruct` 410 Gone，官方 EOL 2026-08-26）——只回狀態碼
     * 使用者不知道要做什麼；講清楚「去設定頁換模型」。
     */
    internal fun httpErrorMessage(code: Int, detail: String): String =
        if (code == 410 || code == 404) {
            "這個模型已在伺服器端下架（HTTP $code）。請到設定頁（NVIDIA 或本地模型）的模型清單換一顆可用模型。$detail"
        } else {
            "伺服器回應 HTTP $code$detail"
        }

    internal fun friendlyError(t: Throwable): String = when (t) {
        is java.net.UnknownHostException -> "找不到伺服器：${t.message.orEmpty()}"
        is java.net.ConnectException -> "連線被拒絕：平板連得到這個位址嗎？"
        is java.net.SocketTimeoutException -> "連線逾時：模型可能正在載入，稍後再試"
        else -> t.message ?: t.javaClass.simpleName
    }
}

private fun JsonElement?.asStringOrNull(): String? =
    this?.takeIf { it.isJsonPrimitive }?.asString
