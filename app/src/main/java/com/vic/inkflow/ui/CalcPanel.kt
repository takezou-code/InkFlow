package com.vic.inkflow.ui

import android.content.ClipData
import android.content.ClipboardManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vic.inkflow.ui.theme.GlassSelectionInk
import com.vic.inkflow.ui.theme.ShapeMd
import dev.chrisbanes.haze.HazeState

/** 計算機的歷史一筆：左邊是算式原樣，右邊是收斂後的結果。 */
internal data class CalcHistoryEntry(val expression: String, val result: String)

/**
 * 鍵盤尺寸：七列固定高度。
 *
 * 這些不是魔術數字，是「數字鍵要大到不用看也能按」與「對話框不能高過平板」的交集：
 * 46dp 的鍵面、7dp 的鍵距；歷史面板用同一個高度，切換時對話框不會跳。
 */
private val CalcKeyHeight = 46.dp

private val CalcKeyGap = 7.dp

private val CalcKeypadHeight = (46 * 7 + 7 * 6).dp

/**
 * 工程計算機的輸入狀態。
 *
 * 為什麼狀態不放在對話框裡：`AnimatedDialog` 收起來時整個內容會離開 composition，
 * `remember` 的算式、歷史、記憶體全部歸零——使用者按關閉再打開，剛才算的東西就沒了。
 * 狀態由呼叫端（EditorScreen）持有，對話框只是視圖。
 *
 * 按鍵語意照實體工程計算機（Casio ClassWiz／TI-30X 那一套）：
 * `2nd` 只作用在**下一個**按鍵（按完自動解除）、`M+`／`M−` 作用在畫面上的值、
 * `ANS` 是最後一次的結果。
 */
internal class CalcSession {

    var expression by mutableStateOf("")
        private set

    /** true＝DEG（工程計算機的預設，也是多數教學／考卷的單位）。 */
    var degrees by mutableStateOf(true)
        private set

    /** 第二功能層：下一顆按鍵會執行鍵面小字那個功能，按完自動解除。 */
    var second by mutableStateOf(false)
        private set

    var notation by mutableStateOf(CalcNotation.AUTO)
        private set

    /** 雙曲函數層：sin/cos/tan 的鍵面換成 sinh/cosh/tanh（2nd 再給反雙曲）。 */
    var hyp by mutableStateOf(false)
        private set

    /** 歷史面板是否展開。與算式狀態一起留在 session，關掉對話框再開仍然記得。 */
    var showHistory by mutableStateOf(false)
        private set

    var memory by mutableStateOf<Double?>(null)
        private set

    var history by mutableStateOf<List<CalcHistoryEntry>>(emptyList())
        private set

    /** 按＝之後輸入框放的是結果：下一個數字要從頭開始，下一個運算子要接著算。 */
    var justEvaluated by mutableStateOf(false)
        private set

    /** 只有在「按＝」時才寫入；打的途中算式不完整很常見，不該一直跳錯誤。 */
    var error by mutableStateOf<String?>(null)
        private set

    /** 最後一次的結果，ANS 鍵用。 */
    private var answer: Double? = null

    private companion object {
        const val MAX_HISTORY = 20

        /**
         * 倒刪時要「整段吃掉」的函數前綴。
         *
         * 沒有這份清單，刪 `asin(` 會留下 `as`，使用者只能一個字一個字按掉。
         * 比對時取最長的那個，所以 `asin(` 不會被誤認成 `sin(`。
         */
        val FUNCTION_TOKENS = listOf(
            "asinh(", "acosh(", "atanh(", "asin(", "acos(", "atan(",
            "sinh(", "cosh(", "tanh(",
            "sqrt(", "cbrt(", "log2(", "round(", "floor(", "ceil(", "exp(", "abs(",
            "sin(", "cos(", "tan(", "log(", "ln(", "√(", "∛(", "*10^"
        )
    }

