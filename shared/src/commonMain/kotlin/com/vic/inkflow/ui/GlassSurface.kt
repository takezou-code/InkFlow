package com.vic.inkflow.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.Typography
import androidx.compose.ui.graphics.luminance
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.vic.inkflow.ui.theme.GlassMenuTintDark
import com.vic.inkflow.ui.theme.GlassMenuTintLight
import com.vic.inkflow.ui.theme.GlassVeilDark
import com.vic.inkflow.ui.theme.GlassVeilLight
import com.vic.inkflow.ui.theme.ShapeLg
import com.vic.inkflow.ui.theme.ShapeMd
import com.vic.inkflow.ui.theme.ShapeSm
import com.vic.inkflow.ui.theme.ShapeXl
import dev.chrisbanes.haze.ExperimentalHazeApi
import dev.chrisbanes.haze.HazeInput
import dev.chrisbanes.haze.HazeProgressive
import dev.chrisbanes.haze.HazeState
import dev.chrisbanes.haze.blur.HazeBlurStyle
import dev.chrisbanes.haze.blur.HazeColorEffect
import dev.chrisbanes.haze.blur.hazeBlur
import dev.chrisbanes.haze.glass.ChromaticAberrationMode
import dev.chrisbanes.haze.glass.GlassStyle
import dev.chrisbanes.haze.glass.SurfaceProfile
import dev.chrisbanes.haze.glass.hazeGlass
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material.icons.Icons
import androidx.compose.material3.Icon
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle

/**
 * Liquid-glass material: real-time backdrop blur (haze/RenderEffect) +
 * translucent tint + a specular top-edge highlight that mimics the lit rim
 * of curved glass.
 */

/** 玻璃色票唯一來源（theme/Color.kt）：faux 半透明底（無 blur，靠它保可讀）。 */
@Composable
fun rememberHazeState(): HazeState = remember { HazeState() }

/** 內容色：壓在玻璃上的圖標/字該用哪個色，由玻璃這裡單一宣告，呼叫端禁寫死。 */
fun glassContentColor(isDark: Boolean): Color =
    if (isDark) Color.White else com.vic.inkflow.ui.theme.PaperInkColor

/**
 * 輕量渲染旗標（原「靜模式」），全 App 唯一來源（AppNav 提供）。開＝輕量時：
 *  - 玻璃走 [hazeBlur]（保留 veil ＋ rim ＋ 模糊，只拿掉真折射與色散）
 *  - 背景凍結在首幀
 *  - 幀率降 60、自動備份暫停
 * 編輯器（寫字畫面）一律為 true；首頁／設定才跟使用者的「流光效果」開關。
 * 呼叫端禁自己再存一份。
 */
val LocalQuietMode = androidx.compose.runtime.staticCompositionLocalOf { false }

/**
 * 全 App 玻璃「模糊半徑」的唯一來源：真折射（[glassStyle]）與靜模式（[glassPanel]）
 * 共用同一個數字，呼叫端與其他檔案禁再寫第二次 blurRadius。
 *
 * 現值 3dp（使用者實機驗收後指定）：
 *  - 模糊是全片平均，半徑一旦大於折射位移量，位移造成的細節差異會被平均掉 → 折射看不見，
 *    玻璃退化成一片奶霧（「模糊會把折射吃掉」，見下方配方說明）。
 *  - 因為這條界線，值只能小：1dp 幾乎不模糊、折射細節最完整，實機看偏「銳」；
 *    3dp 多一點柔霧感，仍遠低於折射位移量（[glassStyle] 的 56dp），折射不會被吃掉。
 *  - 刻意寫 7dp 的舊值（想壓掉雜訊）實機像不透明霧面玻璃，已淘汰。
 *  - 要調「玻璃要多糊」只改這一個數字（0dp 最銳、往上越霧）。
 */
val GlassBlurRadius: Dp = 3.dp

