package com.vic.inkflow.ui

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.TextFields
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.vic.inkflow.data.ProjectOverviewEntity
import com.vic.inkflow.data.ProjectSourceEntity
import com.vic.inkflow.data.repository.RoomFlowDocumentRepository
import com.vic.inkflow.data.repository.RoomProjectOverviewRepository
import com.vic.inkflow.data.repository.RoomProjectSourceRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 專案（= AI Project，最上層資料夾）裡的上傳講義區。
 *
 * 狀態以 DB 列為真相：處理中每 1.5 秒重讀一次清單，回到 ready/failed 就停。
 * 上傳走 SAF 多選（PDF/文字/圖片）；圖片與掃描頁在 M4 前顯示「待 OCR」。
 */
@Composable
internal fun ProjectSourcesSection(
    folderId: String,
    folderName: String,
    ingester: ProjectIngester,
    repository: RoomProjectSourceRepository,
    overviewRepository: RoomProjectOverviewRepository,
    overviewGenerator: ProjectOverviewGenerator,
    flowRepository: RoomFlowDocumentRepository?,
    isDarkTheme: Boolean,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var sources by remember(folderId) { mutableStateOf<List<ProjectSourceEntity>>(emptyList()) }
    var confirmDelete by remember(folderId) { mutableStateOf<ProjectSourceEntity?>(null) }
    var confirmOcr by remember(folderId) { mutableStateOf<ProjectSourceEntity?>(null) }
    var ocrBusy by remember(folderId) { mutableStateOf(false) }
    var overview by remember(folderId) { mutableStateOf<ProjectOverviewEntity?>(null) }
    var generating by remember(folderId) { mutableStateOf(false) }
    var overviewJob by remember(folderId) { mutableStateOf<Job?>(null) }
    var overviewProgress by remember(folderId) { mutableStateOf<OverviewProgress?>(null) }
    var overviewError by remember(folderId) { mutableStateOf<String?>(null) }
    var overviewFailed by remember(folderId) { mutableStateOf<List<String>>(emptyList()) }
    var overviewExpanded by remember(folderId) { mutableStateOf(false) }
    var savedDocMsg by remember(folderId) { mutableStateOf<String?>(null) }

    fun reload() {
        scope.launch {
            val loaded = repository.listForFolders(listOf(folderId))
            sources = loaded
            overview = overviewRepository.get(folderId)
            if (loaded.any { it.status == ProjectSourceEntity.STATUS_PENDING || it.status == ProjectSourceEntity.STATUS_EXTRACTING }) {
                delay(1_500)
                reload()
            }
        }
    }

    fun generateOverview() {
        if (overviewJob?.isActive == true) return
        generating = true
        overviewError = null
        overviewFailed = emptyList()
        overviewProgress = null
        overviewJob = scope.launch {
            try {
                val result = overviewGenerator.generate(folderId) { progress ->
                    overviewProgress = progress
                }
                overviewFailed = result.failedTitles
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                overviewError = e.message?.takeIf { it.isNotBlank() } ?: "概覽產生失敗"
            } finally {
                generating = false
                overviewProgress = null
                overviewJob = null
                reload()
            }
        }
    }

    LaunchedEffect(folderId) { reload() }

    // 來源就緒且概覽過期（缺或 hash 不符）→ 背景自動產生一次。
    LaunchedEffect(folderId, sources.map { it.id to it.status }) {
        if (!generating && sources.any { it.status == ProjectSourceEntity.STATUS_READY }) {
            if (runCatching { overviewGenerator.isStale(folderId) }.getOrDefault(false)) {
                generateOverview()
            }
        }
    }

    val pickLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenMultipleDocuments(),
        onResult = { uris ->
            if (uris.isEmpty()) return@rememberLauncherForActivityResult
            scope.launch {
                ingester.importUris(folderId, uris)
                reload()
            }
        }
    )

    Column(modifier = modifier.fillMaxWidth().padding(top = 2.dp)) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            Icon(
                imageVector = Icons.Outlined.Description,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary
            )
            Spacer(Modifier.width(8.dp))
            Text(
                text = "AI 資料",
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onSurface
            )
            if (sources.isNotEmpty()) {
                Spacer(Modifier.width(6.dp))
                Text(
                    text = "${sources.size} 份",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Spacer(Modifier.weight(1f))
            GlassTextButton(
                text = "上傳講義",
                onClick = {
                    pickLauncher.launch(arrayOf("application/pdf", "text/*", "image/*"))
                },
                color = MaterialTheme.colorScheme.primary
            )
        }

        if (generating) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = overviewProgressLabel(overviewProgress),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f).padding(vertical = 6.dp, horizontal = 4.dp)
                )
                GlassTextButton(
                    text = "取消",
                    onClick = { overviewJob?.cancel() },
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        } else if (overviewError != null || overviewFailed.isNotEmpty()) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = overviewError
                        ?: "${overviewFailed.size} 份摘要失敗（概覽不含）：${overviewFailed.joinToString("、")}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.weight(1f).padding(vertical = 6.dp, horizontal = 4.dp)
                )
                GlassTextButton(
                    text = "重試",
                    onClick = { generateOverview() },
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
        if (!generating && overview != null) {
            Column(modifier = Modifier.padding(vertical = 4.dp, horizontal = 4.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "概覽",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.weight(1f))
                    GlassTextButton(
                        text = "展開",
                        onClick = { overviewExpanded = !overviewExpanded },
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    GlassTextButton(
                        text = "重新產生",
                        onClick = { generateOverview() },
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    if (flowRepository != null) {
                        GlassTextButton(
                            text = "存成文件",
                            onClick = {
                                val repo = flowRepository
                                val md = overview!!.overviewMd
                                scope.launch {
                                    runCatching {
                                        val doc = repo.create("$folderName 概覽")
                                        repo.save(doc.id, "# ${doc.title}\n\n$md")
                                        repo.moveToFolder(doc.id, folderId)
                                        doc.title
                                    }.onSuccess { title -> savedDocMsg = "已存成文件：$title" }
                                        .onFailure { e -> savedDocMsg = "存檔失敗：${e.message}" }
                                }
                            },
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }
                Text(
                    text = overview!!.overviewMd,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (overviewExpanded) Int.MAX_VALUE else 6,
                    overflow = TextOverflow.Ellipsis
                )
                savedDocMsg?.let {
                    Text(
                        text = it,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 2.dp)
                    )
                }
            }
        }

        if (ocrBusy) {
            Text(
                text = "OCR 辨識中，完成後會自動更新…",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp)
            )
        }

        if (sources.isEmpty()) {
            Text(
                text = "上傳 PDF / MD / TXT / 圖片後，AI 就能引用這些內容回答；掃描件可按 OCR 讀出文字",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                modifier = Modifier.padding(vertical = 6.dp, horizontal = 4.dp)
            )
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                sources.forEach { source ->
                    val needsOcr = source.status == ProjectSourceEntity.STATUS_NEEDS_OCR ||
                        (source.status == ProjectSourceEntity.STATUS_READY && source.needsOcrPages > 0)
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 4.dp, vertical = 2.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = source.title,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = sourceStatusLine(source),
                                style = MaterialTheme.typography.labelSmall,
                                color = if (source.status == ProjectSourceEntity.STATUS_FAILED) {
                                    MaterialTheme.colorScheme.error
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (source.status == ProjectSourceEntity.STATUS_FAILED) {
                            IconButton(onClick = {
                                scope.launch {
                                    ingester.process(source.id)
                                    reload()
                                }
                            }) {
                                Icon(
                                    imageVector = Icons.Outlined.Refresh,
                                    contentDescription = "重試",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        if (needsOcr && !ocrBusy) {
                            IconButton(onClick = { confirmOcr = source }) {
                                Icon(
                                    imageVector = Icons.Outlined.TextFields,
                                    contentDescription = "OCR 文字辨識",
                                    tint = MaterialTheme.colorScheme.primary
                                )
                            }
                        }
                        IconButton(onClick = { confirmDelete = source }) {
                            Icon(
                                imageVector = Icons.Outlined.DeleteOutline,
                                contentDescription = "刪除講義",
                                tint = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    AnimatedDialog(visible = confirmOcr != null) {
        confirmOcr?.let { target ->
            GlassDialog(
                onDismissRequest = { confirmOcr = null },
                isDark = isDarkTheme,
                title = { Text("OCR 文字辨識") },
                text = {
                    Text(
                        "要對「${target.title}」做文字辨識嗎？頁數多時需要一些時間，" +
                            "期間請留在這個畫面；完成後這份內容就能被 AI 引用。"
                    )
                },
                confirmText = "開始辨識",
                onConfirm = {
                    confirmOcr = null
                    ocrBusy = true
                    scope.launch {
                        try {
                            ingester.process(target.id)
                        } catch (e: kotlinx.coroutines.CancellationException) {
                            throw e
                        } catch (_: Throwable) {
                            // 失敗原因已寫進 DB 的 error 欄，reload 後列上就看得到。
                        } finally {
                            ocrBusy = false
                        }
                        reload()
                    }
                },
                confirmColor = MaterialTheme.colorScheme.primary
            )
        }
    }

    AnimatedDialog(visible = confirmDelete != null) {
        confirmDelete?.let { target ->
            GlassDialog(
                onDismissRequest = { confirmDelete = null },
                isDark = isDarkTheme,
                title = { Text("刪除講義") },
                text = { Text("確定要刪除「${target.title}」嗎？AI 將不再引用這份內容。") },
                confirmText = "刪除",
                onConfirm = {
                    confirmDelete = null
                    scope.launch {
                        ingester.deleteSource(target.id)
                        reload()
                    }
                },
                confirmColor = MaterialTheme.colorScheme.error
            )
        }
    }
}

/**
 * 概覽進度文字。
 *
 * 只寫「產生概覽中…」時，使用者看到的是不會動的字——一份掃描講義每包要 15 秒以上，
 * 沒有「第幾包／共幾包」就等於當掉。排隊、合成各給一句，至少知道它還活著。
 */
private fun overviewProgressLabel(progress: OverviewProgress?): String = when {
    progress == null -> "產生概覽中…"
    progress.queued -> "等待其他講義的概覽完成…"
    progress.composing -> "產生概覽中… 合成概覽"
    progress.packTotal > 0 -> buildString {
        append("產生概覽中… ")
        if (progress.sourceTotal > 1) {
            append("${progress.sourceIndex}/${progress.sourceTotal} 份 · ")
        }
        append("${progress.title.take(14)} ${progress.packIndex}/${progress.packTotal} 段")
    }
    else -> "產生概覽中… ${progress.title.take(14)}"
}

private fun sourceStatusLine(source: ProjectSourceEntity): String = when (source.status) {
    ProjectSourceEntity.STATUS_READY -> {
        val base = "${source.pageCount} 頁 · ${source.charCount} 字"
        if (source.needsOcrPages > 0) "$base · ${source.needsOcrPages} 頁待 OCR" else base
    }
    ProjectSourceEntity.STATUS_PENDING,
    ProjectSourceEntity.STATUS_EXTRACTING -> "處理中…"
    ProjectSourceEntity.STATUS_NEEDS_OCR -> "掃描件（待 OCR）"
    ProjectSourceEntity.STATUS_FAILED -> source.error?.takeIf { it.isNotBlank() } ?: "處理失敗"
    else -> source.status
}