    fun insert(text: String) {
        if (text.isEmpty()) return
        error = null
        showHistory = false
        if (second) second = false
        if (justEvaluated) {
            justEvaluated = false
            val continuesResult = text.first() in "+-*/^!%"
            if (!continuesResult) expression = ""
        }
        if (text == ".") {
            val literal = currentNumberLiteral()
            val literalStart = expression.length - literal.length
            // 同一個數只能有一個小數點；指數（1e-3、10^3）後面也不能再補小數點。
            if (literal.contains('.') || literal.contains('e') || literal.contains('E')) return
            val isPowerExponent = literalStart > 0 && (
                expression[literalStart - 1] == '^' ||
                    (
                        literalStart >= 2 &&
                            (expression[literalStart - 1] == '+' || expression[literalStart - 1] == '-') &&
                            expression[literalStart - 2] == '^'
                        )
                )
            if (literal.isNotEmpty() && isPowerExponent) return
            when {
                literal.isNotEmpty() -> expression += "."
                expression.isEmpty() || expression.last() in "+-*/^(" -> expression += "0."
                // π、)、!、% 後面接小數點會變成看不懂的算式，直接忽略。
                else -> return
            }
            return
        }
        if (text == "%") {
            insertPercent()
            return
        }
        expression += text
    }

    /**
     * `%`：只接在「已經有一個值」後面（數字、右括號、π、e、!、%）。
     * 空白或運算子尾端按了不會產生壞算式。
     */
    fun insertPercent() {
        error = null
        second = false
        showHistory = false
        val last = expression.lastOrNull() ?: return
        if (last.isDigit() || last == ')' || last == 'π' || last == 'e' || last == '!' || last == '%') {
            // 按＝之後再按 %：把「結果的百分比」直接算成新結果（15 → 0.15），
            // 下一個數字才會從頭開始，而不是接到結果後面變成隱含乘法。
            val wasEvaluated = justEvaluated
            expression += "%"
            justEvaluated = false
            if (wasEvaluated) evaluateNow()
        }
    }

    /**
     * `EXP`：插入 `×10^`，也就是科學記號的指數入口。
     * 算式空白或停在運算子後面時補一個 `1`，避免產生 `*10^` 這種開頭壞算式。
     */
    fun insertExponent() {
        error = null
        second = false
        showHistory = false
        if (justEvaluated) justEvaluated = false
        val trimmed = expression.trimEnd()
        val needsOne = trimmed.isEmpty() || trimmed.last() in "+-*/^("
        expression += if (needsOne) "1*10^" else "*10^"
    }

    /** 從目前位置往左切出「這一個數字字面量」（含 1e-3 這種指數形式）。 */
    private fun currentNumberLiteral(): String {
        var i = expression.length
        var exponentSignSeen = false
        while (i > 0) {
            val ch = expression[i - 1]
            when {
                ch.isDigit() || ch == '.' -> i--
                (ch == '+' || ch == '-') && !exponentSignSeen &&
                    i >= 2 && (expression[i - 2] == 'e' || expression[i - 2] == 'E') -> {
                    exponentSignSeen = true
                    i--
                }
                else -> break
            }
        }
        if (i > 0 && (expression[i - 1] == 'e' || expression[i - 1] == 'E')) i--
        return expression.substring(i)
    }

    fun clear() {
        expression = ""
        error = null
        justEvaluated = false
        second = false
    }

    fun backspace() {
        error = null
        justEvaluated = false
        second = false
        if (expression.isEmpty()) return
        val token = FUNCTION_TOKENS.filter { expression.endsWith(it) }.maxByOrNull { it.length }
        expression = if (token != null) expression.dropLast(token.length) else expression.dropLast(1)
    }

    /** `±`：整段算式換號。工程計算機上這顆鍵幾乎都這樣定義（不是只換最後一個數）。 */
    fun toggleSign() {
        error = null
        justEvaluated = false
        second = false
        expression = if (expression.startsWith("-")) expression.substring(1) else "-$expression"
    }

    fun toggleDegrees() {
        error = null
        degrees = !degrees
    }

    fun toggleSecond() {
        error = null
        second = !second
    }

    /** AUTO → SCI → ENG → AUTO。工程記號是這台機器與手機內建計算機的分界，值得一顆常駐。 */
    fun cycleNotation() {
        error = null
        notation = when (notation) {
            CalcNotation.AUTO -> CalcNotation.SCI
            CalcNotation.SCI -> CalcNotation.ENG
            CalcNotation.ENG -> CalcNotation.AUTO
        }
    }

    fun toggleHyp() {
        error = null
        hyp = !hyp
    }

    fun toggleHistory() {
        error = null
        showHistory = !showHistory
    }

    fun clearHistory() {
        history = emptyList()
    }

