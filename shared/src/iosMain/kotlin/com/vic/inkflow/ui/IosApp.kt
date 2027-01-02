package com.vic.inkflow.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.vic.inkflow.data.store.DocumentRef
import com.vic.inkflow.data.store.DocumentSource
import com.vic.inkflow.data.store.IosDocumentSource
import com.vic.inkflow.ui.theme.DefaultAccentColor
import com.vic.inkflow.ui.theme.InkIcons
import com.vic.inkflow.ui.theme.InkDarkScheme
import com.vic.inkflow.ui.theme.InkLightScheme
import kotlinx.coroutines.launch

/**
 * InkFlow iOS — Milestone 1.
 *
 * The library is real: it lists the sandboxed [DocumentSource], creates new
 * notes, and opens any document (PDF or note) into the editor. PDF rendering
 * goes through [com.vic.inkflow.render.IosPdfEngine] (PDFKit).
 */
@Composable
fun InkFlowIosApp(source: DocumentSource = IosDocumentSource()) {
    val isDark = isSystemInDarkTheme()
    // The accent picker writes IosAiSettings.accent (a shared AccentPresets swatch).
    // inkColorScheme() is the one place the theme turns a dark flag + accent into
    // the Material colour scheme, so the "one accent variable" rule holds.
    val accent = IosAiSettings.accent
    val scheme = com.vic.inkflow.ui.theme.inkColorScheme(isDark, accent)
    MaterialTheme(
        colorScheme = scheme,
        typography = com.vic.inkflow.ui.theme.inkTypography(
            androidx.compose.ui.text.font.FontFamily.Default
        )
    ) {
        val scope = rememberCoroutineScope()
        val library = remember(source) { IosLibraryState(source, scope) }
        LaunchedEffect(source) { library.refresh() }

        var screen by remember { mutableStateOf<IosRoute>(IosRoute.Library) }
        val picker = remember(scope) {
            com.vic.inkflow.ios.IosImportPicker { url ->
                val name = url.lastPathComponent ?: "imported"
                val path = url.path ?: ""
                if (path.isNotEmpty()) library.importFrom(path, name)
            }
        }
        val palettes = IosAiSettings
        Box(Modifier.fillMaxSize()) {
            AuroraBackground(isDarkTheme = isDark, modifier = Modifier.fillMaxSize())
            val current = screen
            when (current) {
                is IosRoute.Sync -> IosSyncScreen(
                    isDark = isDark,
                    initialNoteUri = library.docs.firstOrNull()?.uri ?: "",
                    onBack = { screen = IosRoute.Library },
                    onPullStrokes = { h, p, k, remoteUri ->
                        scope.launch {
                            val client = com.vic.inkflow.sync.IosSyncClient(
                                host = h, port = p,
                                deviceId = "ios-${com.vic.inkflow.util.iosNowMillis()}",
                                psk = k
                            )
                            try {
                                if (!client.connect()) {
                                    library.setImportStatus("pull ink: handshake failed")
                                } else {
                                    val name = "pulled-${com.vic.inkflow.util.iosNowMillis()}.json"
                                    val count = com.vic.inkflow.sync.IosPull(client)
                                        .pullStrokesToNote(remoteUri, source, name)
                                    library.setImportStatus(
                                        if (count != null) {
                                            library.refresh()
                                            "pulled $count stroke(s) into $name"
                                        } else "pull ink failed"
                                    )
                                }
                            } finally {
                                client.close()
                            }
                        }
                    },
                    onPushNote = { h, p, k, uri ->
                        scope.launch {
                            val r = pushNoteToServer(source, h, p, k, uri)
                            library.setImportStatus(r)
                        }
                    },
                    onPullDoc = { h, p, k, remoteUri ->
                        scope.launch {
                            val client = com.vic.inkflow.sync.IosSyncClient(
                                host = h, port = p,
                                deviceId = "ios-${com.vic.inkflow.util.iosNowMillis()}",
                                psk = k
                            )
                            try {
                                if (!client.connect()) {
                                    library.setImportStatus("pull: handshake failed")
                                } else {
                                    val name = remoteUri.substringAfterLast('/').ifBlank { "pulled.pdf" }
                                    val local = com.vic.inkflow.sync.IosPull(client).pullDocument(remoteUri, source, name)
                                    library.setImportStatus(
                                        if (local != null) {
                                            library.refresh()
                                            "pulled $name"
                                        } else "pull failed"
                                    )
                                }
                            } finally {
                                client.close()
                            }
                        }
                    }
                )

                is IosRoute.Ai -> IosAiScreen(
                    isDark = isDark,
                    onBack = { screen = IosRoute.Library },
                    noteUri = library.docs.firstOrNull()?.uri,
                    source = source
                )

                is IosRoute.Settings -> IosSettingsScreen(
                    isDark = isDark,
                    source = source,
                    onBack = { screen = IosRoute.Library }
                )

                else -> {
                    val doc = (current as? IosRoute.Editor)?.doc
                    if (doc == null) {
                        IosLibraryScreen(
                            isDark = isDark,
                            docs = library.docs,
                            error = library.error,
                            status = library.status,
                            onNew = { library.newDocument() },
                            onImport = { picker.present() },
                            onSync = { screen = IosRoute.Sync },
                            onAi = { screen = IosRoute.Ai },
                            onSettings = { screen = IosRoute.Settings },
                            onRefresh = { library.refresh() },
                            onOpen = { screen = IosRoute.Editor(it) },
                            onDelete = { library.delete(it) },
                            onRename = { d, n -> library.rename(d, n) }
                        )
                    } else {
                        IosEditorScreen(
                            isDark = isDark,
                            doc = doc,
                            source = source,
                            onBack = { screen = IosRoute.Library }
                        )
                    }
                }
            }
        }
    }
}

