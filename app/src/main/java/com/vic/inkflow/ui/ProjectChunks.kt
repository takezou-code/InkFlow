package com.vic.inkflow.ui

import java.text.Normalizer

/**
 * Project 講義的切塊與搜尋（純邏輯，無 Android 依賴，單測直接覆蓋）。
 *
 * 搜尋為什麼不用 FTS5：SQLite FTS5 對中文的分詞不可靠（unicode61 把連續漢字
 * 切成無意義 token、trigram 在短查詢上召回不穩）。講義量級（單 project 幾十萬字）
 * 在記憶體裡做 bigram BM25 評分綽綽有餘，而且中文查詢天然友好。
 * 資料量若漲到百萬字級再評估 FTS5/向量——介面（ProjectSearch.search）不變。
 */

/** 一頁抽出的文字（1-based 頁碼；MD/TXT 整份算一頁）。 */
data class PageText(val page: Int, val text: String)

/** 切塊結果（還沒落庫；落庫時補 sourceId/folderId）。 */
data class ChunkDraft(
    val pageStart: Int,
    val pageEnd: Int,
    val heading: String?,
    val text: String
)

object ProjectChunks {
    const val TARGET_CHARS = 1_000
    const val OVERLAP_MAX_CHARS = 300

    /**
     * 以段落為界累積成塊。設計：
     * - 不跨頁切斷句子所在頁的引用（塊的 pageStart/pageEnd 永遠是實際來源頁）。
     * - 重疊用「上一塊最後一段」實現（段落邊界重疊，不做字元硬切）。
     * - Markdown 標題（# 開頭）更新目前章節，成為後續塊的 heading。
     */
    fun chunk(pages: List<PageText>, targetChars: Int = TARGET_CHARS): List<ChunkDraft> {
        val out = ArrayList<ChunkDraft>()
        var heading: String? = null
        val buf = StringBuilder()
        var bufStart = 0
        var bufEnd = 0
        var lastPara: String? = null

        fun flush() {
            val text = buf.toString().trim()
            if (text.isNotEmpty()) {
                out += ChunkDraft(bufStart, bufEnd, heading, text)
            }
            buf.clear()
        }

        for (page in pages) {
            // PDF 抽出的文字常常整頁沒有空行：長段落再依行、句、字元切細。
            val paras = page.text.split(Regex("\\n\\s*\\n"))
                .flatMap { splitLongParagraph(it, targetChars) }
            for (raw in paras) {
                val para = raw.trim()
                if (para.isEmpty()) continue
                val headingMatch = Regex("^#{1,6}\\s+(.+)$").matchEntire(para)
                if (headingMatch != null) {
                    heading = headingMatch.groupValues[1].trim()
                    continue
                }
                if (buf.isEmpty()) bufStart = page.page
                if (buf.isNotEmpty() && buf.length + para.length + 2 > targetChars) {
                    flush()
                    // 重疊：上一塊最後一段（不太長時）當下一塊的開頭。
                    val prev = lastPara
                    if (prev != null && prev.length <= OVERLAP_MAX_CHARS) {
                        buf.append(prev).append("\n\n")
                        bufStart = page.page
                    }
                }
                if (buf.isNotEmpty()) buf.append("\n\n")
                buf.append(para)
                bufEnd = page.page
                lastPara = para
            }
            // 換頁強制收尾：引用頁碼才準確（講義也常一頁一節）。
            if (buf.isNotEmpty()) flush()
        }
        flush()
        return out
    }

    /** Flow 筆記是純 Markdown：整份當一頁，沿用同一套段落／標題切塊（頁碼欄位不使用）。 */
    fun chunkMarkdown(markdown: String, targetChars: Int = TARGET_CHARS): List<ChunkDraft> =
        chunk(listOf(PageText(1, markdown)), targetChars)