    fun evaluateNow() {
        second = false
        // 空白按＝不該跳「空白」錯誤；連按＝也不該重複記同一筆歷史。
        if (justEvaluated) return
        if (expression.isBlank()) {
            error = null
            return
        }
        when (val result = CalcEngine.evaluate(expression, degrees)) {
            is CalcResult.Ok -> {
                val text = CalcEngine.format(result.value, notation)
                history = (listOf(CalcHistoryEntry(expression.trim(), text)) + history).take(MAX_HISTORY)
                answer = result.value
                expression = text
                justEvaluated = true
                error = null
            }
            is CalcResult.Err -> error = result.message
        }
    }

    fun insertAnswer() {
        val value = answer
        if (value == null) {
            error = "還沒有算過任何東西"
            return
        }
        insert(CalcEngine.format(value, notation))
    }

    /** 歷史回填：點「上次」就把那一筆的算式叫回來改（實體計算機的多行播放）。 */
    fun recall(entry: CalcHistoryEntry) {
        expression = entry.expression
        justEvaluated = false
        second = false
        error = null
        showHistory = false
    }

    fun memoryAdd() {
        second = false
        memory = (memory ?: 0.0) + currentValue()
    }

    fun memorySubtract() {
        second = false
        memory = (memory ?: 0.0) - currentValue()
    }

    fun memoryRecall() {
        val stored = memory
        if (stored == null) {
            error = "記憶體是空的"
            return
        }
        insert(CalcEngine.format(stored, notation))
    }

    fun memoryClear() {
        memory = null
    }

    /** 即時預覽（打的途中）。錯誤不回傳——那只是「還沒打完」，不是錯誤。 */
    fun preview(): CalcResult =
        if (expression.isBlank()) CalcResult.Err("空白")
        else CalcEngine.evaluate(expression, degrees)

    /** M+／M− 作用在「畫面上的值」：有預覽就用預覽，否則用上一次的答案。 */
    private fun currentValue(): Double =
        (preview() as? CalcResult.Ok)?.value ?: answer ?: 0.0
}

/**
 * 工程用計算機面板：工具列按鈕打開的浮動對話框。
 *
 * 版面照實體工程計算機的研究結果（Casio ClassWiz／TI-30X／Sharp EL 的共通慣例）：
 * - **雙行顯示**：上面是算式（小字），下面是結果（大字、隨位數縮字級），
 *   這是「不用回頭看自己剛打了什麼」的唯一解法，也是各家一致的做法。
 * - **2nd 第二功能**：鍵面小字標示替代功能（`sin⁻¹`／`eˣ`／`10ˣ`／`x³`／`∛`），
 *   按下 2nd 後主標籤翻成替代功能、按一顆就自動解除。
 * - **狀態列**：DEG/RAD、2nd、AUTO/SCI/ENG 與記憶體值常駐顯示（實體機的 D/R/G、M 指示）。
 * - **ENG 工程記號**：指數固定 3 的倍數，對應 k／M／G 字首。
 * - **記憶體**：MC／MR／M+／M− 一列小鍵，不佔主鍵盤（主鍵盤留給每天要按的東西）。
 *
 * 視覺：面板走共用三件套（`AnimatedDialog`＋`GlassDialogCustom`），按鍵走
 * `fauxGlassPanel`＋`glassClickable`；「蟳幕」是一塊內凹玻璃（自繪內陰影、主色微光、
 * 頂端高光），結果用主題重點色，看起來像真的背光 LCD 而不是一個灰盒子。
 */
@Composable
internal fun EngineeringCalculatorDialog(
    visible: Boolean,
    session: CalcSession,
    isDark: Boolean,
    hazeState: HazeState?,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    // 複製：計算機的結果十之八九要貼到論文／筆記裡，這顆鍵比任何歷史紀錄都實用。
    val copyResult: () -> Unit = {
        val text = session.expression
        if (text.isNotBlank()) {
            val clipboard = context.getSystemService(ClipboardManager::class.java)
            clipboard?.setPrimaryClip(ClipData.newPlainText("InkFlow 計算結果", text))
        }
    }

    AnimatedDialog(visible = visible) {
        GlassDialogCustom(
            onDismissRequest = onDismiss,
            isDark = isDark,
            hazeState = hazeState,
            title = { Text("工程計算機") },
            text = {
                // 平板橫放 + 系統大字級時，面板可能高過可用高度；留一個「可捲動」的退路，
                // 正常字級下內容比上限矮，捲動條不會出現。
                val maxContentHeight = (LocalConfiguration.current.screenHeightDp - 190)
                    .coerceAtLeast(240).dp
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = maxContentHeight)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(7.dp)
                ) {
                    CalcScreen(session, isDark)
                    CalcUtilityRow(session, isDark)
                    CalcMemoryRow(session, isDark)
                    Box(modifier = Modifier.fillMaxWidth()) {
                        if (session.showHistory) CalcHistoryPanel(session, isDark)
                        else CalcKeypad(session, isDark)
                    }
                }
            },
            buttons = {
                GlassTextButton(text = "複製結果", onClick = copyResult)
                Spacer(Modifier.width(8.dp))
                GlassTextButton(
                    text = "關閉",
                    onClick = onDismiss,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        )
    }
}

