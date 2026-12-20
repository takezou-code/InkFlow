package com.vic.inkflow.ui

import android.graphics.Bitmap
import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint
import android.graphics.Typeface
import android.text.Layout
import android.text.StaticLayout
import android.text.TextPaint
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.MoreVert
import androidx.compose.material.icons.outlined.Star
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.produceState
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vic.inkflow.data.FlowDocumentEntity
import com.vic.inkflow.data.Folder
import com.vic.inkflow.data.repository.RoomFlowDocumentRepository
import com.vic.inkflow.ui.theme.BrandAmber
import com.vic.inkflow.ui.theme.ShapeLg
import com.vic.inkflow.ui.theme.ShapeMd
import com.vic.inkflow.ui.theme.ShapeSm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 書庫的 Flow 文件區塊：水平卡片列。
 *
 * `docs` 由呼叫端提供（Home = 全部存活；收藏 = isFavorite 篩選後），元件本身只負責
 * 搜尋過濾與操作 UI，不再自己 collect——這樣同一個元件能同時服務首頁與收藏頁。
 *
 * - 卡片點擊 → onOpen(id)（導航 `flow/{id}`）
 * - 星號 → 收藏／取消收藏（`is_favorite`，與 PDF 同一個收藏頁籤）
 * - ⋮ → 移動到專案／資料夾 / 重新命名 / 移入垃圾桶（墓碑軟刪除；筆跡保留到永久刪除）
 * - 空狀態：一張「新建 Flow 文件」鬼影卡 → onCreate()
 */