/** Tiny navigation graph for the iOS shell (no navigation-compose dependency). */
sealed interface IosRoute {
    data object Library : IosRoute
    data object Sync : IosRoute
    data object Ai : IosRoute
    data object Settings : IosRoute
    data class Editor(val doc: DocumentRef) : IosRoute
}

// ---------------------------------------------------------------------------
// Library
// ---------------------------------------------------------------------------

@Composable
private fun IosLibraryScreen(
    isDark: Boolean,
    docs: List<DocumentRef>,
    error: String?,
    status: String?,
    onNew: () -> Unit,
    onImport: () -> Unit,
    onSync: () -> Unit,
    onAi: () -> Unit,
    onSettings: () -> Unit,
    onRefresh: () -> Unit,
    onOpen: (DocumentRef) -> Unit,
    onDelete: (DocumentRef) -> Unit = {},
    onRename: (DocumentRef, String) -> Unit = { _, _ -> }
) {
    val contentColor = glassContentColor(isDark)
    var query by remember { mutableStateOf("") }
    var grid by remember { mutableStateOf(false) }
    var renaming by remember { mutableStateOf<DocumentRef?>(null) }
    var renameText by remember { mutableStateOf("") }
    var pendingDelete by remember { mutableStateOf<DocumentRef?>(null) }
    val filtered = docs.filter { it.displayName.contains(query, ignoreCase = true) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        LibraryHeader(
            isDark = isDark,
            contentColor = contentColor,
            query = query,
            onQueryChange = { query = it },
            grid = grid,
            onToggleGrid = { grid = !grid },
            count = docs.size,
            onSync = onSync,
            onAi = onAi,
            onSettings = onSettings,
            onRefresh = onRefresh,
            onNew = onNew,
            onImport = onImport
        )

        if (error != null) {
            Text(error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
        }
        if (status != null) {
            Text(status, color = contentColor.copy(alpha = 0.8f), fontSize = 12.sp)
        }

        if (filtered.isEmpty()) {
            EmptyLibrary(isDark = isDark, contentColor = contentColor, hasQuery = query.isNotBlank(), onNew = onNew)
        } else if (grid) {
            androidx.compose.foundation.lazy.grid.LazyVerticalGrid(
                columns = androidx.compose.foundation.lazy.grid.GridCells.Fixed(2),
                modifier = Modifier
                    .fillMaxSize()
                    .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(22.dp)),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                items(filtered.size, key = { filtered[it].uri }) { idx ->
                    val doc = filtered[idx]
                    DocCard(
                        doc = doc,
                        isDark = isDark,
                        contentColor = contentColor,
                        onOpen = { onOpen(doc) },
                        onRename = { renaming = doc; renameText = doc.displayName },
                        onDelete = { pendingDelete = doc },
                                    )
                }
            }
        } else {
            androidx.compose.foundation.lazy.LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(22.dp)),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered.size, key = { filtered[it].uri }) { idx ->
                    val doc = filtered[idx]
                    DocRow(
                        doc = doc,
                        isDark = isDark,
                        contentColor = contentColor,
                        onOpen = { onOpen(doc) },
                        onRename = { renaming = doc; renameText = doc.displayName },
                        onDelete = { pendingDelete = doc },
                                    )
                }
            }
        }
    }

    // Rename dialog (shared three-piece dialog set)
    renaming?.let { doc ->
        GlassDialog(
            onDismissRequest = { renaming = null },
            isDark = isDark,
            title = { Text(IosStrings.rename, color = contentColor, fontSize = 17.sp, fontWeight = FontWeight.Medium) },
            text = {
                androidx.compose.foundation.text.BasicTextField(
                    value = renameText,
                    onValueChange = { renameText = it },
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = contentColor, fontSize = 15.sp),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp)
                )
            },
            confirmText = IosStrings.renameSave,
            onConfirm = {
                if (renameText.isNotBlank()) onRename(doc, renameText.trim())
                renaming = null
            },
            dismissText = IosStrings.renameCancel
        )
    }

    pendingDelete?.let { doc ->
        GlassDialog(
            onDismissRequest = { pendingDelete = null },
            isDark = isDark,
            title = { Text(IosStrings.deleteTitleFor(doc.displayName), color = contentColor, fontSize = 17.sp, fontWeight = FontWeight.Medium) },
            text = { Text(IosStrings.deleteHint, color = contentColor.copy(alpha = 0.7f), fontSize = 13.sp) },
            confirmText = IosStrings.delete,
            onConfirm = {
                onDelete(doc)
                pendingDelete = null
            },
            confirmColor = MaterialTheme.colorScheme.error,
            dismissText = IosStrings.renameCancel
        )
    }
}