/**
 * 真折射玻璃配方（唯一）。
 *
 * 原則：**以 [GlassStyle.clear] 為基準，只做刻意的覆寫**，不要逐項自創數值。
 * 官方 clearDark 的實測值是 specularExponent=16f、whitePoint=-0.18f、ambientResponse=0.22f。
 * 過去我們把 specularExponent 寫成 1.6f（官方 10 倍低）＋ specularIntensity 0.9，
 * 等於把高光從「邊緣一條集中亮線」變成「整片均勻平塗」，那層亮光會把深色 veil 抵銷，
 * 於是黑玻璃與折射都看不見（症狀：黑玻璃消失、只剩一片糊）。
 *
 * 刻意覆寫只有四項（其餘全部沿用 clear／clearDark 官方值）：
 *  1. blurRadius 收到 [GlassBlurRadius]（幾乎不模糊）＋ 折射加強（見下方「模糊 vs 折射的取捨」）
 *  2. chromaticAberrationStrength 0.3f（clear 只有 0.04f，等於沒色散）
 *  3. tint 用 App 的 veil 色票（唯一色票來源）
 *  4. shape 跟呼叫端走
 *
 * 【模糊 vs 折射的取捨】模糊是全片平均，折射是位移採樣。當 blurRadius > 位移量，
 * 位移差異被平均掉 → 折射看不見。所以要「折射明顯」就必須模糊夠淺，
 * 通透感改由 refractionStrength／displacement／detailIntensity 拿。
 * 現值已是「幾乎不模糊」（見 [GlassBlurRadius]），折射不會被吃掉。
 */
@OptIn(ExperimentalHazeApi::class)
fun glassStyle(isDark: Boolean, shape: Shape = ShapeLg): GlassStyle =
    GlassStyle.clear.then {
        backgroundColor(Color.Transparent)
        tint(if (isDark) com.vic.inkflow.ui.theme.GlassVeilDark else com.vic.inkflow.ui.theme.GlassVeilLight)
        optics(
            // 模糊只留一點點（唯一來源 [GlassBlurRadius]）：模糊半徑大於折射位移量時，
            // 位移產生的細節差異會被平均掉，折射就看不見了（模糊會把折射「吃掉」）。
            // 所以模糊收到底，改用「折射本身加強」來拿通透感。
            blurRadius = GlassBlurRadius,
            // 折射加強補償模糊減少：位移與細節拉高，邊緣彎曲更明顯。
            refractionStrength = 1f,
            refractionDisplacement = 56.dp,
            refractionHeightFraction = 0.35f,
            refractionDetailIntensity = 1f,
        )
        // 光譜色散：clear 只有 0.04f（≈關閉）。Simple 模式每幀一層，Full 太貴。
        chromaticAberrationMode(ChromaticAberrationMode.Simple)
        chromaticAberrationStrength(0.3f)
        shape((shape as? RoundedCornerShape) ?: RoundedCornerShape(24.dp))
    }

/**
 * 全統一入口（真折射）。所有玻璃容器都走這一支：
 *  - 同窗面板與對話框/下拉（跨視窗）都用 [HazeInput.Sources]：可攜路徑，真的去 source 採樣。
 *  - 內容色由 [glassContentColor] 單一宣告，呼叫端禁自訂圖標色。
 *  - 靜模式（[LocalQuietMode]）只關掉「貴的」：真折射＋色散。模糊＋veil＋rim 留著，
 *    黑玻璃在兩種模式都正常渲染（靜模式走 [hazeBlur]，不是沒模糊的 faux）。
 */
@OptIn(ExperimentalHazeApi::class)
@Composable
fun Modifier.glassPanel(
    state: HazeState,
    isDark: Boolean,
    shape: Shape = ShapeLg,
    specular: Boolean = true,
    input: HazeInput = HazeInput.Sources(state)
): Modifier {
    val quiet = LocalQuietMode.current
    val base = this.clip(shape)
    // 靜模式：同樣的 veil 與 rim，只把折射/色散拿掉，模糊沿用同一個值（不再另寫 24dp，
    // 否則靜模式會比正常模式糊一大截，切換時玻璃像換了一片）。
    if (quiet) {
        return base
            .hazeBlur(
                input = input,
                style = HazeBlurStyle {
                    backgroundColor(Color.Transparent)
                    colorEffects(listOf(HazeColorEffect.tint(if (isDark) GlassVeilDark else GlassVeilLight)))
                    blurRadius(GlassBlurRadius)
                    noiseFactor(0.02f)
                }
            )
            .glassDressing(isDark, shape, specular)
    }
    return base
        .hazeGlass(input = input, style = glassStyle(isDark, shape))
        .glassDressing(isDark, shape, specular)
}