@Composable
internal fun FlowLibrarySection(
    repository: RoomFlowDocumentRepository,
    isDarkTheme: Boolean,
    availableFolders: List<Folder> = emptyList(),
    query: String = "",
    docs: List<FlowDocumentEntity> = emptyList(),
    showCreate: Boolean = true,
    onOpen: (String) -> Unit,
    onCreate: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val normalizedQuery = query.trim()
    val visibleDocs = remember(docs, normalizedQuery) {
        if (normalizedQuery.isEmpty()) docs
        else docs.filter { it.title.contains(normalizedQuery, ignoreCase = true) }
    }
    // 搜尋中且沒有命中 → 整區不出現，讓「查無結果」留給主畫面。
    if (normalizedQuery.isNotEmpty() && visibleDocs.isEmpty()) return
    // 收藏頁等「不顯示新增卡」的場合，空清單就不留一個空標題。
    if (!showCreate && visibleDocs.isEmpty()) return

    Column(modifier = modifier.fillMaxWidth().padding(bottom = 10.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "Flow 文件",
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.weight(1f))
            if (showCreate && onCreate != null) {
                Text(
                    text = "新增",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .clip(ShapeMd)
                        .glassClickable(onClick = onCreate, shape = ShapeMd)
                        .padding(horizontal = 10.dp, vertical = 6.dp)
                )
            }
        }

        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(horizontal = 4.dp)
        ) {
            if (visibleDocs.isEmpty()) {
                if (showCreate && onCreate != null) {
                    item {
                        Box(
                            modifier = Modifier
                                .width(150.dp)
                                .heightIn(min = 96.dp)
                                .border(
                                    width = 1.dp,
                                    color = MaterialTheme.colorScheme.outline.copy(alpha = 0.5f),
                                    shape = ShapeLg
                                )
                                .clip(ShapeLg)
                                .glassClickable(onClick = onCreate, shape = ShapeLg)
                                .padding(14.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                                Icon(
                                    Icons.Outlined.Add,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(22.dp)
                                )
                                Spacer(Modifier.size(6.dp))
                                Text(
                                    "新建 Flow 文件",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
            items(visibleDocs, key = { it.id }) { doc ->
                FlowDocCard(
                    doc = doc,
                    repository = repository,
                    availableFolders = availableFolders,
                    isDarkTheme = isDarkTheme,
                    onOpen = { onOpen(doc.id) }
                )
            }
        }
    }
}

@Composable
private fun FlowDocCard(
    doc: FlowDocumentEntity,
    repository: RoomFlowDocumentRepository,
    availableFolders: List<Folder>,
    isDarkTheme: Boolean,
    onOpen: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var showMenu by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showMove by remember { mutableStateOf(false) }
    var showTrash by remember { mutableStateOf(false) }
    var renameInput by remember(doc.title) { mutableStateOf(doc.title) }
    val dateFmt = remember { SimpleDateFormat("yyyy/MM/dd", Locale.getDefault()) }

    Box(
        modifier = Modifier
            .width(150.dp)
            .heightIn(min = 96.dp)
            .clip(ShapeLg)
            .fauxGlassPanel(isDarkTheme, ShapeLg)
            .glassClickable(onClick = onOpen, shape = ShapeLg)
            .padding(12.dp)
    ) {
        Column {
            Row(verticalAlignment = Alignment.Top) {
                Icon(
                    Icons.Outlined.Description,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp)
                )
                Spacer(Modifier.weight(1f))
                Icon(
                    Icons.Outlined.Star,
                    contentDescription = if (doc.isFavorite) "取消收藏" else "收藏",
                    tint = if (doc.isFavorite) BrandAmber else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                    modifier = Modifier
                        .size(28.dp)
                        .clip(ShapeMd)
                        .clickable {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    runCatching { repository.setFavorite(doc.id, !doc.isFavorite) }
                                }
                            }
                        }
                        .padding(4.dp)
                )
                Box {
                    Icon(
                        Icons.Outlined.MoreVert,
                        contentDescription = "更多操作",
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .size(28.dp)
                            .clip(ShapeMd)
                            .clickable(onClick = { showMenu = true })
                            .padding(4.dp)
                    )
                    GlassMenu(
                        expanded = showMenu,
                        onDismissRequest = { showMenu = false },
                        isDark = isDarkTheme
                    ) {
                        GlassMenuItem("移動到…", Icons.Outlined.Folder, isDarkTheme) {
                            showMenu = false
                            showMove = true
                        }
                        GlassMenuItem("重新命名", Icons.Outlined.Edit, isDarkTheme) {
                            showMenu = false
                            showRename = true
                        }
                        GlassMenuItem("移入垃圾桶", Icons.Outlined.DeleteOutline, isDarkTheme) {
                            showMenu = false
                            showTrash = true
                        }
                    }
                }
            }
            Spacer(Modifier.size(8.dp))
            Text(
                text = doc.title.ifBlank { "未命名" },
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Spacer(Modifier.size(4.dp))
            Text(
                text = dateFmt.format(Date(doc.updatedAt)),
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }

    FlowDocDialogs(
        doc = doc,
        repository = repository,
        availableFolders = availableFolders,
        isDarkTheme = isDarkTheme,
        showRename = showRename,
        onDismissRename = { showRename = false },
        renameInput = renameInput,
        onRenameInputChange = { renameInput = it },
        showMove = showMove,
        onDismissMove = { showMove = false },
        showTrash = showTrash,
        onDismissTrash = { showTrash = false }
    )
}

/**
 * 專案／資料夾／垃圾桶用的列表列。與 PDF 的 [DocumentListRow] 同高同語言，
 * 但沒有封面縮圖（Flow 沒有頁面可截），改用文件圖示。
 */
@Composable
internal fun FlowDocListRow(
    doc: FlowDocumentEntity,
    repository: RoomFlowDocumentRepository,
    availableFolders: List<Folder>,
    isDarkTheme: Boolean,
    onOpen: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var showMenu by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showMove by remember { mutableStateOf(false) }
    var showTrash by remember { mutableStateOf(false) }
    var renameInput by remember(doc.title) { mutableStateOf(doc.title) }
    val dateStr = remember(doc.updatedAt) {
        SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()).format(Date(doc.updatedAt))
    }

    androidx.compose.material3.Surface(
        onClick = onOpen,
        modifier = Modifier
            .fillMaxWidth()
            .height(88.dp)
            .glassCardSurface(isDarkTheme, ShapeMd, null),
        shape = ShapeMd,
        color = Color.Transparent,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = null,
        shadowElevation = 0.dp
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .clip(ShapeSm)
                    .background(MaterialTheme.colorScheme.surfaceContainerLow),
                contentAlignment = Alignment.Center
            ) {
                val preview = rememberFlowPreview(doc.id, doc.markdown, doc.updatedAt)
                if (preview != null) {
                    Image(
                        bitmap = preview.asImageBitmap(),
                        contentDescription = "Flow",
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Icon(
                        Icons.Outlined.Description,
                        contentDescription = "Flow",
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(28.dp)
                    )
                }
            }
            Spacer(Modifier.width(16.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = doc.title.ifBlank { "未命名" },
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    Spacer(Modifier.width(6.dp))
                    FlowDocTypeBadge()
                }
                Spacer(Modifier.height(4.dp))
                Text(
                    text = dateStr,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            IconButton(
                onClick = {
                    scope.launch {
                        withContext(Dispatchers.IO) {
                            runCatching { repository.setFavorite(doc.id, !doc.isFavorite) }
                        }
                    }
                }
            ) {
                Icon(
                    Icons.Outlined.Star,
                    contentDescription = "Favorite",
                    tint = if (doc.isFavorite) BrandAmber else MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f)
                )
            }
            Box {
                IconButton(onClick = { showMenu = true }) {
                    Icon(Icons.Outlined.MoreVert, contentDescription = "More")
                }
                GlassMenu(
                    expanded = showMenu,
                    onDismissRequest = { showMenu = false },
                    isDark = isDarkTheme
                ) {
                    GlassMenuItem("移動到…", Icons.Outlined.Folder, isDarkTheme) {
                        showMenu = false
                        showMove = true
                    }
                    GlassMenuItem("重新命名", Icons.Outlined.Edit, isDarkTheme) {
                        showMenu = false
                        showRename = true
                    }
                    GlassMenuItem("移入垃圾桶", Icons.Outlined.DeleteOutline, isDarkTheme) {
                        showMenu = false
                        showTrash = true
                    }
                }
            }
        }
    }

    FlowDocDialogs(
        doc = doc,
        repository = repository,
        availableFolders = availableFolders,
        isDarkTheme = isDarkTheme,
        showRename = showRename,
        onDismissRename = { showRename = false },
        renameInput = renameInput,
        onRenameInputChange = { renameInput = it },
        showMove = showMove,
        onDismissMove = { showMove = false },
        showTrash = showTrash,
        onDismissTrash = { showTrash = false }
    )
}

/** 主畫面共存時的小標註：讓 Flow 與一般 PDF 看起來一致，只多一個小小標記。 */
@Composable
internal fun FlowDocTypeBadge(modifier: Modifier = Modifier) {
    androidx.compose.material3.Surface(
        modifier = modifier,
        shape = ShapeSm,
        color = MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
        contentColor = MaterialTheme.colorScheme.primary,
        border = androidx.compose.foundation.BorderStroke(
            1.dp,
            MaterialTheme.colorScheme.primary.copy(alpha = 0.18f)
        )
    ) {
        Text(
            text = "Flow",
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
            maxLines = 1
        )
    }
}

/**
 * 主畫面網格用的 Flow 卡：外殼/尺寸語言對齊 [DocumentCard]，只用圖示+小標註區分。
 */
@Composable
internal fun FlowDocGridCard(
    doc: FlowDocumentEntity,
    repository: RoomFlowDocumentRepository,
    availableFolders: List<Folder>,
    isDarkTheme: Boolean,
    onOpen: () -> Unit
) {
    val scope = rememberCoroutineScope()
    var showMenu by remember { mutableStateOf(false) }
    var showRename by remember { mutableStateOf(false) }
    var showMove by remember { mutableStateOf(false) }
    var showTrash by remember { mutableStateOf(false) }
    var renameInput by remember(doc.title) { mutableStateOf(doc.title) }
    val dateStr = remember(doc.updatedAt) {
        SimpleDateFormat("yyyy/MM/dd", Locale.getDefault()).format(Date(doc.updatedAt))
    }
    val cardInteractionSource = remember { MutableInteractionSource() }
    val cardCoverVeil = Color.White.copy(alpha = if (isDarkTheme) 0.10f else 0.35f)
    val favVeil = Color.White.copy(alpha = if (isDarkTheme) 0.18f else 0.55f)
    val cardModifier = Modifier
        .fillMaxWidth()
        .aspectRatio(0.85f)
        .glassCardSurface(isDarkTheme, ShapeLg, null)
        .glassSweep(cardInteractionSource, ShapeLg)

    androidx.compose.material3.Card(
        onClick = onOpen,
        modifier = cardModifier,
        shape = ShapeLg,
        colors = androidx.compose.material3.CardDefaults.cardColors(containerColor = Color.Transparent),
        border = null,
        elevation = androidx.compose.material3.CardDefaults.cardElevation(defaultElevation = 0.dp),
        interactionSource = cardInteractionSource
    ) {
        Column(modifier = Modifier.fillMaxSize().padding(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.6f)
                    .clip(ShapeMd)
                    .background(cardCoverVeil),
                contentAlignment = Alignment.Center
            ) {
                val preview = rememberFlowPreview(doc.id, doc.markdown, doc.updatedAt)
                if (preview != null) {
                    Image(
                        bitmap = preview.asImageBitmap(),
                        contentDescription = null,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Crop
                    )
                } else {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.06f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Description,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary.copy(alpha = 0.7f),
                            modifier = Modifier.size(48.dp)
                        )
                    }
                }
                Box(modifier = Modifier.align(Alignment.TopStart).padding(10.dp)) {
                    FlowDocTypeBadge()
                }
                Box(modifier = Modifier.align(Alignment.TopEnd).padding(16.dp)) {
                    androidx.compose.material3.IconButton(
                        onClick = {
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    runCatching { repository.setFavorite(doc.id, !doc.isFavorite) }
                                }
                            }
                        },
                        modifier = Modifier.size(32.dp).background(favVeil, CircleShape)
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Star,
                            contentDescription = "Favorite",
                            tint = if (doc.isFavorite) BrandAmber else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(0.4f)
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.Top
                ) {
                    Text(
                        text = doc.title.ifBlank { "未命名" },
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                    Box {
                        IconButton(onClick = { showMenu = true }, modifier = Modifier.size(24.dp)) {
                            Icon(Icons.Outlined.MoreVert, contentDescription = "More", modifier = Modifier.size(16.dp))
                        }
                        GlassMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false },
                            isDark = isDarkTheme
                        ) {
                            GlassMenuItem("移動到…", Icons.Outlined.Folder, isDarkTheme) {
                                showMenu = false
                                showMove = true
                            }
                            GlassMenuItem("重新命名", Icons.Outlined.Edit, isDarkTheme) {
                                showMenu = false
                                showRename = true
                            }
                            GlassMenuItem("移入垃圾桶", Icons.Outlined.DeleteOutline, isDarkTheme) {
                                showMenu = false
                                showTrash = true
                            }
                        }
                    }
                }
                Text(
                    text = dateStr,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }

    FlowDocDialogs(
        doc = doc,
        repository = repository,
        availableFolders = availableFolders,
        isDarkTheme = isDarkTheme,
        showRename = showRename,
        onDismissRename = { showRename = false },
        renameInput = renameInput,
        onRenameInputChange = { renameInput = it },
        showMove = showMove,
        onDismissMove = { showMove = false },
        showTrash = showTrash,
        onDismissTrash = { showTrash = false }
    )
}


/** Flow 文件預覽縮圖：把 markdown 純文字畫成小圖，給主畫面卡片用（不讀 WebView）。 */
@Composable
private fun rememberFlowPreview(flowId: String, markdown: String, updatedAt: Long): Bitmap? {
    val preview by produceState<Bitmap?>(initialValue = null, flowId, updatedAt, markdown) {
        // 縮圖只是裝飾：任何解析/繪圖失敗都回 null 顯示文件圖示，絕不能讓主畫面崩潰。
        value = withContext(Dispatchers.Default) {
            runCatching { renderFlowPreviewBitmap(markdown) }.getOrNull()
        }
    }
    return preview
}

private val flowCodeFenceRegex = Regex("```[\\s\\S]*?```")
private val flowImageRegex = Regex("!\\[[^\\]]*\\]\\([^)]*\\)")
private val flowLinkRegex = Regex("\\[([^\\]]*)\\]\\([^)]*\\)")
private val flowHeadingRegex = Regex("(?m)^#{1,6}\\s*")
private val flowMarkupCharsRegex = Regex("[*_~>#-]")
private val flowSpacesRegex = Regex("\\s+")

private fun renderFlowPreviewBitmap(markdown: String): Bitmap? {
    val text = markdown
        .replace(flowCodeFenceRegex, " ")
        .replace("`", "")
        .replace(flowImageRegex, " ")
        .replace(flowLinkRegex) { it.groupValues[1] }
        .replace(flowHeadingRegex, "")
        .replace(flowMarkupCharsRegex, " ")
        .replace(flowSpacesRegex, " ")
        .trim()
        .take(220)
    if (text.isBlank()) return null
    val w = 360
    val h = 480
    val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
    val canvas = AndroidCanvas(bitmap)
    canvas.drawColor(android.graphics.Color.parseColor("#FAFAF8"))
    val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
        color = android.graphics.Color.parseColor("#2B2B2B")
        textSize = 26f
        typeface = Typeface.create(Typeface.SERIF, Typeface.NORMAL)
    }
    val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, w - 48)
        .setAlignment(Layout.Alignment.ALIGN_NORMAL)
        .setLineSpacing(6f, 1f)
        .setMaxLines(14)
        .setEllipsize(android.text.TextUtils.TruncateAt.END)
        .build()
    canvas.save()
    canvas.translate(24f, 28f)
    layout.draw(canvas)
    canvas.restore()
    return bitmap
}