    /** 超長段落切細：先依行累積，單行還是太長就在句號附近硬切（最後保底純字元切）。 */
    private fun splitLongParagraph(text: String, targetChars: Int): List<String> {
        if (text.length <= targetChars) return listOf(text)
        val out = ArrayList<String>()
        val buf = StringBuilder()
        fun flushBuf() {
            if (buf.isNotEmpty()) {
                out += buf.toString().trim()
                buf.clear()
            }
        }
        for (rawLine in text.split('\n')) {
            val line = rawLine.trim()
            if (line.isEmpty()) continue
            if (line.length > targetChars) {
                flushBuf()
                var start = 0
                while (start < line.length) {
                    var end = minOf(line.length, start + targetChars)
                    if (end < line.length) {
                        // 往前找最近的句界，找不到再硬切。
                        var cut = -1
                        for (k in end downTo start + targetChars / 2) {
                            if (line[k - 1] in "。！？.!?") {
                                cut = k
                                break
                            }
                        }
                        if (cut > start) end = cut
                    }
                    out += line.substring(start, end).trim()
                    start = end
                }
                continue
            }
            if (buf.isNotEmpty() && buf.length + line.length + 1 > targetChars) flushBuf()
            if (buf.isNotEmpty()) buf.append('\n')
            buf.append(line)
        }
        flushBuf()
        return out
    }
}

object ProjectSearch {

    data class Hit(val chunkIndex: Int, val score: Double)

    private fun isCjk(c: Char): Boolean =
        c.code in 0x4E00..0x9FFF || c.code in 0x3400..0x4DBF || c.code in 0xF900..0xFAFF

    private fun isWordChar(c: Char): Boolean = c.isLetterOrDigit() && !isCjk(c)

    /** NFKC + 小寫；查詢特徵：英數詞（≥2 字）與 CJK 連續段的二元組。 */
    fun features(text: String): List<String> {
        val norm = Normalizer.normalize(text, Normalizer.Form.NFKC).lowercase()
        val out = ArrayList<String>()
        var i = 0
        while (i < norm.length) {
            val c = norm[i]
            when {
                isCjk(c) -> {
                    var j = i
                    while (j < norm.length && isCjk(norm[j])) j++
                    if (j - i == 1) {
                        out += norm.substring(i, j)
                    } else {
                        for (k in i until j - 1) out += norm.substring(k, k + 2)
                    }
                    i = j
                }
                isWordChar(c) -> {
                    var j = i
                    while (j < norm.length && isWordChar(norm[j])) j++
                    if (j - i >= 2) out += norm.substring(i, j)
                    i = j
                }
                else -> i++
            }
        }
        return out
    }

    /**
     * BM25-lite：idf 用語料頻率，tf 飽和，長度正規化。
     * docs 與 query 同 tokenizer；回 chunkIndex（相對 docs 的 index）+ score。
     */
    fun search(query: String, docs: List<String>, topK: Int = 8): List<Hit> {
        val qFeatures = features(query).distinct()
        if (qFeatures.isEmpty() || docs.isEmpty()) return emptyList()

        val docFeatures = docs.map { features(it) }
        val avgLen = docFeatures.sumOf { it.size }.toDouble() / docs.size
        val df = HashMap<String, Int>()
        for (f in qFeatures) {
            var c = 0
            for (d in docFeatures) if (f in d) c++
            df[f] = c
        }

        val n = docs.size.toDouble()
        val k1 = 1.2
        val b = 0.75
        val hits = ArrayList<Hit>()
        docFeatures.forEachIndexed { idx, feats ->
            if (feats.isEmpty()) return@forEachIndexed
            val counts = feats.groupingBy { it }.eachCount()
            val lenNorm = 1 - b + b * (feats.size / avgLen.coerceAtLeast(1.0))
            var score = 0.0
            for (f in qFeatures) {
                val tf = counts[f] ?: continue
                val d = df[f] ?: continue
                val idf = kotlin.math.ln(1 + (n - d + 0.5) / (d + 0.5))
                score += idf * (tf * (k1 + 1)) / (tf + k1 * lenNorm)
            }
            if (score > 0.0) hits += Hit(idx, score)
        }
        return hits.sortedByDescending { it.score }.take(topK)
    }
}