/**
 * 氣泡專用毛玻璃：高遮蓋打底（亮 85% 白 / 暗 90% 藏青）+ 同套高光亮邊。
 * 給壓在紙上的小浮層用——不採樣（紙層當 source 會重採樣凍結），靠遮蓋做出
 * 「浮在紙上」的感覺，而不是透視到底層黑的 X 光片。
 */
fun Modifier.bubbleGlass(
    isDark: Boolean,
    shape: Shape = ShapeLg
): Modifier {
    // 自繪氣泡底：高遮蓋白（紙上浮起感）+ 柔光（無亮帶切層）+ 亮邊 + 白紙專用深髮絲。
    // 注意：不要再包 M3 Surface / 用 TextButton——它們自帶的 chrome 會畫出
    // 一條銳利白帶（Bisect A/B 定案），氣泡 subtree 只用 Box + background + border。
    return this
        .clip(shape)
        .background(
            color = if (isDark) Color(0xE60F172A) else Color(0xE6FFFFFF),
            shape = shape
        )
        // 氣泡專用柔光：頂部只提一點（0.10 且 60% 就淡完），不要亮帶切層；
        // 底部不加陰（小膠囊加了顯髒）；亮邊保留，浮起靠它 + 陰影。
        .background(
            brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0f to Color.White.copy(alpha = if (isDark) 0.10f else 0.12f),
                    0.6f to Color.Transparent
                )
            ),
            shape = shape
        )
        .border(
            border = BorderStroke(
                width = 1.dp,
                brush = Brush.verticalGradient(
                    listOf(
                        if (isDark) Color.White.copy(alpha = 0.80f) else Color.White,
                        if (isDark) Color.White.copy(alpha = 0.12f) else Color.White.copy(alpha = 0.22f)
                    )
                )
            ),
            shape = shape
        )
        // 亮 pill 浮在白紙上全靠這根深色髮絲定邊（白邊在白底上隱形）
        .then(
            if (!isDark) Modifier.border(
                border = BorderStroke(
                    width = 0.5.dp,
                    color = Color(0xFF0F172A).copy(alpha = 0.18f)
                ),
                shape = shape
            ) else Modifier
        )
}

/**
 * 對話框內輸入框共用色：跟搜尋丸同一語言（半透明底 + 無框 + 聚焦靛環）。
 */
@Composable
fun glassFieldColors(isDark: Boolean) = OutlinedTextFieldDefaults.colors(
    focusedContainerColor = Color.White.copy(alpha = if (isDark) 0.16f else 0.70f),
    unfocusedContainerColor = Color.White.copy(alpha = if (isDark) 0.10f else 0.55f),
    disabledContainerColor = Color.White.copy(alpha = if (isDark) 0.10f else 0.55f),
    focusedBorderColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.55f),
    unfocusedBorderColor = Color.Transparent,
    cursorColor = MaterialTheme.colorScheme.primary
)

/**
 * 啫喱按壓：縮放 + 提亮 + 掃光（按下去一道光從左上掃到右下，靜止時零成本）
 * ＋輕觸感（流光限定，靜模式不震；滑動拖曳不震，只認按下那一下）。
 *
 * 縮放圖層**前置在整條 Modifier 鏈的最外層**（見下方 return 處的說明），
 * 所以呼叫端先疊好的玻璃底（`fauxGlassPanel`／`glassPanel`）也會一起縮，
 * 不會只剩內容在動、底下留一個原尺寸的容器。
 */