@Composable
private fun FlowDocDialogs(
    doc: FlowDocumentEntity,
    repository: RoomFlowDocumentRepository,
    availableFolders: List<Folder>,
    isDarkTheme: Boolean,
    showRename: Boolean,
    onDismissRename: () -> Unit,
    renameInput: String,
    onRenameInputChange: (String) -> Unit,
    showMove: Boolean,
    onDismissMove: () -> Unit,
    showTrash: Boolean,
    onDismissTrash: () -> Unit
) {
    val scope = rememberCoroutineScope()
    val folderChoices = remember(availableFolders) { buildFolderChoices(availableFolders) }

    AnimatedDialog(visible = showRename) {
        GlassDialogCustom(
            onDismissRequest = onDismissRename,
            isDark = isDarkTheme,
            title = { Text("重新命名") },
            text = {
                androidx.compose.material3.OutlinedTextField(
                    value = renameInput,
                    onValueChange = onRenameInputChange,
                    singleLine = true,
                    label = { Text("文件名稱") },
                    colors = glassFieldColors(isDarkTheme),
                    shape = ShapeLg,
                    modifier = Modifier.fillMaxWidth()
                )
            },
            buttons = {
                GlassTextButton(
                    text = "取消",
                    onClick = onDismissRename,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(Modifier.width(8.dp))
                GlassTextButton(
                    text = "確認",
                    onClick = {
                        onDismissRename()
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                runCatching { repository.rename(doc.id, renameInput) }
                            }
                        }
                    },
                    enabled = renameInput.isNotBlank()
                )
            }
        )
    }

    AnimatedDialog(visible = showMove) {
        GlassDialogCustom(
            onDismissRequest = onDismissMove,
            isDark = isDarkTheme,
            title = { Text("移動到專案或資料夾") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    GlassTextButton(
                        text = "設為未分類",
                        onClick = {
                            onDismissMove()
                            scope.launch {
                                withContext(Dispatchers.IO) {
                                    runCatching { repository.moveToFolder(doc.id, null) }
                                }
                            }
                        },
                        alignStart = true
                    )
                    if (folderChoices.isEmpty()) {
                        Text(
                            text = "尚未建立專案",
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        folderChoices.forEach { choice ->
                            GlassTextButton(
                                text = choice.displayLabel,
                                onClick = {
                                    onDismissMove()
                                    scope.launch {
                                        withContext(Dispatchers.IO) {
                                            runCatching { repository.moveToFolder(doc.id, choice.folder.id) }
                                        }
                                    }
                                },
                                alignStart = true,
                                modifier = Modifier.padding(start = (choice.depth.coerceAtMost(4) * 12).dp)
                            )
                        }
                    }
                }
            },
            buttons = {
                GlassTextButton(
                    text = "關閉",
                    onClick = onDismissMove,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        )
    }

    // 移入垃圾桶＝墓碑軟刪除；筆跡保留，永久刪除時才清。
    AnimatedDialog(visible = showTrash) {
        GlassDialog(
            onDismissRequest = onDismissTrash,
            isDark = isDarkTheme,
            title = { Text("移入垃圾桶") },
            text = {
                Text("「${doc.title.ifBlank { "未命名" }}」會移到垃圾桶，保留期內都能還原。")
            },
            confirmText = "移入垃圾桶",
            onConfirm = {
                onDismissTrash()
                scope.launch {
                    withContext(Dispatchers.IO) {
                        runCatching { repository.remove(doc.id) }
                    }
                }
            },
            confirmColor = MaterialTheme.colorScheme.error
        )
    }
}
