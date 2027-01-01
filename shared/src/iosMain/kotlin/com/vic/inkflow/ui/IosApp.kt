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
    MaterialTheme(
        colorScheme = if (isDark) InkDarkScheme else InkLightScheme,
        typography = com.vic.inkflow.ui.theme.inkTypography(
            androidx.compose.ui.text.font.FontFamily.Default
        )
    ) {
        var exportedName by remember { mutableStateOf<String?>(null) }
        val scope = rememberCoroutineScope()
        val library = remember(source) { IosLibraryState(source, scope) }
        LaunchedEffect(source) { library.refresh() }

        var openDoc by remember { mutableStateOf<DocumentRef?>(null) }
        var showSync by remember { mutableStateOf(false) }
        var showAi by remember { mutableStateOf(false) }
        val picker = remember(scope) {
            com.vic.inkflow.ios.IosImportPicker { url ->
                val name = url.lastPathComponent ?: "imported"
                val path = url.path ?: ""
                if (path.isNotEmpty()) library.importFrom(path, name)
            }
        }
        Box(Modifier.fillMaxSize()) {
            AuroraBackground(isDarkTheme = isDark, modifier = Modifier.fillMaxSize())
            val doc = openDoc
            if (showSync) {
                IosSyncScreen(
                    isDark = isDark,
                    initialNoteUri = library.docs.firstOrNull()?.uri ?: "",
                    onBack = { showSync = false },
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
            } else if (showAi) {
                IosAiScreen(
                    isDark = isDark,
                    onBack = { showAi = false },
                    noteUri = library.docs.firstOrNull()?.uri,
                    source = source
                )
            } else if (doc == null) {
                IosLibraryScreen(
                    isDark = isDark,
                    docs = library.docs,
                    error = library.error,
                    status = library.status,
                    onNew = { library.newDocument() },
                    onImport = { picker.present() },
                    onSync = { showSync = true },
                    onAi = { showAi = true },
                    onRefresh = { library.refresh() },
                    onOpen = { openDoc = it }
                )
            } else {
                IosEditorScreen(
                    isDark = isDark,
                    doc = doc,
                    source = source,
                    onBack = { openDoc = null }
                )
            }
        }
    }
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
    onRefresh: () -> Unit,
    onOpen: (DocumentRef) -> Unit
) {
    val contentColor = glassContentColor(isDark)
    Column(
        modifier = Modifier
            .fillMaxSize()
            .safeDrawingPadding()
            .padding(horizontal = 18.dp, vertical = 14.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(28.dp))
                .padding(horizontal = 20.dp, vertical = 14.dp)
        ) {
            Text(
                text = "InkFlow",
                color = contentColor,
                fontSize = 28.sp,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = "iOS · Milestone 1 · Documents",
                color = contentColor.copy(alpha = 0.6f),
                fontSize = 13.sp
            )
        }

        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LibraryPill("New note", isDark, contentColor, Modifier.weight(1f), onNew)
            LibraryPill("Import", isDark, contentColor, Modifier.weight(1f), onImport)
            LibraryPill("Sync", isDark, contentColor, Modifier.weight(1f), onSync)
            LibraryPill("AI", isDark, contentColor, Modifier.weight(1f), onAi)
            LibraryPill("Refresh", isDark, contentColor, Modifier.weight(1f), onRefresh)
        }

        if (error != null) {
            Text(error, color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
        }
        if (status != null) {
            Text(status, color = contentColor.copy(alpha = 0.75f), fontSize = 12.sp)
        }

        Column(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (docs.isEmpty()) {
                Text(
                    text = "No documents yet. Tap “New note” to create one.",
                    color = contentColor.copy(alpha = 0.6f),
                    fontSize = 14.sp,
                    modifier = Modifier.padding(8.dp)
                )
            }
            docs.forEach { doc ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(22.dp))
                        .glassClickable(onClick = { onOpen(doc) }, shape = RoundedCornerShape(22.dp))
                        .padding(horizontal = 18.dp, vertical = 16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(Modifier.weight(1f)) {
                        Text(doc.displayName, color = contentColor, fontSize = 16.sp, fontWeight = FontWeight.Medium)
                        Text(
                            text = if (doc.uri.endsWith(".pdf", ignoreCase = true)) "PDF" else "Note",
                            color = contentColor.copy(alpha = 0.55f),
                            fontSize = 12.sp
                        )
                    }
                    Text("›", color = contentColor.copy(alpha = 0.5f), fontSize = 22.sp)
                }
            }
            Spacer(Modifier.height(8.dp))
        }
    }
}

@Composable
private fun LibraryPill(
    label: String,
    isDark: Boolean,
    contentColor: Color,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    Box(
        modifier = modifier
            .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(16.dp))
            .glassClickable(onClick = onClick, shape = RoundedCornerShape(16.dp))
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(label, color = contentColor, fontSize = 14.sp, fontWeight = FontWeight.Medium)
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
                text = "‹ Library",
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
                    text = if (pageCount > 0) "PDF · $pageCount page(s)" else "PDF",
                    color = contentColor.copy(alpha = 0.6f),
                    fontSize = 12.sp,
                    modifier = Modifier.padding(end = 10.dp)
                )
            }
            Text(
                text = "‹",
                color = if (pageIndex > 0) contentColor else contentColor.copy(alpha = 0.25f),
                fontSize = 18.sp,
                modifier = Modifier.glassClickable(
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
            Text(
                text = "›",
                color = if (pageIndex + 1 < pages.size) contentColor else contentColor.copy(alpha = 0.25f),
                fontSize = 18.sp,
                modifier = Modifier.glassClickable(
                    onClick = { if (pageIndex + 1 < pages.size) switchPage(pageIndex + 1) },
                    shape = RoundedCornerShape(10.dp)
                )
            )
            Text(
                text = "＋",
                color = DefaultAccentColor,
                fontSize = 15.sp,
                modifier = Modifier
                    .padding(horizontal = 8.dp)
                    .glassClickable(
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
                text = "Export",
                color = com.vic.inkflow.ui.theme.DefaultAccentColor,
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
            Text(
                text = "Undo",
                color = contentColor.copy(alpha = 0.7f),
                fontSize = 14.sp,
                modifier = Modifier.glassClickable(
                    onClick = {
                        strokes.removeLastOrNull()
                        commitCurrentPage()
                    },
                    shape = RoundedCornerShape(12.dp)
                )
            )
        }

        if (exportedName != null) {
            Text(
                text = "Exported: ${exportedName}",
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
                                    strokes.removeAt(best)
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
            Text(
                text = if (highlighter) "Highlight" else "Pen",
                color = if (highlighter && !eraser) DefaultAccentColor else contentColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(12.dp))
                    .glassClickable(onClick = { highlighter = !highlighter; eraser = false }, shape = RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
            )
            Text(
                text = "Eraser",
                color = if (eraser) DefaultAccentColor else contentColor,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                modifier = Modifier
                    .fauxGlassPanel(isDark = isDark, shape = RoundedCornerShape(12.dp))
                    .glassClickable(onClick = { eraser = !eraser }, shape = RoundedCornerShape(12.dp))
                    .padding(horizontal = 10.dp, vertical = 6.dp)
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