@Composable
fun Modifier.pressableGlass(
    interactionSource: MutableInteractionSource,
    shape: Shape = ShapeLg,
    pressedScale: Float = 0.96f
): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val haptic = androidx.compose.ui.platform.LocalHapticFeedback.current
    val quiet = LocalQuietMode.current
    // 只在「由未按→按」那一刻震一次；放開不震，長按滑動不重複
    androidx.compose.runtime.LaunchedEffect(pressed, quiet) {
        // TextHandleMove 映射到平台輕點擊，比 LongPress 輕、比無回饋有感
        if (pressed && !quiet) {
            haptic.performHapticFeedback(androidx.compose.ui.hapticfeedback.HapticFeedbackType.TextHandleMove)
        }
    }
    val scale by animateFloatAsState(
        targetValue = if (pressed) pressedScale else 1f,
        animationSpec = spring(
            dampingRatio = androidx.compose.animation.core.Spring.DampingRatioMediumBouncy,
            stiffness = androidx.compose.animation.core.Spring.StiffnessMedium
        ),
        label = "PressScale"
    )
    val glow by animateFloatAsState(
        targetValue = if (pressed) 0.10f else 0f,
        animationSpec = tween(120),
        label = "PressGlow"
    )
    // 掃光：只在按壓期間播一次（0→1 去，1→0 回），靜止時 alpha=0 不多一層開銷
    val sweep by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = tween(if (pressed) 450 else 200),
        label = "PressSweep"
    )
    // 按壓 rim 閃一下：玻璃被壓時邊緣亮起來（凝膠感）
    val rimFlash by animateFloatAsState(
        targetValue = if (pressed) 0.55f else 0f,
        animationSpec = tween(if (pressed) 90 else 260),
        label = "PressRim"
    )
    // ── 縮放圖層為什麼要「前置」而不是像一般寫法接在 this 後面 ──────────────
    // Modifier 鏈是由外而內：`this` 是呼叫端當下已累積的鏈，玻璃底（clip／
    // background／border／haze）全在裡面。若照慣例寫 `this.graphicsLayer{}`，
    // 圖層只包得住它「之後」的內容 → 玻璃底留在原尺寸，按下去就成了
    // 「內容縮小、底下還有一個完整容器」（實機回報的就是這個）。
    // 放到鏈首（Modifier.graphicsLayer{}.then(this)）後，整個節點含先前疊好的
    // 玻璃底一起縮，底下不會再露出一層原尺寸的底。
    return Modifier
        .graphicsLayer {
            scaleX = scale
            scaleY = scale
        }
        .then(this)
        .background(Color.White.copy(alpha = glow), shape)
        .border(BorderStroke(1.dp, Color.White.copy(alpha = rimFlash)), shape)
        .sweepLayer(sweep, shape)
}

/**
 * 純掃光疊層：給 M3 Card/Surface 用（點擊走它們自己的 onClick，只借按壓源畫掃光）。
 * 一般可壓玻璃走 [glassClickable]，不要拆開調這裡。
 */
@Composable
fun Modifier.glassSweep(
    source: MutableInteractionSource,
    shape: Shape = ShapeLg
): Modifier {
    val pressed by source.collectIsPressedAsState()
    val sweep by animateFloatAsState(
        targetValue = if (pressed) 1f else 0f,
        animationSpec = tween(if (pressed) 450 else 200),
        label = "GlassSweep"
    )
    return this.sweepLayer(sweep, shape)
}

/** 掃光實繪：靜止時 alpha=0 不多一層開銷。 */
private fun Modifier.sweepLayer(sweep: Float, shape: Shape): Modifier = this.then(
    if (sweep > 0.01f) Modifier.background(
        brush = Brush.linearGradient(
            colorStops = arrayOf(
                0f to Color.Transparent,
                ((0.05f + 0.55f * sweep).coerceIn(0f, 1f)) to Color.Transparent,
                ((0.30f + 0.55f * sweep).coerceIn(0f, 1f)) to Color.White.copy(alpha = 0.30f * sweep),
                ((0.60f + 0.55f * sweep).coerceIn(0f, 1f)) to Color.Transparent,
                1f to Color.Transparent
            )
        ),
        shape = shape
    ) else Modifier
)

/**
 * 按壓統一入口：掃光＋縮放＋觸感＋無漣漪點擊一次包好。
 * 以後新增可壓玻璃一律走這裡，不各自拼 source/clickable。
 *
 * [onLongClick] 給了就改走 M3 `combinedClickable`，但**按壓源與形狀照舊共用**。
 * 為什麼需要這個參數：M3 `combinedClickable` 的預設漣漪鋪滿「節點矩形」，
 * 圓形玻璃按下去會在圓上冒出一個方框（與圓形搭不上邊；側欄頁碼列踩過）。
 * 走這裡就保證「按壓框＝按鈕形狀」，也才不用為了長按退回 M3 原味。
 */
@Composable
fun Modifier.glassClickable(
    onClick: () -> Unit,
    shape: Shape = ShapeLg,
    enabled: Boolean = true,
    onLongClick: (() -> Unit)? = null,
): Modifier {
    val source = remember { MutableInteractionSource() }
    val pressable = this.pressableGlass(source, shape)
    return if (onLongClick == null) {
        pressable.clickable(
            interactionSource = source,
            indication = null,
            enabled = enabled,
            onClick = onClick
        )
    } else {
        pressable.combinedClickable(
            interactionSource = source,
            indication = null,
            enabled = enabled,
            onClick = onClick,
            onLongClick = onLongClick
        )
    }
}