/**
 * 內凹的「蟳幕」。
 *
 * 三層疊起來才有玻璃深度（都不靠 `Modifier.shadow()`，那是明令禁止的）：
 * ① 面板底（深色主題偏暗、淺色主題偏亮）；
 * ② 上緣往下的暗漸層＝光從上面打下來時凹槽的陰影；
 * ③ 右下角的主色微光＝結果那一行的「背光」，讓數字看起來是發亮的。
 */
@Composable
private fun Modifier.calculatorScreen(isDark: Boolean): Modifier {
    val accent = MaterialTheme.colorScheme.primary
    val ink = MaterialTheme.colorScheme.onSurface
    val radius = 16.dp
    return this
        .clip(ShapeMd)
        .drawBehind {
            val corner = CornerRadius(radius.toPx(), radius.toPx())
            drawRoundRect(
                color = if (isDark) Color.Black.copy(alpha = 0.52f) else Color.White.copy(alpha = 0.88f),
                cornerRadius = corner
            )
            drawRoundRect(
                brush = Brush.verticalGradient(
                    0f to Color.Black.copy(alpha = if (isDark) 0.38f else 0.16f),
                    0.55f to Color.Transparent
                ),
                cornerRadius = corner
            )
            drawRoundRect(
                brush = Brush.radialGradient(
                    colors = listOf(accent.copy(alpha = 0.22f), Color.Transparent),
                    center = Offset(size.width * 0.84f, size.height * 1.05f),
                    radius = size.maxDimension * 0.85f
                ),
                cornerRadius = corner
            )
            drawRoundRect(
                color = ink.copy(alpha = 0.16f),
                cornerRadius = corner,
                style = Stroke(width = 1.dp.toPx())
            )
            // 頂端一道細高光：玻璃邊的反光，沒有這條會像貼紙
            val inset = radius.toPx() + 10.dp.toPx()
            drawLine(
                color = Color.White.copy(alpha = 0.55f),
                start = Offset(inset, 1.dp.toPx()),
                end = Offset(size.width - inset, 1.dp.toPx()),
                strokeWidth = 1.dp.toPx()
            )
        }
}

