package com.vic.inkflow.ui

// ── 套索氣泡：選取後的浮動工具列（提取/AI 解析/複製/刪除＋AI 快捷列） ──────
// 自 PageWorkspace 抽出（純搬家，行為零變化）：定位數學 + 送 AI 管線 + 按鈕列。
// Workspace 只留狀態（選取快照/isExtracting/泡泡尺寸）與一行呼叫。

import android.content.Context
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.core.tween
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.clickable
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.filled.AutoAwesome
import androidx.compose.material.icons.filled.ContentCopy
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.LibraryAdd
import androidx.compose.material.icons.filled.QuestionAnswer
import androidx.compose.material.icons.filled.Summarize
import androidx.compose.material.icons.filled.Translate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt
import com.vic.inkflow.util.DocTransform

internal object AiQuickPrompt {
    const val EXPLAIN = "解釋"
    const val SUMMARIZE = "總結"
    const val TRANSLATE = "翻譯"
}

/** 套索氣泡的圖示動作鈕：全自繪（Box + clickable），不用 TextButton。
 *  M3 TextButton 自帶 chrome 會在圖示列畫出一條銳利白帶（Bisect A/B 定案），故棄用。 */
@Composable
private fun SelectionBubbleAction(
    icon: ImageVector,
    label: String,
    enabled: Boolean,
    tint: Color = Color.Unspecified,
    isDark: Boolean = false,
    onClick: () -> Unit
) {
    // 紙上氣泡深淺跟主題走（之前寫死亮底，深色下是白底黑字，現對齊 bubbleGlass）
    val ink = when {
        tint != Color.Unspecified -> tint
        isDark -> Color(0xFFE2E8F0)
        else -> Color(0xFF1E293B)
    };
    Box(
        modifier = Modifier
            .clip(RoundedCornerShape(12.dp))
            .clickable(enabled = enabled, onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Icon(
                imageVector = icon,
                contentDescription = label,
                modifier = Modifier.size(20.dp),
                tint = if (enabled) ink else ink.copy(alpha = 0.38f)
            )
            Text(
                text = label,
                style = MaterialTheme.typography.labelSmall,
                color = if (enabled) MaterialTheme.colorScheme.primary
                        else MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
            )
        }
    }
}

private fun polygonBounds(points: List<Offset>): Rect? {
    if (points.isEmpty()) return null
    val minX = points.minOf { it.x }
    val minY = points.minOf { it.y }
    val maxX = points.maxOf { it.x }
    val maxY = points.maxOf { it.y }
    if (maxX <= minX || maxY <= minY) return null
    return Rect(minX, minY, maxX, maxY)
}

/**
 * 氣泡定位（pure）：以套索區為錨，優先貼在區上方、放不下改貼下方。
 * 全 px 進出，無 density 依賴。
 *
 * 座標系：回傳值是「item 座標系」offset（掛載點的 TopStart）。紙在 item 內有
 * 置中＋padding，紙左緣=item 座標 [paperOriginXPx]，寬 [itemWidthPx]——少補
 * 原點會整塊左偏（實測）。水平再鉗一道 [leftLimitPx]（item 座標）：AI 抽屜
 * 開著時泡泡的左緣不進抽屜右緣以左，待在抽屜右邊的紙面可見區、不被蓋住。
 */