/**
 * 卡片類容器的玻璃底：有 hazeState 走真折射玻璃，無就 faux（省 blur，給大量重複卡片用）。
 * 分支單一在這裡，呼叫端不要自己判斷。
 */
@Composable
fun Modifier.glassCardSurface(
    isDark: Boolean,
    shape: Shape = ShapeLg,
    hazeState: HazeState? = null
): Modifier = if (hazeState != null) this.glassPanel(hazeState, isDark, shape)
    else this.fauxGlassPanel(isDark, shape)

/** 玻璃下拉（唯一入口）：壳自帶理璃卡，列走 [GlassMenuItem]，零 M3 chrome。 */
@Composable
fun GlassMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    shape: Shape = ShapeMd,
    isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
    hazeState: HazeState? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    GlassMenuImpl(expanded, onDismissRequest, shape, isDark, hazeState, solid = false, content)
}

/**
 * 實底玻璃下拉：與 [GlassMenu] 共用同一份外殼，底色換成近實心的選單色票。
 *
 * 選單浮在忙碌背景上（正亮的文件、設定頁的文字）時，半透明假玻璃會讓底下的字透上來變鬼影；
 * 這一類只用在「看不清」的地方（模型選擇、欄位下拉、頂欄浮層），其餘選單維持虛的那一種。
 * 帶真模糊（[hazeState] 非空）時與虛的那一種完全相同——模糊過的背景本來就沒鬼影問題。
 */
@Composable
fun SolidGlassMenu(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    shape: Shape = ShapeMd,
    isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
    hazeState: HazeState? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    GlassMenuImpl(expanded, onDismissRequest, shape, isDark, hazeState, solid = true, content)
}

@Composable
private fun GlassMenuImpl(
    expanded: Boolean,
    onDismissRequest: () -> Unit,
    shape: Shape,
    isDark: Boolean,
    hazeState: HazeState?,
    solid: Boolean,
    content: @Composable ColumnScope.() -> Unit
) {
    androidx.compose.material3.DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismissRequest,
        containerColor = Color.Transparent,
        shadowElevation = 0.dp,
        shape = shape,
        modifier = Modifier
            // 實底墊在玻璃面下層：上層的玻璃面與高光照常畫，不會被實色蓋掉。
            .then(
                if (solid && hazeState == null) {
                    Modifier.background(
                        if (isDark) GlassMenuTintDark else GlassMenuTintLight,
                        shape
                    )
                } else {
                    Modifier
                }
            )
            .glassCardSurface(isDark, shape, hazeState)
    ) { content() }
}

/** 下拉列：圖標＋文字，統一理璃按壓（掃光＋觸感）。 */
@Composable
fun ColumnScope.GlassMenuItem(
    text: String,
    icon: ImageVector? = null,
    isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .glassClickable(onClick = onClick, shape = ShapeMd)
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        val ink = glassContentColor(isDark)
        if (icon != null) {
            Icon(icon, contentDescription = null, tint = ink, modifier = Modifier.size(20.dp))
        }
        Text(text, style = MaterialTheme.typography.labelLarge, color = ink)
    }
}

/**
 * 選中態藥丸（全 App 唯一入口）。
 *
 * 為什麼是「實體」不是半透明：底色疊在黑玻璃上，22% 的半透明色等於沒有，
 * 使用者看不出選到哪個（實測）。所以用實體珍珠白→柔薰衣草漸層，
 * 深墨色圖示壓在上面，兩種主題都讀得清楚。
 *
 * 高級感來自四件事（不是加更多光）：
 *  1. 形狀跟圖示鈕一致（CircleShape）——方角藥丸配圓形按鈕會顯得拼接
 *  2. 漸層「上亮下淡」＋頂端一道內高光 → 有厚度，不是色塊
 *  3. 底部一道極淡暗邊 → 藥丸是浮在玻璃上，不是貼上去（不用 shadow，那會留白框）
 *  4. 疊一抹極淡的主色暈染 —— 珍珠上的那點色偏，讓它「不白到死」但不變紫
 *
 * 呼叫端只給形狀與尺寸，顏色禁自訂（色票在 theme/Color.kt）。
 */
