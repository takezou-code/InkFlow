package com.vic.inkflow.ui

import org.json.JSONArray
import org.json.JSONObject

/**
 * AI 編輯提案：一段「搜尋／取代」。
 *
 * 比對三層（[FlowEditBlocks.resolveMatch]）：exact → normalized（NFKC＋摺疊空白）→
 * fuzzy（行窗格 bigram 相似度）。每層都要求唯一才放行。
 *
 * 為什麼要有模糊：實測 8B 本地模型在 SEARCH 上幾乎必差一兩個字（自行加 `- `、
 * 「這裡」寫成「此處」），精確比對等於大部分提案作廢。改錯段的風險由
 * 逐段 diff 卡＋套用後可撤回吸收；比對端只把「明明有兩個地方都很像」擋下來。
 */
data class FlowEditBlock(
    val search: String,
    val replace: String
) {
    fun toJson(): JSONObject = JSONObject()
        .put("search", search)
        .put("replace", replace)
}

/**
 * 解析模型回覆中的 `<<<<<<< SEARCH / ======= / >>>>>>> REPLACE` 區塊。
 *
 * 容錯（不改變語意）：
 * - CRLF → LF
 * - 區塊前後多餘空行去掉（內容內部的空行保留）
 * - 標記行前後可有空白、箭頭可多於 3 個、大小寫不拘
 * - 忽略不成對的區塊（缺分隔或結尾），不讓半截內容進 diff
 */
object FlowEditBlocks {

    private val startMarker = Regex("""^\s*<{3,}\s*SEARCH\s*$""", RegexOption.IGNORE_CASE)
    private val midMarker = Regex("""^\s*={3,}\s*$""")
    private val endMarker = Regex("""^\s*>{3,}\s*REPLACE\s*$""", RegexOption.IGNORE_CASE)

    fun parse(raw: String): List<FlowEditBlock> {
        if (raw.isBlank()) return emptyList()
        val lines = raw.replace("\r\n", "\n").replace('\r', '\n').split('\n')
        val out = ArrayList<FlowEditBlock>()
        var i = 0
        while (i < lines.size) {
            if (!startMarker.matches(lines[i])) {
                i++
                continue
            }
            val searchLines = ArrayList<String>()
            var j = i + 1
            while (j < lines.size && !midMarker.matches(lines[j]) && !startMarker.matches(lines[j])) {
                searchLines += lines[j]
                j++
            }
            if (j >= lines.size || !midMarker.matches(lines[j])) {
                i++
                continue
            }
            val replaceLines = ArrayList<String>()
            var k = j + 1
            while (k < lines.size && !endMarker.matches(lines[k]) && !startMarker.matches(lines[k])) {
                replaceLines += lines[k]
                k++
            }
            if (k >= lines.size || !endMarker.matches(lines[k])) {
                i++
                continue
            }
            val search = trimBlankEdges(searchLines)
            val replace = trimBlankEdges(replaceLines)
            // 非空文件不接受空 SEARCH；空文件才允許整份新增。這裡先保留，套用端再判定。
            if (search.isNotEmpty() || replace.isNotEmpty()) {
                out += FlowEditBlock(search = search, replace = replace)
            }
            i = k + 1
        }
        return out
    }

    /** 文件裡 `search` 出現幾次（非重疊）。空字串回 0。 */
    fun findOccurrences(doc: String, search: String): Int {
        if (search.isEmpty()) return 0
        var count = 0
        var from = 0
        while (true) {
            val at = doc.indexOf(search, from)
            if (at < 0) break
            count++
            from = at + search.length
        }
        return count
    }

    // ── 三層比對（與 webui/src/core/editMatch.ts 同一套規則，兩邊各有單測釘住）──

    enum class MatchKind { MATCH, MISSING, AMBIGUOUS }
    enum class MatchTier { EXACT, NORMALIZED, FUZZY }

    data class EditMatch(val kind: MatchKind, val tier: MatchTier?, val from: Int, val to: Int)

    private const val MIN_FUZZY_CHARS = 6
    private const val MAX_FUZZY_LINES = 20
    private const val FUZZY_THRESHOLD = 0.72
    private const val FUZZY_MARGIN = 0.05
    private const val MAX_FUZZY_DOC_CHARS = 200_000

    /** 找出 `search` 在 `doc` 的唯一位置；找不到／不明確都如實回報，不猜。 */
    fun resolveMatch(doc: String, search: String): EditMatch {
        if (search.isEmpty()) return EditMatch(MatchKind.MISSING, null, 0, 0)
        val at = doc.indexOf(search)
        if (at >= 0) {
            if (doc.indexOf(search, at + search.length) >= 0) {
                return EditMatch(MatchKind.AMBIGUOUS, null, 0, 0)
            }
            return EditMatch(MatchKind.MATCH, MatchTier.EXACT, at, at + search.length)
        }
        normalizedContains(doc, search)?.let { return it }
        return fuzzyFind(doc, search)
    }