internal fun bubbleTargetOffset(
    regionPolygon: List<Offset>,
    itemWidthPx: Int,
    bubbleWidthPx: Int,
    bubbleHeightPx: Int,
    aspect: Float,
    gapPx: Float,
    sidePaddingPx: Float,
    topSafePx: Float,
    modelW: Float,
    modelH: Float,
    paperOriginXPx: Float = 0f,
    leftLimitPx: Float = Float.MIN_VALUE
): IntOffset {
    val regionBounds = polygonBounds(regionPolygon)
    if (regionBounds == null || itemWidthPx <= 0 || modelW <= 0f || modelH <= 0f) {
        return IntOffset(0, 0)
    }
    val wF = itemWidthPx.toFloat()
    val hF = wF / aspect
    val sx = DocTransform.scaleX(wF, modelW)
    val sy = DocTransform.scaleY(hF, modelH)
    val left = regionBounds.left * sx
    val top = regionBounds.top * sy
    val right = regionBounds.right * sx
    val bottom = regionBounds.bottom * sy
    val cx = paperOriginXPx + (left + right) / 2f
    val bw = bubbleWidthPx.toFloat()
    val bh = bubbleHeightPx.toFloat()
    val aboveY = top - bh - gapPx
    val y = if (aboveY < topSafePx) bottom + gapPx else aboveY
    // 水平：左緣不進紙邊、也不進抽屜右緣以左（抽屜佔畫面左段，可見紙面在其右）；
    // 抽屜右緣若越過紙右界就退回紙右界（極端），不讓 coerceIn(min>max) 拋例外。
    val loX = paperOriginXPx + sidePaddingPx
    val hiX = maxOf(loX, paperOriginXPx + wF - sidePaddingPx - bw)
    val loEffX = minOf(maxOf(loX, leftLimitPx), hiX)
    val maxY = maxOf(topSafePx, hF - bh - topSafePx)
    return IntOffset(
        (cx - bw / 2f).coerceIn(loEffX, hiX).roundToInt(),
        y.coerceIn(topSafePx, maxY).roundToInt()
    )
}

// 提取等待門：insertBlankPage 是背景非同步（先寫檔、再移 DB、最後才刷新 pageCount），
// 立刻寫圖會跑在 PageOps.shift 之前、新圖被 +1 擠到錯頁。故等 pageCount+1 落定再寫
//（與 AiImportFlow.insertOnePageAfter 同模式；DB 移位發生在 pageCount 刷新之前）。
internal suspend fun awaitPageInserted(
    pageCount: StateFlow<Int>,
    before: Int,
    timeoutMs: Long = 30_000
): Boolean {
    if (pageCount.value == before + 1) return true
    return withTimeoutOrNull(timeoutMs) {
        pageCount.filter { it == before + 1 }.first()
        true
    } ?: false
}

// 圈選送 AI 共用管線：擷取套索區 → 分享檔 → FileProvider Uri → 交給 AI 面板（附可選快捷 prompt）。
internal fun sendRegionToAi(
    scope: CoroutineScope,
    pdfViewModel: PdfViewModel,
    viewModel: EditorViewModel,
    context: Context,
    onAiFileReady: (android.net.Uri, String?) -> Unit,
    isExtracting: Boolean,
    onExtractingChange: (Boolean) -> Unit,
    hasSelection: Boolean,
    hasRegionSnapshot: Boolean,
    prompt: String?,
    pageIdx: Int
) {
    // AI/提取只看 region：空白區無墨照樣能送 PDF 底圖去解析。
    if (isExtracting || !hasRegionSnapshot) return
    onExtractingChange(true)
    scope.launch {
        try {
            val sourceBitmap = withTimeoutOrNull(1200) {
                pdfViewModel.getPageBitmap(pageIdx).filterNotNull().first()
            } ?: pdfViewModel.getPageBitmap(pageIdx).value

            val file = viewModel.extractRegionToShareFile(
                context = context,
                sourcePageIndex = pageIdx,
                pdfPageBitmap = sourceBitmap
            )
            if (file != null) {
                val fileUri = androidx.core.content.FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    file
                )
                onAiFileReady(fileUri, prompt)
            }
        } finally {
            onExtractingChange(false)
        }
    }
}

