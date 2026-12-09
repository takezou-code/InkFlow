package com.vic.inkflow.flowshell

/**
 * MathML → LaTeX（Android AiMathmlTex 的 Windows 對等，簡化版）。
 * AI 回覆常同時含 `<math>` 與 KaTeX annotation；優先取 annotation，
 * 否則用一組遞迴規則轉常見 MathML 元素。轉不出來就原樣保留，绝不吞掉內容。
 */
object MathMlToTex {
    fun convert(input: String): String {
        var out = input
        // 有 TeX annotation 直接用（Qwen / MathJax 常見）。
        val annotation = Regex("""<annotation[^>]*encoding=["']application/x-tex["'][^>]*>(.*?)</annotation>""", RegexOption.DOT_MATCHES_ALL)
        out = annotation.replace(out) { match -> texEscapeAnnotation(match.groupValues[1]) }
        // `<math …>` 標籤拿掉，保留其內容。
        out = out.replace(Regex("""</?math[^>]*>"""), "")
        // 常見元素 → TeX。
        out = out.replace(Regex("""<msqrt>(.*?)</msqrt>""", RegexOption.DOT_MATCHES_ALL)) { "\\sqrt{${it.groupValues[1]}}" }
        out = out.replace(Regex("""<mfrac>(.*?)</mfrac>""", RegexOption.DOT_MATCHES_ALL)) {
            // mfrac 通常有兩個直接子元素，取出前兩個 cell。
            val inner = it.groupValues[1]
            val cells = Regex("""<(mi|mn|mo|mrow)[^>]*>(.*?)</\1>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(inner).map { m -> m.groupValues[2] }.toList()
            if (cells.size >= 2) "\\frac{${cells[0]}}{${cells[1]}}" else "\\frac{$inner}{}"
        }
        out = out.replace(Regex("""<msup>(.*?)</msup>""", RegexOption.DOT_MATCHES_ALL)) {
            val cells = Regex("""<(mi|mn|mo|mrow)[^>]*>(.*?)</\1>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(it.groupValues[1]).map { m -> m.groupValues[2] }.toList()
            if (cells.size >= 2) "${cells[0]}^{${cells[1]}}" else it.groupValues[1]
        }
        out = out.replace(Regex("""<msub>(.*?)</msub>""", RegexOption.DOT_MATCHES_ALL)) {
            val cells = Regex("""<(mi|mn|mo|mrow)[^>]*>(.*?)</\1>""", RegexOption.DOT_MATCHES_ALL)
                .findAll(it.groupValues[1]).map { m -> m.groupValues[2] }.toList()
            if (cells.size >= 2) "${cells[0]}_{${cells[1]}}" else it.groupValues[1]
        }
        out = out.replace(Regex("""<mi>(.*?)</mi>""", RegexOption.DOT_MATCHES_ALL), "$1")
        out = out.replace(Regex("""<mn>(.*?)</mn>""", RegexOption.DOT_MATCHES_ALL), "$1")
        out = out.replace(Regex("""<mo>(.*?)</mo>""", RegexOption.DOT_MATCHES_ALL), "$1")
        out = out.replace(Regex("""</?(mrow|mstyle|semantics)[^>]*>"""), "")
        // <math> 區塊轉出來要包成行內數學，否則 Markdown 不會交給 KaTeX。
        if (input.contains("<math") && !out.startsWith("$") && !out.startsWith("\\(")) {
            out = "$" + out + "$"
        }
        return out
    }

    private fun texEscapeAnnotation(raw: String): String =
        raw.trim().replace("\n", " ").let { if (it.startsWith("$") || it.startsWith("\\(")) it else "$$$it$$" }
}