@Composable
fun Modifier.glassSelectionPill(
    shape: Shape = CircleShape
): Modifier {
    // 珍珠色由目前的重點色現場推導，不再用固定薰衣草常數：
    // 使用者換主題色時，選中藥丸必須跟著換，否則會留下舊紫。
    val top = com.vic.inkflow.ui.theme.accentPillTop(MaterialTheme.colorScheme.primary)
    val bottom = com.vic.inkflow.ui.theme.accentPillBottom(MaterialTheme.colorScheme.primary)
    return this
    .background(
        // 上層＝珍珠白；中段混入極淡主色（飽和低到看不出是紫，只覺得「有色」）
        brush = Brush.verticalGradient(
            colorStops = arrayOf(
                0f to top,
                0.42f to top,
                1f to bottom
            )
        ),
        shape = shape
    )
    // 頂端內高光：一道極細的亮線，做出「上表面反光」（珍珠感的來源）
    .border(
        border = BorderStroke(
            width = 0.75.dp,
            brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0f to com.vic.inkflow.ui.theme.GlassSelectionSheen,
                    0.35f to Color.Transparent,
                    0.82f to Color.Transparent,
                    1f to Color.Black.copy(alpha = 0.12f)
                )
            )
        ),
        shape = shape
    )
}

/**
 * 選中態外框（只畫框，不畫底）。
 * 給「本身有內容不能被蓋掉」的容器用，例如側欄的白紙縮圖：
 * 內容照舊可見，只在外圍加一圈與 [glassSelectionPill] 同語言的珍珠框。
 */
@Composable
fun Modifier.glassSelectionFrame(
    shape: Shape = ShapeMd,
    width: Dp = 1.5.dp
): Modifier {
    val top = com.vic.inkflow.ui.theme.accentPillTop(MaterialTheme.colorScheme.primary)
    val bottom = com.vic.inkflow.ui.theme.accentPillBottom(MaterialTheme.colorScheme.primary)
    return this.border(
        border = BorderStroke(
            width = width,
            brush = Brush.verticalGradient(
                colorStops = arrayOf(
                    0f to com.vic.inkflow.ui.theme.GlassSelectionSheen,
                    0.3f to top,
                    1f to bottom
                )
            )
        ),
        shape = shape
    )
}

/**
 * 全統一對話框殼（單一入口）：ui.window.Dialog（純視窗＋系統遮罩，零 M3）
 * ＋ 單一玻璃卡 ＋ GlassTextButton。
 *
 * 背底＝系統調光（跟以前 M3 框一模一樣：全屏稍微變暗＋框浮起），不另加模糊層。
 *
 * 殼內鐵律：單一背景層（卡是唯一底）、零 M3 widget（禁 Surface/TextButton/FilterChip）、
 * 禁第二層底（分區用分隔線＋字階，不疊 Surface）。要開對話框一律走這裡。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassDialog(
    onDismissRequest: () -> Unit,
    isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
    title: @Composable () -> Unit,
    text: (@Composable () -> Unit)? = null,
    confirmText: String,
    onConfirm: () -> Unit,
    confirmEnabled: Boolean = true,
    confirmColor: Color = Color.Unspecified,
    dismissText: String? = "取消",
    onDismissClick: () -> Unit = onDismissRequest,
    // 穿窗真玻璃：傳入背後蟳幕的 HazeState 即升 glassPanelDialog，不傳沿用 faux
    hazeState: HazeState? = null,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false)
) {
    GlassDialogFrame(
        onDismissRequest = onDismissRequest,
        isDark = isDark,
        hazeState = hazeState,
        title = title,
        text = text,
        properties = properties
    ) {
        if (dismissText != null) {
            GlassTextButton(text = dismissText, onClick = onDismissClick)
            Spacer(Modifier.width(8.dp))
        }
        GlassTextButton(
            text = confirmText,
            onClick = onConfirm,
            enabled = confirmEnabled,
            color = if (confirmColor == Color.Unspecified) MaterialTheme.colorScheme.primary else confirmColor
        )
    }
}

/** 按鈕列自訂版（選項清單／輸入框那種）：只借視窗＋模糊背底＋玻璃卡，按鈕自己排。 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun GlassDialogCustom(
    onDismissRequest: () -> Unit,
    isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f,
    title: @Composable () -> Unit,
    text: (@Composable () -> Unit)? = null,
    // 穿窗真玻璃：傳入背後蟳幕的 HazeState 即升 glassPanelDialog，不傳沿用 faux
    hazeState: HazeState? = null,
    properties: DialogProperties = DialogProperties(usePlatformDefaultWidth = false),
    buttons: @Composable RowScope.() -> Unit
) {
    GlassDialogFrame(
        onDismissRequest = onDismissRequest,
        isDark = isDark,
        hazeState = hazeState,
        title = title,
        text = text,
        properties = properties,
        buttons = buttons
    )
}

/**
 * 彈窗文字色：純黑。
 *
 * 灰字（[ColorScheme.onSurfaceVariant]）壓在玻璃上對比不穩：卡片透出白紙時還行，
 * 透出深色桌面那半邊整行幾乎消失（實機看過）。彈窗一律黑字。
 */