@Composable
internal fun LassoBubble(
    visible: Boolean,
    modifier: Modifier = Modifier,
    onSizeChanged: (IntSize) -> Unit,
    hasSelection: Boolean,
    hasEditableSelection: Boolean,
    hasRegionSnapshot: Boolean,
    isExtracting: Boolean,
    onExtractingChange: (Boolean) -> Unit,
    viewModel: EditorViewModel,
    pdfViewModel: PdfViewModel,
    documentUri: String,
    onAiFileReady: (android.net.Uri, String?) -> Unit,
    isDark: Boolean = false
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    androidx.compose.animation.AnimatedVisibility(
        visible = visible,
        modifier = modifier,
        enter = fadeIn(animationSpec = tween(180)) +
            slideInVertically(
                animationSpec = tween(220, easing = androidx.compose.animation.core.FastOutSlowInEasing),
                initialOffsetY = { it / 2 }
            ),
        exit = fadeOut(animationSpec = tween(140)) +
            slideOutVertically(
                animationSpec = tween(160, easing = androidx.compose.animation.core.FastOutLinearInEasing),
                targetOffsetY = { it / 3 }
            )
    ) {
        // 最終版：Box + 自繪毛玻璃 + 自繪按鈕，零 M3 Surface/TextButton（白帶兇手，已定案棄用）。
        // 陰影用 graphicsLayer 打（不經過 Surface，避免 tonal/shadow 附帶圖層）。
        Box(
            modifier = Modifier
                .graphicsLayer {
                    shadowElevation = with(density) { 8.dp.toPx() }
                    shape = RoundedCornerShape(22.dp)
                    clip = false
                }
                .bubbleGlass(isDark, RoundedCornerShape(22.dp))
                .onSizeChanged { onSizeChanged(it) }
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    SelectionBubbleAction(
                        icon = Icons.Filled.LibraryAdd,
                        label = "提取",
                        isDark = isDark,
                        enabled = !isExtracting && hasRegionSnapshot,
                        onClick = {
                            if (isExtracting || !hasRegionSnapshot) return@SelectionBubbleAction
                            // 插頁同一時間只接受一頁（進行中直接丟棄）：先擋，避免開頁被丟棄後圖還寫到舊頁。
                            if (pdfViewModel.isPageOperationInProgress.value) {
                                android.widget.Toast.makeText(
                                    context, "頁面操作進行中，請稍後再試",
                                    android.widget.Toast.LENGTH_SHORT
                                ).show()
                                return@SelectionBubbleAction
                            }
                            onExtractingChange(true)
                            scope.launch {
                                try {
                                    // 提取源 = 選取歸屬紙（全活頁下未必是作用頁）
                                    val sourcePageIndex = viewModel.selectionRegionPage()
                                    val sourceBitmap = withTimeoutOrNull(1200) {
                                        pdfViewModel.getPageBitmap(sourcePageIndex)
                                            .filterNotNull()
                                            .first()
                                    } ?: pdfViewModel.getPageBitmap(sourcePageIndex).value

                                    val newPageIndex = sourcePageIndex + 1
                                    // R2：插頁是結構操作，先清棧（後面頁號全移位，舊復原格會錯位）。
                                    viewModel.clearUndoStacks()
                                    val countBefore = pdfViewModel.pageCount.value
                                    pdfViewModel.insertBlankPage(
                                        context, documentUri, sourcePageIndex,
                                        pageWidthPt = viewModel.modelWidth,
                                        pageHeightPt = viewModel.modelHeight
                                    )

                                    // 錯頁根因：insertBlankPage 回傳時 DB 移位還沒跑，
                                    // 此時寫圖會被後到的 shiftPageIndicesUp(+1) 擠到下一頁。
                                    // 等 pageCount+1 落定（DB 移位在前、刷新在後）再寫圖。
                                    if (!awaitPageInserted(pdfViewModel.pageCount, countBefore)) {
                                        android.widget.Toast.makeText(
                                            context, "開新頁失敗，請稍後再試",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                        return@launch
                                    }

                                    val ok = viewModel.extractRegionToNewPage(
                                        context = context,
                                        sourcePageIndex = sourcePageIndex,
                                        targetPageIndex = newPageIndex,
                                        pdfPageBitmap = sourceBitmap
                                    )
                                    if (!ok) {
                                        // P0：渲染失敗時收掉剛建的空白頁，不留孤兒頁；給提示。
                                        pdfViewModel.deletePages(documentUri, listOf(newPageIndex))
                                        android.widget.Toast.makeText(
                                            context, "提取失敗：畫面尚未就緒，請稍後再試",
                                            android.widget.Toast.LENGTH_SHORT
                                        ).show()
                                    }
                                } finally {
                                    onExtractingChange(false)
                                }
                            }
                        }
                    )
                    SelectionBubbleAction(
                        icon = Icons.Filled.AutoAwesome,
                        label = "AI 解析",
                        isDark = isDark,
                        enabled = !isExtracting && hasRegionSnapshot,
                        // P0：用選取歸屬紙（同提取/快捷列），之前誤用作用頁，跨頁選取會送錯圖。
                        onClick = {
                            sendRegionToAi(
                                scope, pdfViewModel, viewModel, context, onAiFileReady,
                                isExtracting, onExtractingChange, hasSelection, hasRegionSnapshot,
                                null, viewModel.selectionRegionPage()
                            )
                        }
                    )
                    SelectionBubbleAction(
                        icon = Icons.Filled.ContentCopy,
                        label = "複製",
                        isDark = isDark,
                        // 有筆跡／文字 → 原地複製；只有 PDF 圈選區 → 截圖成圖片並選取。
                        enabled = !isExtracting && (hasEditableSelection || hasRegionSnapshot),
                        onClick = {
                            if (isExtracting) return@SelectionBubbleAction
                            when {
                                hasEditableSelection -> viewModel.copySelectionInPlace()
                                hasRegionSnapshot -> {
                                    onExtractingChange(true)
                                    scope.launch {
                                        try {
                                            // 截圖源 = 選取歸屬紙（同提取／AI）。
                                            val sourcePageIndex = viewModel.selectionRegionPage()
                                            val sourceBitmap = withTimeoutOrNull(1200) {
                                                pdfViewModel.getPageBitmap(sourcePageIndex)
                                                    .filterNotNull()
                                                    .first()
                                            } ?: pdfViewModel.getPageBitmap(sourcePageIndex).value
                                            val ok = viewModel.copyRegionToImageInPlace(
                                                context = context,
                                                sourcePageIndex = sourcePageIndex,
                                                pdfPageBitmap = sourceBitmap
                                            )
                                            android.widget.Toast.makeText(
                                                context,
                                                if (ok) "已複製為圖片，可直接拖曳"
                                                else "複製失敗：畫面尚未就緒，請稍後再試",
                                                android.widget.Toast.LENGTH_SHORT
                                            ).show()
                                        } finally {
                                            onExtractingChange(false)
                                        }
                                    }
                                }
                            }
                        }
                    )
                    SelectionBubbleAction(
                        icon = Icons.Filled.DeleteOutline,
                        label = "刪除",
                        isDark = isDark,
                        enabled = hasEditableSelection,
                        tint = if (hasEditableSelection) MaterialTheme.colorScheme.error else Color.Unspecified,
                        onClick = {
                            if (!hasEditableSelection) return@SelectionBubbleAction
                            viewModel.deleteSelection()
                        }
                    )
                    Box(
                        modifier = Modifier
                            .size(24.dp)
                            .clip(CircleShape)
                            .clickable { viewModel.clearSelection() },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            Icons.Outlined.Close,
                            contentDescription = "取消選取",
                            modifier = Modifier.size(16.dp),
                            tint = if (isDark) Color(0xFFE2E8F0) else Color(0xFF1E293B)
                        )
                    }
                } // 氣泡第一排
                // 快捷指令第二排：有圈選區就出現（空白區也出），按下後送圖 + prompt 自動送出
                if (hasRegionSnapshot) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(2.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        SelectionBubbleAction(
                            icon = Icons.Filled.QuestionAnswer,
                            label = "解釋",
                            isDark = isDark,
                            enabled = !isExtracting,
                            onClick = {
                                sendRegionToAi(
                                    scope, pdfViewModel, viewModel, context, onAiFileReady,
                                    isExtracting, onExtractingChange, hasSelection, hasRegionSnapshot,
                                    AiQuickPrompt.EXPLAIN, viewModel.selectionRegionPage()
                                )
                            }
                        )
                        SelectionBubbleAction(
                            icon = Icons.Filled.Summarize,
                            label = "總結",
                            isDark = isDark,
                            enabled = !isExtracting,
                            onClick = {
                                sendRegionToAi(
                                    scope, pdfViewModel, viewModel, context, onAiFileReady,
                                    isExtracting, onExtractingChange, hasSelection, hasRegionSnapshot,
                                    AiQuickPrompt.SUMMARIZE, viewModel.selectionRegionPage()
                                )
                            }
                        )
                        SelectionBubbleAction(
                            icon = Icons.Filled.Translate,
                            label = "翻譯",
                            isDark = isDark,
                            enabled = !isExtracting,
                            onClick = {
                                sendRegionToAi(
                                    scope, pdfViewModel, viewModel, context, onAiFileReady,
                                    isExtracting, onExtractingChange, hasSelection, hasRegionSnapshot,
                                    AiQuickPrompt.TRANSLATE, viewModel.selectionRegionPage()
                                )
                            }
                        )
                    }
                }
            }
        }
    }
}