@Composable
private fun LibraryHeader(
    isDark: Boolean,
    contentColor: Color,
    query: String,
    onQueryChange: (String) -> Unit,
    grid: Boolean,
    onToggleGrid: () -> Unit,
    count: Int,
    onSync: () -> Unit,
    onAi: () -> Unit,
    onSettings: () -> Unit,
    onRefresh: () -> Unit,
    onNew: () -> Unit,
    onImport: () -> Unit
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(26.dp))
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(IosStrings.library, color = contentColor, fontSize = 24.sp, fontWeight = FontWeight.SemiBold)
                Text(
                    text = "$count ${IosStrings.docCount}",
                    color = contentColor.copy(alpha = 0.55f),
                    fontSize = 12.sp
                )
            }
            HeaderButton(grid, isDark, contentColor, InkIcons.Refresh, IosStrings.refresh, onRefresh)
            HeaderButton(false, isDark, contentColor, InkIcons.Sync, IosStrings.sync, onSync)
            HeaderButton(false, isDark, contentColor, InkIcons.Sparkle, IosStrings.ai, onAi)
            HeaderButton(false, isDark, contentColor, InkIcons.Settings, IosStrings.settings, onSettings)
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(14.dp))
                    .padding(horizontal = 10.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(InkIcons.Search, contentDescription = IosStrings.search, tint = contentColor.copy(alpha = 0.5f), modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                androidx.compose.foundation.text.BasicTextField(
                    value = query,
                    onValueChange = onQueryChange,
                    singleLine = true,
                    textStyle = androidx.compose.ui.text.TextStyle(color = contentColor, fontSize = 14.sp),
                    modifier = Modifier.weight(1f)
                )
                if (query.isNotBlank()) {
                    Icon(
                        InkIcons.Close,
                        contentDescription = IosStrings.search,
                        tint = contentColor.copy(alpha = 0.6f),
                        modifier = Modifier
                            .size(18.dp)
                            .glassClickable(onClick = { onQueryChange("") }, shape = RoundedCornerShape(8.dp))
                    )
                }
            }
            Spacer(Modifier.width(6.dp))
            Box(
                modifier = Modifier
                    .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(14.dp))
                    .glassClickable(onClick = onToggleGrid, shape = RoundedCornerShape(14.dp))
                    .padding(horizontal = 12.dp, vertical = 8.dp)
            ) {
                Text(if (grid) IosStrings.list else IosStrings.grid, color = contentColor, fontSize = 13.sp)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LibraryPill(IosStrings.newNote, isDark, contentColor, Modifier.weight(1f), onNew, InkIcons.Plus)
            LibraryPill(IosStrings.importLabel, isDark, contentColor, Modifier.weight(1f), onImport, InkIcons.Download)
        }
    }
}