val GlassPopupTextColor: Color = Color.Black

/** 彈窗文字白暈的半徑（dp）：白色墊在字下面，黑字在任何底色上都讀得清。 */
val GlassTextGlowRadius: Dp = 4.dp

private fun TextStyle.withGlassGlow(shadow: Shadow): TextStyle = copy(shadow = shadow)

/**
 * 全套字階掛白暈。
 *
 * 為什麼要動字階而不是只給 LocalTextStyle：呼叫端幾乎都自己寫了
 * `style = MaterialTheme.typography.bodySmall`，Text 有 style 就不繼承 LocalTextStyle，
 * 逐個呼叫端補 shadow 一定漏（彈窗散在 app 與 shared 十幾處）。
 */
private fun Typography.withGlassGlow(shadow: Shadow): Typography = Typography(
    displayLarge = displayLarge.withGlassGlow(shadow),
    displayMedium = displayMedium.withGlassGlow(shadow),
    displaySmall = displaySmall.withGlassGlow(shadow),
    headlineLarge = headlineLarge.withGlassGlow(shadow),
    headlineMedium = headlineMedium.withGlassGlow(shadow),
    headlineSmall = headlineSmall.withGlassGlow(shadow),
    titleLarge = titleLarge.withGlassGlow(shadow),
    titleMedium = titleMedium.withGlassGlow(shadow),
    titleSmall = titleSmall.withGlassGlow(shadow),
    bodyLarge = bodyLarge.withGlassGlow(shadow),
    bodyMedium = bodyMedium.withGlassGlow(shadow),
    bodySmall = bodySmall.withGlassGlow(shadow),
    labelLarge = labelLarge.withGlassGlow(shadow),
    labelMedium = labelMedium.withGlassGlow(shadow),
    labelSmall = labelSmall.withGlassGlow(shadow)
)