@Composable
private fun CalcScreen(session: CalcSession, isDark: Boolean) {
    val ink = glassContentColor(isDark)
    val accent = MaterialTheme.colorScheme.primary
    val preview = session.preview()
    val last = session.history.firstOrNull()
    val showingResult = session.justEvaluated && last != null

    val expressionText = when {
        showingResult && last != null -> "${last.expression} ="
        session.expression.isBlank() -> ""
        else -> session.expression
    }
    val resultText = when {
        showingResult && last != null -> last.result
        else -> (preview as? CalcResult.Ok)?.let { CalcEngine.format(it.value, session.notation) }
    }
    val errorText = session.error

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .calculatorScreen(isDark)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            StatusChip(
                text = if (session.degrees) "DEG" else "RAD",
                isDark = isDark,
                active = session.degrees,
                onClick = session::toggleDegrees
            )
            StatusChip(
                text = "2nd",
                isDark = isDark,
                active = session.second,
                onClick = session::toggleSecond
            )
            StatusChip(
                text = session.notation.name,
                isDark = isDark,
                active = session.notation != CalcNotation.AUTO,
                onClick = session::cycleNotation
            )
            Spacer(Modifier.weight(1f))
            val stored = session.memory
            if (stored != null) {
                StatusChip(
                    text = "M ${CalcEngine.format(stored, session.notation)}",
                    isDark = isDark,
                    active = true,
                    onClick = session::memoryRecall
                )
            }
        }
        Text(
            text = expressionText,
            modifier = Modifier.fillMaxWidth().padding(top = 6.dp),
            style = MaterialTheme.typography.titleSmall.copy(fontSize = 14.sp),
            color = ink.copy(alpha = 0.78f),
            textAlign = TextAlign.End,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        // 結果字級隨位數縮：12 位以上的科學記號不能把它撐出面板（各家計算機的共同做法）。
        // tnum＝每個數字等寬，按鍵時結果不會左右跳。
        val resultDisplay = errorText?.let { "⚠ $it" }
            ?: resultText
            ?: if (session.expression.isBlank()) "0" else ""
        val big = when {
            errorText != null -> 17.sp
            resultDisplay.length <= 9 -> 40.sp
            resultDisplay.length <= 13 -> 32.sp
            else -> 25.sp
        }
        Text(
            text = resultDisplay,
            modifier = Modifier.fillMaxWidth().height(50.dp),
            style = MaterialTheme.typography.headlineSmall.copy(
                fontSize = big,
                fontWeight = FontWeight.Bold,
                fontFeatureSettings = "tnum"
            ),
            color = if (errorText != null) MaterialTheme.colorScheme.error else accent,
            textAlign = TextAlign.End,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 蟳幕上的小膠囊：DEG／2nd／AUTO-ENG。亮起來＝目前生效。 */
@Composable
private fun StatusChip(
    text: String,
    isDark: Boolean,
    active: Boolean,
    onClick: () -> Unit
) {
    val ink = glassContentColor(isDark)
    Box(
        modifier = Modifier
            .height(26.dp)
            .clip(ShapeMd)
            .then(if (active) Modifier.glassSelectionPill(ShapeMd) else Modifier.fauxGlassPanel(isDark, ShapeMd))
            .glassClickable(onClick = onClick, shape = ShapeMd)
            .padding(horizontal = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelMedium,
            color = if (active) GlassSelectionInk else ink.copy(alpha = 0.85f),
            maxLines = 1
        )
    }
}

/** 記憶體列：MC／MR／M+／M−。實體機也是獨立一小排，不塞進主鍵盤。 */
@Composable
private fun CalcMemoryRow(session: CalcSession, isDark: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.End),
        verticalAlignment = Alignment.CenterVertically
    ) {
        MemChip("MC", isDark, session::memoryClear)
        MemChip("MR", isDark, session::memoryRecall)
        MemChip("M+", isDark, session::memoryAdd)
        MemChip("M−", isDark, session::memorySubtract)
    }
}

@Composable
private fun MemChip(label: String, isDark: Boolean, onClick: () -> Unit) {
    val ink = glassContentColor(isDark)
    Box(
        modifier = Modifier
            .height(26.dp)
            .fauxGlassPanel(isDark, ShapeMd)
            .glassClickable(onClick = onClick, shape = ShapeMd)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = ink.copy(alpha = 0.86f),
            maxLines = 1
        )
    }
}

/**
 * 工具列：ANS／EXP／hyp／歷史。
 *
 * 這些是「取用與模式」而不是每次都要按的數字，所以放在主鍵盤上方、做成等寬的鍵面：
 * 塞進主鍵盤只會把數字鍵擠小，正是這次要修的可讀性問題。
 */
@Composable
private fun CalcUtilityRow(session: CalcSession, isDark: Boolean) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CalcKeyGap)
    ) {
        UtilityChip(
            label = "ANS",
            isDark = isDark,
            active = false,
            modifier = Modifier.weight(1f),
            onClick = session::insertAnswer
        )
        UtilityChip(
            label = "EXP",
            isDark = isDark,
            active = false,
            modifier = Modifier.weight(1f),
            onClick = session::insertExponent
        )
        UtilityChip(
            label = "hyp",
            isDark = isDark,
            active = session.hyp,
            modifier = Modifier.weight(1f),
            onClick = session::toggleHyp
        )
        UtilityChip(
            label = "歷史",
            isDark = isDark,
            active = session.showHistory,
            modifier = Modifier.weight(1f),
            onClick = session::toggleHistory
        )
    }
}

/** 工具列的一顆鍵：比記憶體列高、比主鍵盤矮，字級仍以讀得清楚為準。 */
@Composable
private fun UtilityChip(
    label: String,
    isDark: Boolean,
    active: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val ink = glassContentColor(isDark)
    val accent = MaterialTheme.colorScheme.primary
    Box(
        modifier = modifier
            .height(34.dp)
            .clip(ShapeMd)
            .then(
                if (active) Modifier.glassSelectionPill(ShapeMd)
                else Modifier.fauxGlassPanel(isDark, ShapeMd)
            )
            .background(
                if (active) Color.Transparent
                else accent.copy(alpha = if (isDark) 0.10f else 0.07f),
                ShapeMd
            )
            .glassClickable(onClick = onClick, shape = ShapeMd),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelLarge,
            color = if (active) GlassSelectionInk else ink.copy(alpha = 0.92f),
            maxLines = 1
        )
    }
}