@Composable
private fun HeaderButton(
    active: Boolean,
    isDark: Boolean,
    contentColor: Color,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    onClick: () -> Unit
) {
    Box(
        modifier = Modifier
            .padding(start = 6.dp)
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(12.dp))
            .glassClickable(onClick = onClick, shape = RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (active) MaterialTheme.colorScheme.primary else contentColor,
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun EmptyLibrary(isDark: Boolean, contentColor: Color, hasQuery: Boolean, onNew: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(22.dp))
            .padding(24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Icon(InkIcons.Note, contentDescription = null, tint = contentColor.copy(alpha = 0.4f), modifier = Modifier.size(44.dp))
        Text(
            text = if (hasQuery) IosStrings.emptySearch else IosStrings.emptyTitle,
            color = contentColor,
            fontSize = 16.sp,
            fontWeight = FontWeight.Medium
        )
        Text(
            text = if (hasQuery) IosStrings.emptySearchHint else IosStrings.emptyHint,
            color = contentColor.copy(alpha = 0.6f),
            fontSize = 13.sp
        )
        if (!hasQuery) {
            LibraryPill(IosStrings.newNote, isDark, contentColor, Modifier, onNew, InkIcons.Plus)
        }
    }
}

@Composable
private fun DocRow(
    doc: DocumentRef,
    isDark: Boolean,
    contentColor: Color,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(16.dp))
            .glassClickable(onClick = onOpen, shape = RoundedCornerShape(16.dp))
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        val isPdf = doc.uri.endsWith(".pdf", ignoreCase = true)
        Icon(
            if (isPdf) InkIcons.Page else InkIcons.Note,
            contentDescription = null,
            tint = contentColor,
            modifier = Modifier.size(20.dp)
        )
        Spacer(Modifier.width(10.dp))
        Column(Modifier.weight(1f)) {
            Text(doc.displayName, color = contentColor, fontSize = 15.sp, fontWeight = FontWeight.Medium)
            Text(
                text = doc.metaLine(),
                color = contentColor.copy(alpha = 0.5f),
                fontSize = 12.sp
            )
        }
        Icon(
            InkIcons.Pen,
            contentDescription = IosStrings.rename,
            tint = contentColor.copy(alpha = 0.6f),
            modifier = Modifier
                .size(18.dp)
                .padding(start = 4.dp)
                .glassClickable(onClick = onRename, shape = RoundedCornerShape(8.dp))
        )
        Icon(
            InkIcons.Trash,
            contentDescription = IosStrings.delete,
            tint = contentColor.copy(alpha = 0.6f),
            modifier = Modifier
                .size(18.dp)
                .padding(start = 4.dp)
                .glassClickable(onClick = onDelete, shape = RoundedCornerShape(8.dp))
        )
        Icon(
            InkIcons.ChevronRight,
            contentDescription = null,
            tint = contentColor.copy(alpha = 0.4f),
            modifier = Modifier.size(20.dp)
        )
    }
}

@Composable
private fun DocCard(
    doc: DocumentRef,
    isDark: Boolean,
    contentColor: Color,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(18.dp))
            .glassClickable(onClick = onOpen, shape = RoundedCornerShape(18.dp))
            .padding(12.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        val isPdf = doc.uri.endsWith(".pdf", ignoreCase = true)
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(84.dp)
                .background(
                    if (isPdf) Color(0xFFF1F5F9) else MaterialTheme.colorScheme.surfaceVariant,
                    RoundedCornerShape(12.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                if (isPdf) InkIcons.Page else InkIcons.Note,
                contentDescription = null,
                tint = if (isPdf) Color(0xFF334155) else contentColor,
                modifier = Modifier.size(34.dp)
            )
        }
        Text(doc.displayName, color = contentColor, fontSize = 14.sp, fontWeight = FontWeight.Medium, maxLines = 1)
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(doc.metaLine(), color = contentColor.copy(alpha = 0.5f), fontSize = 11.sp, modifier = Modifier.weight(1f))
            Icon(
                InkIcons.Pen,
                contentDescription = IosStrings.rename,
                tint = contentColor.copy(alpha = 0.6f),
                modifier = Modifier.size(16.dp).glassClickable(onClick = onRename, shape = RoundedCornerShape(8.dp))
            )
            Icon(
                InkIcons.Trash,
                contentDescription = IosStrings.delete,
                tint = contentColor.copy(alpha = 0.6f),
                modifier = Modifier.size(16.dp).padding(start = 4.dp).glassClickable(onClick = onDelete, shape = RoundedCornerShape(8.dp))
            )
        }
    }
}