/** 彈窗色票：只把兩個「字色」色票轉黑，主色／分隔線／錯誤色一律不動。 */
private fun ColorScheme.withBlackPopupText(): ColorScheme = copy(
    onSurface = GlassPopupTextColor,
    onSurfaceVariant = GlassPopupTextColor
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun GlassDialogFrame(
    onDismissRequest: () -> Unit,
    isDark: Boolean,
    hazeState: HazeState? = null,
    title: @Composable () -> Unit,
    text: (@Composable () -> Unit)?,
    properties: DialogProperties,
    buttons: @Composable RowScope.() -> Unit
) {
    // 注意：不用 M3 BasicAlertDialog——它在內容外再套 sizeIn(280..560dp) 的 Box，
    // 全屏層會被箍成 560dp 寬的豎帶（背景腰帶 bug）。ui.window.Dialog 是純視窗，無箍。
    Dialog(onDismissRequest = onDismissRequest, properties = properties) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .semantics { paneTitle = "對話框" },
            contentAlignment = Alignment.Center
        ) {
            // 背底＝系統調光＋這層補暗（單一數字調深淺）：全屏稍微變暗＋框浮起。
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .background(Color.Black.copy(alpha = 0.35f))
            )
            // 卡片自播 scale＋淡入（外層 AnimatedDialog 只剩純淡入，背底不再跟著縮放跳）。
            var cardShown by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) { cardShown = true }
            val cardScale by animateFloatAsState(
                targetValue = if (cardShown) 1f else 0.94f,
                animationSpec = tween(220),
                label = "DialogCardScale"
            )
            val cardAlpha by animateFloatAsState(
                targetValue = if (cardShown) 1f else 0f,
                animationSpec = tween(180),
                label = "DialogCardAlpha"
            )
            // 全殼唯一背景層：有 state 穿窗真玻璃，無 state 沿用 faux
            Column(
                modifier = Modifier
                    .padding(horizontal = 24.dp)
                    .widthIn(min = 280.dp, max = 560.dp)
                    .then(
                        if (hazeState != null) Modifier.glassPanel(hazeState, isDark, ShapeLg, input = HazeInput.Sources(hazeState))
                        else Modifier.fauxGlassPanel(isDark, ShapeLg)
                    )
                    .padding(24.dp)
                    .graphicsLayer {
                        scaleX = cardScale
                        scaleY = cardScale
                        alpha = cardAlpha
                    },
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // 彈窗文字統一配方：黑字＋白暈（唯一入口 [GlassPopupTextColor]／[GlassTextGlowRadius]）。
                // 這裡覆寫整個子樹的色票與字階，所以連「自己寫了 style/color 的 Text」也一起轉黑發光；
                // 標題／內文／按鈕全在這一層裡（按鈕的取消色 onSurfaceVariant 也一併轉黑）。
                val glowBlur = with(LocalDensity.current) { GlassTextGlowRadius.toPx() }
                val baseScheme = MaterialTheme.colorScheme
                val baseTypography = MaterialTheme.typography
                val popupScheme = remember(baseScheme) { baseScheme.withBlackPopupText() }
                val popupTypography = remember(baseTypography, glowBlur) {
                    baseTypography.withGlassGlow(Shadow(Color.White, Offset.Zero, glowBlur))
                }
                MaterialTheme(
                    colorScheme = popupScheme,
                    typography = popupTypography
                ) {
                    // M3 AlertDialog 同款字階：標題 headlineSmall、內文 bodyMedium，顏色一律黑。
                    CompositionLocalProvider(
                        LocalContentColor provides GlassPopupTextColor,
                        LocalTextStyle provides popupTypography.headlineSmall
                    ) { title() }
                    if (text != null) {
                        CompositionLocalProvider(
                            LocalContentColor provides GlassPopupTextColor,
                            LocalTextStyle provides popupTypography.bodyMedium
                        ) { text() }
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                        content = buttons
                    )
                }
            }
        }
    }
}

/** 分段選擇條：單顆玻璃槽＋選中藥丸＋按壓掃光，設定頁那種選項列走這裡，不單擺 chips。 */
@Composable
fun GlassSegmentedBar(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .fauxGlassPanel(isDark, CircleShape)
            .padding(4.dp),
        horizontalArrangement = Arrangement.spacedBy(4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        options.forEachIndexed { idx, label ->
            val selected = idx == selectedIndex
            val pillAlpha by animateFloatAsState(
                targetValue = if (selected) 1f else 0f,
                animationSpec = tween(180),
                label = "SegmentPill"
            )
            Box(
                modifier = Modifier
                    .weight(1f)
                    .clip(CircleShape)
                    .glassClickable(onClick = { onSelect(idx) }, shape = CircleShape)
                    .background(
                        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.28f * pillAlpha),
                        shape = CircleShape
                    )
                    .padding(vertical = 10.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelLarge,
                    color = if (selected) MaterialTheme.colorScheme.primary
                    else MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

/** 對話框選項丸（取代 M3 FilterChip）：選中靛底＋白字，未選中半透明＋主色字，零 M3 chrome。 */
@Composable
fun GlassOptionChip(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    isDark: Boolean = MaterialTheme.colorScheme.background.luminance() < 0.5f
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .glassClickable(onClick = onClick, shape = CircleShape)
            .background(
                color = if (selected) MaterialTheme.colorScheme.primary
                else (if (isDark) GlassVeilDark else GlassVeilLight),
                shape = CircleShape
            )
            .padding(horizontal = 14.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = if (selected) Color.White
            else glassContentColor(isDark)
        )
    }
}

/** 對話框按鈕：素字＋無漣漪点击，零 M3 chrome。長清單選項用 alignStart 撐滿整行。 */@Composable
fun GlassTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.primary,
    alignStart: Boolean = false
) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .glassClickable(onClick = onClick, shape = CircleShape, enabled = enabled)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = if (alignStart) Alignment.CenterStart else Alignment.Center
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelLarge,
            color = color.copy(alpha = if (enabled) 1f else 0.38f)
        )
    }
}