    /** NFKC＋摺疊所有空白（含換行）成單一空格；回傳壓縮文字與每個字元在原文的位移。 */
    private fun normalizedWithMap(s: String): Pair<String, IntArray> {
        val nfkc = java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFKC)
        val out = StringBuilder()
        val map = ArrayList<Int>(nfkc.length)
        var pendingSpace = true
        for (i in nfkc.indices) {
            val ch = nfkc[i]
            if (ch.isWhitespace()) {
                if (pendingSpace) continue
                out.append(' ')
                map.add(i)
                pendingSpace = true
                continue
            }
            out.append(ch)
            map.add(i)
            pendingSpace = false
        }
        while (out.isNotEmpty() && out[out.length - 1] == ' ') {
            out.deleteCharAt(out.length - 1)
            map.removeAt(map.size - 1)
        }
        return out.toString() to map.toIntArray()
    }

    private fun normalizedContains(doc: String, search: String): EditMatch? {
        val (text, map) = normalizedWithMap(doc)
        val q = normalizedWithMap(search).first
        if (q.isEmpty()) return EditMatch(MatchKind.MISSING, null, 0, 0)
        val hits = ArrayList<Int>()
        var from = 0
        while (true) {
            val at = text.indexOf(q, from)
            if (at < 0) break
            hits.add(at)
            from = at + q.length
        }
        if (hits.isEmpty()) return null
        if (hits.size > 1) return EditMatch(MatchKind.AMBIGUOUS, null, 0, 0)
        val at = hits[0]
        return EditMatch(MatchKind.MATCH, MatchTier.NORMALIZED, map[at], map[at + q.length - 1] + 1)
    }

    private data class DocLine(val text: String, val from: Int, val to: Int)

    private fun docLines(doc: String): List<DocLine> {
        val lines = ArrayList<DocLine>()
        var start = 0
        for (i in doc.indices) {
            if (doc[i] == '\n') {
                lines.add(DocLine(doc.substring(start, i), start, i))
                start = i + 1
            }
        }
        lines.add(DocLine(doc.substring(start), start, doc.length))
        return lines
    }

    private fun squash(s: String): String = normalizedWithMap(s).first

    private fun bigrams(s: String): Set<String> {
        if (s.length == 1) return setOf(s)
        val set = HashSet<String>()
        for (i in 0 until s.length - 1) set.add(s.substring(i, i + 2))
        return set
    }

    /** Dice 係數：2|A∩B| / (|A|+|B|)；兩邊都空回 0（不把「都是空行」當相似）。 */
    private fun dice(a: Set<String>, b: Set<String>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        var inter = 0
        for (g in a) if (g in b) inter++
        return 2.0 * inter / (a.size + b.size)
    }

    private fun fuzzyFind(doc: String, search: String): EditMatch {
        val qLines = search.replace("\r\n", "\n").split('\n')
            .map { it.trim() }
            .dropWhile { it.isEmpty() }
            .toMutableList()
        while (qLines.isNotEmpty() && qLines.last().isEmpty()) qLines.removeAt(qLines.size - 1)
        if (qLines.isEmpty()) return EditMatch(MatchKind.MISSING, null, 0, 0)
        if (qLines.joinToString("").length < MIN_FUZZY_CHARS) {
            return EditMatch(MatchKind.MISSING, null, 0, 0)
        }
        if (qLines.size > MAX_FUZZY_LINES) return EditMatch(MatchKind.MISSING, null, 0, 0)
        if (doc.length > MAX_FUZZY_DOC_CHARS) return EditMatch(MatchKind.MISSING, null, 0, 0)

        val lines = docLines(doc)
        val lineSets = lines.map { bigrams(squash(it.text)) }
        // 以「整段窗格的 bigram 聯集」對「整段 search」算 Dice。
        // 不能逐行平均：SEARCH 裡的空行會讓該行拿 0 分，把整體拖到門檻下。
        val qSet = bigrams(squash(qLines.joinToString("\n")))
        val l = qLines.size
        var best = -1.0
        var second = -1.0
        var bestIdx = -1
        for (i in 0..lines.size - l) {
            val windowSet = HashSet<String>()
            for (k in 0 until l) windowSet.addAll(lineSets[i + k])
            val score = dice(qSet, windowSet)
            if (score > best) {
                second = best
                best = score
                bestIdx = i
            } else if (score > second) {
                second = score
            }
        }
        if (bestIdx < 0 || best < FUZZY_THRESHOLD) return EditMatch(MatchKind.MISSING, null, 0, 0)
        if (best - second < FUZZY_MARGIN) return EditMatch(MatchKind.AMBIGUOUS, null, 0, 0)
        return EditMatch(
            MatchKind.MATCH,
            MatchTier.FUZZY,
            lines[bestIdx].from,
            lines[bestIdx + l - 1].to
        )
    }

    fun encode(blocks: List<FlowEditBlock>): String {
        val arr = JSONArray()
        blocks.forEach { arr.put(it.toJson()) }
        return arr.toString()
    }

    fun decode(json: String?): List<FlowEditBlock> {
        if (json.isNullOrBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(json)
            (0 until arr.length()).mapNotNull { i ->
                val o = arr.optJSONObject(i) ?: return@mapNotNull null
                FlowEditBlock(
                    search = o.optString("search"),
                    replace = o.optString("replace")
                )
            }
        }.getOrDefault(emptyList())
    }

    private fun trimBlankEdges(lines: List<String>): String {
        var start = 0
        var end = lines.size
        while (start < end && lines[start].isBlank()) start++
        while (end > start && lines[end - 1].isBlank()) end--
        return lines.subList(start, end).joinToString("\n")
    }
}