private fun DocumentRef.metaLine(): String {
    val isPdf = uri.endsWith(".pdf", ignoreCase = true)
    val type = if (isPdf) IosStrings.pdf else IosStrings.note
    val size = sizeBytes?.takeIf { it > 0 }?.let { " · " + humanSize(it) } ?: ""
    return type + size
}

private fun humanSize(bytes: Long): String = when {
    bytes >= 1024 * 1024 -> (bytes / (1024 * 1024)).toString() + " " + IosStrings.sizeMb
    bytes >= 1024 -> (bytes / 1024).toString() + " " + IosStrings.sizeKb
    else -> "$bytes B"
}

@Composable
private fun LibraryPill(
    label: String,
    isDark: Boolean,
    contentColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
    icon: androidx.compose.ui.graphics.vector.ImageVector? = null
) {
    Box(
        modifier = modifier
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(14.dp))
            .glassClickable(onClick = onClick, shape = RoundedCornerShape(14.dp))
            .padding(horizontal = 12.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            if (icon != null) {
                Icon(icon, contentDescription = label, tint = contentColor, modifier = Modifier.size(17.dp))
            }
            Text(label, color = contentColor, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

// ---------------------------------------------------------------------------
// Editor (M1): note canvas + PDF page render (PDFKit)
// ---------------------------------------------------------------------------

// The palette comes from the shared design tokens (AGENTS rule 13: no brand literals).
// `MaterialTheme.colorScheme.primary` is read at composition time and added next.
private val BasePalette = com.vic.inkflow.ui.theme.DefaultInkPalette.map { Color(it) }

@Composable
private fun IosEditorScreen(
    isDark: Boolean,
    doc: DocumentRef,
    source: DocumentSource,
    onBack: () -> Unit
) {
    val contentColor = glassContentColor(isDark)
    val accent = MaterialTheme.colorScheme.primary
    val palette = remember(accent) { (BasePalette + accent).distinct() }
    var color by remember { mutableStateOf(palette[0]) }
    var strokeWidth by remember { mutableStateOf(4f) }
    var highlighter by remember { mutableStateOf(false) }
    var eraser by remember { mutableStateOf(false) }
    var zoom by remember { mutableStateOf(1f) }
    var panX by remember { mutableStateOf(0f) }
    var panY by remember { mutableStateOf(0f) }
    val scope = rememberCoroutineScope()
    val editorState = remember(doc.uri) { IosEditorState(source) }
    val strokes = remember { mutableStateListOf<IosStroke>() }
    val redoStack = remember { mutableStateListOf<IosStroke>() }
    val pages = remember { mutableStateMapOf<Int, List<IosStroke>>() }
    var pageIndex by remember { mutableStateOf(0) }
    var loaded by remember { mutableStateOf(false) }
    LaunchedEffect(doc.uri) {
        val all = editorState.loadAllPages(doc.uri)
        pages.clear()
        pages.putAll(all)
        if (pages.isEmpty()) pages[0] = emptyList()
        strokes.clear()
        strokes.addAll(pages[pageIndex] ?: emptyList())
        loaded = true
    }
    fun commitCurrentPage() {
        pages[pageIndex] = strokes.toList()
        scope.launch { editorState.saveAllPages(doc.uri, pages.toMap()) }
    }
    fun switchPage(newIndex: Int) {
        pages[pageIndex] = strokes.toList()
        pageIndex = newIndex
        strokes.clear()
        strokes.addAll(pages[newIndex] ?: emptyList())
        zoom = 1f
        panX = 0f
        panY = 0f
        redoStack.clear()
    }
    var exportedName by remember { mutableStateOf<String?>(null) }
    val isPdf = doc.uri.endsWith(".pdf", ignoreCase = true)
    val pdfEngine = remember { com.vic.inkflow.render.IosPdfEngine() }
    var pageBitmap by remember { mutableStateOf<androidx.compose.ui.graphics.ImageBitmap?>(null) }
    var pageCount by remember { mutableStateOf(0) }

    LaunchedEffect(doc.uri) {
        if (isPdf) {
            pageCount = pdfEngine.pageCount(doc.uri)
            pageBitmap = pdfEngine.renderPage(doc.uri, 0, 1400)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp)
                .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(20.dp))
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "‹ " + IosStrings.back,
                color = com.vic.inkflow.ui.theme.DefaultAccentColor,
                fontSize = 15.sp,
                modifier = Modifier.glassClickable(onClick = onBack, shape = RoundedCornerShape(12.dp))
            )
            Spacer(Modifier.width(14.dp))
            Text(
                text = doc.displayName,
                color = contentColor,
                fontSize = 16.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f)
            )
            if (isPdf) {
                Text(
                text = if (pageCount > 0) IosStrings.pdf + " · $pageCount" else IosStrings.pdf,
                    color = contentColor.copy(alpha = 0.6f),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(end = 10.dp)
                )
            }
            Icon(
                InkIcons.ChevronLeft,
                contentDescription = IosStrings.back,
                tint = if (pageIndex > 0) contentColor else contentColor.copy(alpha = 0.25f),
                modifier = Modifier.size(22.dp).glassClickable(
                    onClick = { if (pageIndex > 0) switchPage(pageIndex - 1) },
                    shape = RoundedCornerShape(10.dp)
                )
            )
            Text(
                text = "${pageIndex + 1}/${pages.size.coerceAtLeast(1)}",
                color = contentColor.copy(alpha = 0.7f),
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 6.dp)
            )
            Icon(
                InkIcons.ChevronRight,
                contentDescription = IosStrings.addPage,
                tint = if (pageIndex + 1 < pages.size) contentColor else contentColor.copy(alpha = 0.25f),
                modifier = Modifier.size(22.dp).glassClickable(
                    onClick = { if (pageIndex + 1 < pages.size) switchPage(pageIndex + 1) },
                    shape = RoundedCornerShape(10.dp)
                )
            )
            Icon(
                InkIcons.Plus,
                contentDescription = IosStrings.addPage,
                tint = DefaultAccentColor,
                modifier = Modifier.size(20.dp).padding(horizontal = 4.dp).glassClickable(
                    onClick = {
                        pages[pageIndex] = strokes.toList()
                        val next = pages.keys.maxOrNull()?.plus(1) ?: 0
                        pages[next] = emptyList()
                        switchPage(next)
                        scope.launch { editorState.saveAllPages(doc.uri, pages.toMap()) }
                    },
                    shape = RoundedCornerShape(10.dp)
                )
            )
            Text(
                text = "\u21e7 " + IosStrings.export,
                color = DefaultAccentColor,
                fontSize = 14.sp,
                modifier = Modifier
                    .padding(end = 10.dp)
                    .glassClickable(
                        onClick = {
                            scope.launch {
                                val bytes = com.vic.inkflow.export.IosPdfExport.export(strokes.toList())
                                val name = doc.displayName.substringBeforeLast('.') +
                                    (if (pageIndex > 0) "-p${pageIndex + 1}" else "") + ".pdf"
                                // Ask the document source for a destination instead of
                                // building a path from defaultDir() (which is wrong when
                                // Swift called setAppDocumentsBase with a custom base).
                                val target = source.create(name)
                                source.write(target, bytes)
                                exportedName = name
                            }
                        },
                        shape = RoundedCornerShape(12.dp)
                    )
            )
            Icon(
                InkIcons.Undo,
                contentDescription = IosStrings.undo,
                tint = if (strokes.isNotEmpty()) contentColor else contentColor.copy(alpha = 0.3f),
                modifier = Modifier.size(22.dp).glassClickable(
                    onClick = { if (strokes.isNotEmpty()) { redoStack.add(strokes.removeAt(strokes.lastIndex)); commitCurrentPage() } },
                    shape = RoundedCornerShape(10.dp)
                )
            )
            Icon(
                InkIcons.Redo,
                contentDescription = IosStrings.redo,
                tint = if (redoStack.isNotEmpty()) contentColor else contentColor.copy(alpha = 0.3f),
                modifier = Modifier.size(22.dp).glassClickable(
                    onClick = { if (redoStack.isNotEmpty()) { strokes.add(redoStack.removeAt(redoStack.lastIndex)); commitCurrentPage() } },
                    shape = RoundedCornerShape(10.dp)
                )
            )
        }

        if (exportedName != null) {
            Text(
                text = IosStrings.exportedFor(exportedName ?: ""),
                color = contentColor.copy(alpha = 0.75f),
                fontSize = 12.sp,
                modifier = Modifier.padding(horizontal = 18.dp)
            )
        }
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 14.dp)
                .clipToBounds()
                .background(if (isDark) MaterialTheme.colorScheme.surface else Color.White, RoundedCornerShape(18.dp))
                .border(0.75.dp, contentColor.copy(alpha = 0.15f), RoundedCornerShape(18.dp))
                .pointerInput(Unit) {
                    detectTransformGestures { _, pan, zoomChange, _ ->
                        zoom = (zoom * zoomChange).coerceIn(0.5f, 4f)
                        panX += pan.x
                        panY += pan.y
                    }
                }
                .pointerInput(color, strokeWidth, highlighter, eraser, loaded) {
                    awaitPointerEventScope {
                        val w = size.width.toFloat().coerceAtLeast(1f)
                        val h = size.height.toFloat().coerceAtLeast(1f)
                        while (true) {
                            val down = awaitPointerEvent()
                            val pressed = down.changes.firstOrNull { it.pressed } ?: continue
                            if (eraser) {
                                // Eraser: remove the stroke closest to the tap (within ~36 px).
                                val px = pressed.position.x
                                val py = pressed.position.y
                                var best = -1
                                var bestDist = 36f
                                strokes.forEachIndexed { idx, st ->
                                    st.points.forEach { pt ->
                                        val dx = pt.x * w - px
                                        val dy = pt.y * h - py
                                        val d = kotlin.math.hypot(dx, dy)
                                        if (d < bestDist) { bestDist = d; best = idx }
                                    }
                                }
                                if (best >= 0) {
                                    redoStack.add(strokes.removeAt(best))
                                    commitCurrentPage()
                                }
                                continue
                            }
                            val current = mutableListOf<Pair<Float, Float>>()
                            val dts = mutableListOf<Long>()
                            val pressures = mutableListOf<Float?>()
                            val stylus = pressed.type == androidx.compose.ui.input.pointer.PointerType.Stylus
                            current.add(pressed.position.x / w to pressed.position.y / h)
                            dts.add(0L)
                            pressures.add(if (stylus) pressed.pressure else null)
                            var lastTime = pressed.uptimeMillis
                            val pointerId = pressed.id
                            var suppressed = false
                            while (true) {
                                val event = awaitPointerEvent()
                                // Palm rejection: a second finger/stylus-down while drawing cancels this stroke.
                                val otherDown = event.changes.any { it.id != pointerId && it.pressed && it.previousPressed == false }
                                if (otherDown) {
                                    suppressed = true
                                    break
                                }
                                val change = event.changes.firstOrNull { it.id == pointerId } ?: break
                                current.add(change.position.x / w to change.position.y / h)
                                dts.add((change.uptimeMillis - lastTime).coerceAtLeast(1L))
                                pressures.add(if (stylus) change.pressure else null)
                                lastTime = change.uptimeMillis
                                change.consume()
                                if (!change.pressed) break
                            }
                            if (suppressed) continue
                            if (current.size > 1) {
                                val stroke = IosInkController.buildStroke(
                                    colorArgb = color.value.toLong().toInt(),
                                    baseWidth = strokeWidth,
                                    points = current,
                                    widthPx = w,
                                    heightPx = h,
                                    dtMs = dts,
                                    pressures = pressures,
                                    isHighlighter = highlighter
                                )
                                strokes.add(stroke)
                                redoStack.clear()
                                commitCurrentPage()
                            }
                        }
                    }
                }
        ) {
            Canvas(
                Modifier
                    .fillMaxSize()
                    .graphicsLayer {
                        scaleX = zoom
                        scaleY = zoom
                        translationX = panX
                        translationY = panY
                    }
            ) {
                pageBitmap?.let { bmp ->
                    val scale = size.width / bmp.width
                    drawImage(
                        image = bmp,
                        dstSize = androidx.compose.ui.unit.IntSize(size.width.toInt(), (bmp.height * scale).toInt())
                    )
                }
                for (st in strokes) {
                    val c = strokeColor(Color(st.colorArgb), st.isHighlighter)
                    val blend = strokeBlendMode(st.isHighlighter)
                    IosInkController.render(st) { x0, y0, x1, y1, width ->
                        drawLine(
                            color = c,
                            start = Offset(x0 * size.width, y0 * size.height),
                            end = Offset(x1 * size.width, y1 * size.height),
                            strokeWidth = width * density,
                            cap = StrokeCap.Round,
                            blendMode = blend
                        )
                    }
                }
            }
        }

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            ToolToggle(
                icon = if (highlighter) InkIcons.Highlighter else InkIcons.Pen,
                label = if (highlighter) IosStrings.highlight else IosStrings.pen,
                active = highlighter && !eraser,
                isDark = isDark,
                contentColor = contentColor,
                onClick = { highlighter = !highlighter; eraser = false }
            )
            ToolToggle(
                icon = InkIcons.Eraser,
                label = IosStrings.eraser,
                active = eraser,
                isDark = isDark,
                contentColor = contentColor,
                onClick = { eraser = !eraser }
            )
            palette.forEach { c ->
                Box(
                    modifier = Modifier
                        .size(if (c == color) 34.dp else 28.dp)
                        .background(c, CircleShape)
                        .border(
                            width = if (c == color) 2.dp else 1.dp,
                            color = contentColor.copy(alpha = if (c == color) 0.9f else 0.25f),
                            shape = CircleShape
                        )
                        .glassClickable(onClick = { color = c }, shape = CircleShape)
                )
            }
            Spacer(Modifier.weight(1f))
            Text(
                text = "−",
                color = contentColor,
                fontSize = 20.sp,
                modifier = Modifier.glassClickable(
                    onClick = { strokeWidth = (strokeWidth - 1f).coerceAtLeast(1f) },
                    shape = RoundedCornerShape(10.dp)
                )
            )
            Text("${strokeWidth.toInt()}", color = contentColor.copy(alpha = 0.7f), fontSize = 13.sp)
            Text(
                text = "+",
                color = contentColor,
                fontSize = 20.sp,
                modifier = Modifier.glassClickable(
                    onClick = { strokeWidth = (strokeWidth + 1f).coerceAtMost(24f) },
                    shape = RoundedCornerShape(10.dp)
                )
            )
        }
    }
}


