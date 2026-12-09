package com.vic.inkflow.flowshell

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.DeleteOutline
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.AlertDialog
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 書庫首頁（M3）：Flow 文件列表＋新建。直接 JDBC（主執行緒外）。
 * 不含 PDF/書庫功能（legacy 桌面包負責）；重新命名/刪除（墓碑）齊備。
 */
@Composable
fun HomeView(
    repository: JdbcFlowDocumentRepository,
    strokeRepository: JdbcFlowStrokeRepository,
    pdfRepository: PdfRepository,
    onOpen: (String) -> Unit,
    onOpenPdf: (String) -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var docs by remember { mutableStateOf<List<FlowDocument>>(emptyList()) }
    var pdfs by remember { mutableStateOf<List<PdfDocumentDto>>(emptyList()) }
    var refreshTick by remember { mutableIntStateOf(0) }
    var renaming by remember { mutableStateOf<FlowDocument?>(null) }
    var renameInput by remember { mutableStateOf("") }
    var deleting by remember { mutableStateOf<FlowDocument?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(refreshTick) {
        docs = withContext(Dispatchers.IO) { runCatching { repository.listAlive() }.getOrDefault(emptyList()) }
        pdfs = withContext(Dispatchers.IO) { runCatching { pdfRepository.list() }.getOrDefault(emptyList()) }
    }

    Column(modifier = modifier.fillMaxSize().padding(horizontal = 20.dp, vertical = 12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = "InkFlow Flow",
                style = MaterialTheme.typography.headlineSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            Spacer(Modifier.weight(1f))
            IconButton(onClick = onOpenSettings) {
                Icon(Icons.Filled.Settings, contentDescription = "設定")
            }
            Spacer(Modifier.size(8.dp))
            Button(onClick = {
                scope.launch {
                    try {
                        // 先建空文件再進編輯器（與 Android 路徑一致）
                        val id = withContext(Dispatchers.IO) { repository.create("未命名") }.id
                        onOpen(id)
                    } catch (e: Exception) {
                        error = "建立失敗：${e.message}"
                    }
                }
            }) {
                Icon(Icons.Filled.Add, contentDescription = null)
                Spacer(Modifier.size(6.dp))
                Text("新建 Flow 文件")
            }
        }

        error?.let {
            Text(
                it,
                color = MaterialTheme.colorScheme.error,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(top = 8.dp)
            )
        }

        // M4a：既有 PDF 文件（documents 表）。只讀，不改 legacy 的任何東西。
        if (pdfs.isNotEmpty()) {
            Spacer(Modifier.size(12.dp))
            Text(
                text = "PDF 文件（${pdfs.size}）",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.size(6.dp))
            LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                items(pdfs, key = { it.uri }) { pdf ->
                    Card(modifier = Modifier.clickable { onOpenPdf(pdf.uri) }) {
                        Row(
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Icon(
                                Icons.Outlined.Description,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.width(8.dp))
                            Column {
                                Text(
                                    text = pdf.displayName.ifBlank { "未命名 PDF" },
                                    style = MaterialTheme.typography.bodyMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "點開預覽",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }
            }
            Spacer(Modifier.size(14.dp))
        }

        if (docs.isEmpty()) {
            Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Text(
                    text = "還沒有 Flow 文件。點右上角「新建 Flow 文件」開始寫 Markdown + LaTeX。",
                    style = MaterialTheme.typography.bodyLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else {
            Spacer(Modifier.size(12.dp))
            LazyColumn(
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(10.dp),
                contentPadding = PaddingValues(bottom = 24.dp)
            ) {
                items(docs, key = { it.id }) { doc ->
                    FlowDocRow(
                        doc = doc,
                        onOpen = { onOpen(doc.id) },
                        onRename = {
                            renameInput = doc.title
                            renaming = doc
                        },
                        onDelete = { deleting = doc }
                    )
                }
            }
        }
    }

    renaming?.let { target ->
        AlertDialog(
            onDismissRequest = { renaming = null },
            title = { Text("重新命名") },
            text = {
                OutlinedTextField(
                    value = renameInput,
                    onValueChange = { renameInput = it },
                    singleLine = true,
                    label = { Text("文件名稱") },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                TextButton(
                    enabled = renameInput.isNotBlank(),
                    onClick = {
                        val name = renameInput
                        renaming = null
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                runCatching { repository.rename(target.id, name) }
                                    .onFailure { error = "重新命名失敗：${it.message}" }
                            }
                            refreshTick++
                        }
                    }
                ) { Text("確認") }
            },
            dismissButton = { TextButton(onClick = { renaming = null }) { Text("取消") } }
        )
    }

    deleting?.let { target ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            title = { Text("刪除 Flow 文件") },
            text = { Text("「${target.title}」會從書庫移除（墓碑軟刪除，不影響 PDF 垃圾桶）。") },
            confirmButton = {
                TextButton(
                    onClick = {
                        deleting = null
                        scope.launch {
                            withContext(Dispatchers.IO) {
                                runCatching {
                                    repository.remove(target.id)
                                    strokeRepository.deleteForDoc(target.id)
                                }.onFailure { error = "刪除失敗：${it.message}" }
                            }
                            refreshTick++
                        }
                    }
                ) { Text("刪除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { Text("取消") } }
        )
    }
}

@Composable
private fun FlowDocRow(
    doc: FlowDocument,
    onOpen: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit
) {
    val dateFmt = remember { SimpleDateFormat("yyyy/MM/dd HH:mm", Locale.getDefault()) }
    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onOpen),
        colors = CardDefaults.cardColors()
    ) {
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                Icons.Outlined.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(26.dp)
            )
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = doc.title.ifBlank { "未命名" },
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "${dateFmt.format(Date(doc.updatedAt))} · v${doc.version}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            FilledTonalButton(onClick = onRename) { Text("重新命名") }
            Spacer(Modifier.width(6.dp))
            IconButton(onClick = onDelete) {
                Icon(Icons.Filled.DeleteOutline, contentDescription = "刪除", tint = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