/**
 * 歷史面板：與主鍵盤同高，切換時對話框不跳版。
 *
 * 點一筆＝把算式叫回蟳幕改（`recall`）；歷史只存在這次工作階段，
 * 不做資料庫——計算機的歷史是「剛才算到哪」，不是文件內容。
 */
@Composable
private fun CalcHistoryPanel(session: CalcSession, isDark: Boolean) {
    val ink = glassContentColor(isDark)
    val accent = MaterialTheme.colorScheme.primary
    // 不用 LazyColumn：歷史最多 20 筆，外層已經是 verticalScroll；
    // 兩個同向捲動容器疊在一起會互搶手勢（reviewer 抓到的 nested scroll）。
    Column(modifier = Modifier.fillMaxWidth().heightIn(min = CalcKeypadHeight)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "歷史紀錄",
                style = MaterialTheme.typography.labelLarge,
                color = ink.copy(alpha = 0.88f)
            )
            Spacer(Modifier.weight(1f))
            if (session.history.isNotEmpty()) {
                GlassTextButton(text = "清空", onClick = session::clearHistory, color = accent)
            }
        }
        Spacer(Modifier.height(4.dp))
        if (session.history.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(CalcKeypadHeight - 42.dp)
                    .clip(ShapeMd)
                    .fauxGlassPanel(isDark, ShapeMd),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "按 = 之後，算式會留在這裡",
                    style = MaterialTheme.typography.bodyMedium,
                    color = ink.copy(alpha = 0.68f)
                )
            }
        } else {
            Column(modifier = Modifier.fillMaxWidth()) {
                session.history.forEach { entry ->
                    Column {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(ShapeMd)
                                .glassClickable(onClick = { session.recall(entry) }, shape = ShapeMd)
                                .padding(horizontal = 12.dp, vertical = 9.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = entry.expression,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = ink.copy(alpha = 0.74f),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "= ${entry.result}",
                                    style = MaterialTheme.typography.titleMedium.copy(fontSize = 16.sp),
                                    color = accent,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "↩",
                                style = MaterialTheme.typography.titleMedium,
                                color = ink.copy(alpha = 0.38f)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.dp)
                                .background(ink.copy(alpha = 0.08f))
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CalcKeypad(session: CalcSession, isDark: Boolean) {
    Column(verticalArrangement = Arrangement.spacedBy(CalcKeyGap)) {
        CalcRow {
            CalcKey("2nd", isDark = isDark, tier = CalcKeyTier.FUNCTION, active = session.second, modifier = Modifier.weight(1f)) {
                session.toggleSecond()
            }
            // 三角三鍵：2nd＝反三角；hyp 開關＝雙曲（2nd 再給反雙曲）。
            val sinBase = if (session.hyp) "sinh" else "sin"
            val cosBase = if (session.hyp) "cosh" else "cos"
            val tanBase = if (session.hyp) "tanh" else "tan"
            CalcKey(sinBase, alt = "$sinBase⁻¹", isDark = isDark, tier = CalcKeyTier.FUNCTION, active = session.second, modifier = Modifier.weight(1f)) {
                session.insert(
                    when {
                        session.hyp && session.second -> "asinh("
                        session.hyp -> "sinh("
                        session.second -> "asin("
                        else -> "sin("
                    }
                )
            }
            CalcKey(cosBase, alt = "$cosBase⁻¹", isDark = isDark, tier = CalcKeyTier.FUNCTION, active = session.second, modifier = Modifier.weight(1f)) {
                session.insert(
                    when {
                        session.hyp && session.second -> "acosh("
                        session.hyp -> "cosh("
                        session.second -> "acos("
                        else -> "cos("
                    }
                )
            }
            CalcKey(tanBase, alt = "$tanBase⁻¹", isDark = isDark, tier = CalcKeyTier.FUNCTION, active = session.second, modifier = Modifier.weight(1f)) {
                session.insert(
                    when {
                        session.hyp && session.second -> "atanh("
                        session.hyp -> "tanh("
                        session.second -> "atan("
                        else -> "tan("
                    }
                )
            }
            CalcKey("ln", alt = "eˣ", isDark = isDark, tier = CalcKeyTier.FUNCTION, active = session.second, modifier = Modifier.weight(1f)) {
                session.insert(if (session.second) "exp(" else "ln(")
            }
        }
        CalcRow {
            CalcKey("x²", alt = "x³", isDark = isDark, tier = CalcKeyTier.FUNCTION, active = session.second, modifier = Modifier.weight(1f)) {
                session.insert(if (session.second) "^3" else "^2")
            }
            CalcKey("xʸ", isDark = isDark, tier = CalcKeyTier.FUNCTION, modifier = Modifier.weight(1f)) {
                session.insert("^")
            }
            CalcKey("√", alt = "∛", isDark = isDark, tier = CalcKeyTier.FUNCTION, active = session.second, modifier = Modifier.weight(1f)) {
                session.insert(if (session.second) "∛(" else "√(")
            }
            CalcKey("x!", isDark = isDark, tier = CalcKeyTier.FUNCTION, modifier = Modifier.weight(1f)) {
                session.insert("!")
            }
            CalcKey("log", alt = "10ˣ", isDark = isDark, tier = CalcKeyTier.FUNCTION, active = session.second, modifier = Modifier.weight(1f)) {
                session.insert(if (session.second) "10^" else "log(")
            }
        }
        CalcRow {
            CalcKey("1/x", isDark = isDark, tier = CalcKeyTier.FUNCTION, modifier = Modifier.weight(1f)) {
                session.insert("^-1")
            }
            CalcKey("π", isDark = isDark, tier = CalcKeyTier.FUNCTION, modifier = Modifier.weight(1f)) {
                session.insert("π")
            }
            CalcKey("e", isDark = isDark, tier = CalcKeyTier.FUNCTION, modifier = Modifier.weight(1f)) {
                session.insert("e")
            }
            CalcKey("(", isDark = isDark, tier = CalcKeyTier.FUNCTION, modifier = Modifier.weight(1f)) {
                session.insert("(")
            }
            CalcKey(")", isDark = isDark, tier = CalcKeyTier.FUNCTION, modifier = Modifier.weight(1f)) {
                session.insert(")")
            }
        }
        CalcRow {
            DigitKey("7", session, isDark)
            DigitKey("8", session, isDark)
            DigitKey("9", session, isDark)
            CalcKey("÷", isDark = isDark, tier = CalcKeyTier.OPERATOR, modifier = Modifier.weight(1f)) {
                session.insert("/")
            }
            CalcKey("C", isDark = isDark, tier = CalcKeyTier.OPERATOR, modifier = Modifier.weight(1f)) {
                session.clear()
            }
        }
        CalcRow {
            DigitKey("4", session, isDark)
            DigitKey("5", session, isDark)
            DigitKey("6", session, isDark)
            CalcKey("×", isDark = isDark, tier = CalcKeyTier.OPERATOR, modifier = Modifier.weight(1f)) {
                session.insert("*")
            }
            CalcKey("⌫", isDark = isDark, tier = CalcKeyTier.OPERATOR, modifier = Modifier.weight(1f)) {
                session.backspace()
            }
        }
        CalcRow {
            DigitKey("1", session, isDark)
            DigitKey("2", session, isDark)
            DigitKey("3", session, isDark)
            CalcKey("−", isDark = isDark, tier = CalcKeyTier.OPERATOR, modifier = Modifier.weight(1f)) {
                session.insert("-")
            }
            CalcKey("±", isDark = isDark, tier = CalcKeyTier.OPERATOR, modifier = Modifier.weight(1f)) {
                session.toggleSign()
            }
        }
        CalcRow {
            DigitKey("0", session, isDark)
            CalcKey(".", isDark = isDark, tier = CalcKeyTier.DIGIT, modifier = Modifier.weight(1f)) {
                session.insert(".")
            }
            CalcKey("%", isDark = isDark, tier = CalcKeyTier.OPERATOR, modifier = Modifier.weight(1f)) {
                session.insertPercent()
            }
            CalcKey("+", isDark = isDark, tier = CalcKeyTier.OPERATOR, modifier = Modifier.weight(1f)) {
                session.insert("+")
            }
            CalcKey("=", isDark = isDark, tier = CalcKeyTier.ACCENT, modifier = Modifier.weight(1f)) {
                session.evaluateNow()
            }
        }
    }
}

@Composable
private fun RowScope.DigitKey(label: String, session: CalcSession, isDark: Boolean) {
    CalcKey(label, isDark = isDark, tier = CalcKeyTier.DIGIT, modifier = Modifier.weight(1f)) {
        session.insert(label)
    }
}

@Composable
private fun CalcRow(content: @Composable RowScope.() -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(CalcKeyGap),
        content = content
    )
}

private enum class CalcKeyTier {
    /** 函數鍵：低調，字色淡一階。 */
    FUNCTION,

    /** 數字鍵：一般玻璃。 */
    DIGIT,

    /** 運算鍵：主色薄霧，跟數字鍵一眼分得開。 */
    OPERATOR,

    /** ＝：亮藥丸＋深墨字，整台機器最重的一顆。 */
    ACCENT
}

/**
 * 一顆計算機按鍵。
 *
 * 三種材質分層（不是只有顏色差）：函數鍵最淡、數字鍵一般、運算鍵帶主色薄霧、
 * `=` 是亮藥丸＋深墨字。`alt` 是 2nd 的第二功能，印在鍵面上方的小字——
 * 這是實體計算機貼 shift 標籤的位置，使用者不用查說明書就知道按 2nd 會變什麼。
 */
@Composable
private fun CalcKey(
    label: String,
    isDark: Boolean,
    tier: CalcKeyTier,
    modifier: Modifier = Modifier,
    alt: String? = null,
    active: Boolean = false,
    onClick: () -> Unit
) {
    val accent = MaterialTheme.colorScheme.primary
    val ink = glassContentColor(isDark)
    // 2nd 只作用在「下一顆有替代功能的鍵」：主/副標籤互換，但不要把整排鍵都點亮，
    // 否則使用者分不清哪個是模式、哪個是按鍵。
    val swap = active && alt != null
    val selected = tier == CalcKeyTier.ACCENT || (active && alt == null)
    // 鍵面一定要有「實體」：純透明鍵壓在玻璃對話框上會整顆消失（實機回報）。
    val face = when (tier) {
        CalcKeyTier.FUNCTION -> accent.copy(alpha = if (isDark) 0.18f else 0.12f)
        CalcKeyTier.DIGIT -> Color.White.copy(alpha = if (isDark) 0.14f else 0.94f)
        CalcKeyTier.OPERATOR -> accent.copy(alpha = if (isDark) 0.30f else 0.20f)
        CalcKeyTier.ACCENT -> Color.Transparent
    }
    val edge = if (isDark) Color.White.copy(alpha = 0.16f) else ink.copy(alpha = 0.16f)
    val mainColor = when (tier) {
        CalcKeyTier.FUNCTION -> ink.copy(alpha = 0.92f)
        CalcKeyTier.DIGIT -> ink
        CalcKeyTier.OPERATOR -> accent
        CalcKeyTier.ACCENT -> GlassSelectionInk
    }
    val mainSize = when (tier) {
        CalcKeyTier.FUNCTION -> 15.sp
        CalcKeyTier.DIGIT -> 21.sp
        CalcKeyTier.OPERATOR -> 20.sp
        CalcKeyTier.ACCENT -> 23.sp
    }
    val mainWeight = when (tier) {
        CalcKeyTier.DIGIT, CalcKeyTier.ACCENT -> FontWeight.Bold
        else -> FontWeight.SemiBold
    }
    Box(
        modifier = modifier
            .height(CalcKeyHeight)
            .clip(ShapeMd)
            .then(
                if (selected) Modifier.glassSelectionPill(ShapeMd)
                else Modifier.fauxGlassPanel(isDark, ShapeMd)
            )
            .background(face, ShapeMd)
            .then(if (selected) Modifier else Modifier.border(0.8.dp, edge, ShapeMd))
            .glassClickable(onClick = onClick, shape = ShapeMd),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center
        ) {
            if (alt != null) {
                Text(
                    text = if (swap) label else alt,
                    style = MaterialTheme.typography.labelSmall.copy(
                        fontSize = 10.sp,
                        fontWeight = FontWeight.SemiBold
                    ),
                    color = accent.copy(alpha = 0.92f),
                    maxLines = 1
                )
            }
            Text(
                text = if (swap) alt else label,
                style = MaterialTheme.typography.titleMedium.copy(
                    fontSize = mainSize,
                    fontWeight = mainWeight
                ),
                color = if (selected) GlassSelectionInk else mainColor,
                maxLines = 1
            )
        }
    }
}
