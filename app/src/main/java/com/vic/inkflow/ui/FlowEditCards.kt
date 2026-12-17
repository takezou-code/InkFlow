package com.vic.inkflow.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * 逐段「搜尋／取代」提案卡。
 *
 * 為什麼不用整份 diff 視圖：模型只被要求回小片段，逐段卡片能讓使用者一眼看出
 * 「這一段要不要」，也才能在文件已改過時只跳過失敗的那幾段。
 *
 * 純顯示＋回呼，不碰文件；套用由外層呼叫 `window.inkApplyEdits`。
 */
@Composable
internal fun FlowEditProposal(
    blocks: List<FlowEditBlock>,
    docText: String,
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier,
    alreadyApplied: Boolean = false,
    onApply: (indices: List<Int>) -> Unit
) {
    var accepted by remember(blocks) { mutableStateOf(setOf<Int>()) }
    var rejected by remember(blocks) { mutableStateOf(setOf<Int>()) }

    val matches = remember(blocks, docText) {
        blocks.map { FlowEditBlocks.resolveMatch(docText, it.search) }
    }
    // 整份新增（search 留空）只允許一處；模型重複提案時只讓第一處可套用。
    val applicable = buildList {
        var wholeDocUsed = false
        for (index in blocks.indices) {
            val search = blocks[index].search
            if (search.isEmpty()) {
                if (docText.isBlank() && !wholeDocUsed) {
                    wholeDocUsed = true
                    add(index)
                }
            } else if (matches[index].kind == FlowEditBlocks.MatchKind.MATCH) {
                add(index)
            }
        }
    }
    val remaining = applicable.filter { it !in accepted }
    // 重新開啟後已套用過的提案不再允許套用；同一個 session 內已按過一次則可繼續處理其餘段落。
    val canApply = !alreadyApplied || accepted.isNotEmpty()

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = "編輯提案 ${blocks.size} 段",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                fontWeight = FontWeight.SemiBold
            )
            if (alreadyApplied) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "已套用過",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Spacer(Modifier.weight(1f))
            if (remaining.isNotEmpty() && canApply) {
                GlassTextButton(
                    text = "全部接受",
                    onClick = { onApply(remaining) },
                    color = MaterialTheme.colorScheme.primary
                )
            }
            if (accepted.size < blocks.size) {
                GlassTextButton(
                    text = "全部拒絕",
                    onClick = { rejected = blocks.indices.toSet() - accepted },
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        for (index in blocks.indices) {
            val block = blocks[index]
            val match = matches[index]
            val ok = index in applicable
            val isAccepted = index in accepted
            val isRejected = index in rejected

            val status = when {
                isAccepted -> "已接受"
                isRejected -> "已拒絕"
                block.search.isEmpty() && docText.isBlank() && ok -> "整份新增"
                block.search.isEmpty() && docText.isBlank() -> "重複的整份新增（略過）"
                block.search.isEmpty() -> "原文空白（文件不是空的）"
                match.kind == FlowEditBlocks.MatchKind.AMBIGUOUS -> "出現多次／比對不明確"
                match.kind != FlowEditBlocks.MatchKind.MATCH -> "找不到原文"
                match.tier == FlowEditBlocks.MatchTier.EXACT -> "找到 1 處"
                match.tier == FlowEditBlocks.MatchTier.NORMALIZED -> "找到 1 處（忽略空白差異）"
                else -> "近似比對（原文有出入）"
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(14.dp))
                    .background(
                        MaterialTheme.colorScheme.surface.copy(
                            alpha = if (isDarkTheme) 0.30f else 0.55f
                        )
                    )
                    .padding(10.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "第 ${index + 1} 段",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.width(8.dp))
                    Text(
                        text = status,
                        style = MaterialTheme.typography.labelSmall,
                        color = when {
                            isAccepted -> MaterialTheme.colorScheme.primary
                            isRejected || !ok -> MaterialTheme.colorScheme.error
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                    )
                    Spacer(Modifier.weight(1f))
                    if (!isAccepted && !isRejected) {
                        GlassTextButton(
                            text = "接受",
                            onClick = {
                                accepted = accepted + index
                                onApply(listOf(index))
                            },
                            enabled = ok && canApply,
                            color = MaterialTheme.colorScheme.primary
                        )
                        GlassTextButton(
                            text = "拒絕",
                            onClick = { rejected = rejected + index },
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (block.search.isNotEmpty()) {
                    CodeBlock(
                        label = "原文",
                        text = block.search,
                        background = if (isDarkTheme) {
                            MaterialTheme.colorScheme.error.copy(alpha = 0.18f)
                        } else {
                            MaterialTheme.colorScheme.error.copy(alpha = 0.10f)
                        }
                    )
                }
                CodeBlock(
                    label = if (block.replace.isEmpty()) "新文（刪除）" else "新文",
                    text = block.replace.ifEmpty { "（整段刪除）" },
                    background = if (isDarkTheme) {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
                    } else {
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.10f)
                    }
                )
                if (!ok && !isAccepted) {
                    Text(
                        text = "請 AI 引用更長的原文重試；這一段不會被套用。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.error
                    )
                }
            }
        }
    }
}

@Composable
private fun CodeBlock(label: String, text: String, background: androidx.compose.ui.graphics.Color) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 180.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(background)
                .padding(8.dp)
        ) {
            Text(
                text = text,
                style = MaterialTheme.typography.bodySmall.copy(
                    fontFamily = FontFamily.Monospace,
                    fontSize = 12.sp,
                    lineHeight = 16.sp
                ),
                color = MaterialTheme.colorScheme.onSurface,
                modifier = Modifier.verticalScroll(rememberScrollState())
            )
        }
    }
}