/**
 * Push a note's strokes to the sync server as `upsert_stroke` proposal ops (M2).
 * Kept outside the composable so the UI only passes host/port/psk/uri.
 */
suspend fun pushNoteToServer(
    source: DocumentSource,
    host: String,
    port: Int,
    psk: String,
    noteUri: String
): String {
    val editor = IosEditorState(source)
    val pages = editor.loadAllPages(noteUri)
    val total = pages.values.sumOf { it.size }
    if (total == 0) return "nothing to push"
    val client = com.vic.inkflow.sync.IosSyncClient(
        host = host,
        port = port,
        deviceId = "ios-${com.vic.inkflow.util.iosNowMillis()}",
        psk = psk
    )
    return try {
        if (!client.connect()) return "handshake failed"
        val ops = pages.entries.sortedBy { it.key }.flatMap { (page, strokes) ->
            strokes.mapIndexed { i, st ->
                client.upsertStrokeOp(editor.strokeJson(noteUri, page, st, i))
            }
        }.joinToString(",")
        val reply = client.submitProposal(noteUri, baseDocVersion = "", opsJson = "[$ops]", instanceId = client.instanceId)
        if (reply != null && reply.contains("\"ok\":true")) "pushed $total stroke(s)" else "push failed: ${reply?.take(120)}"
    } finally {
        client.close()
    }
}

@Composable
private fun ToolToggle(
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    label: String,
    active: Boolean,
    isDark: Boolean,
    contentColor: Color,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(12.dp))
            .glassClickable(onClick = onClick, shape = RoundedCornerShape(12.dp))
            .padding(horizontal = 10.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Icon(
            icon,
            contentDescription = label,
            tint = if (active) DefaultAccentColor else contentColor,
            modifier = Modifier.size(18.dp)
        )
        Text(
            text = label,
            color = if (active) DefaultAccentColor else contentColor,
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium
        )
    }
}
