package com.vic.inkflow.data

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

/**
 * Flow AI 的「專案」範圍（v44）。
 *
 * 專案＝**最上層（parentFolderId == null）資料夾**；其底下所有子孫資料夾都算同一個專案。
 * 文件在某個子資料夾時，AI 對話／語料／overview 一律以專案根為準；文件所在的那層資料夾
 * 只用於「新建文件放目前資料夾」等文件自身操作。
 *
 * 未分類文件（folderId == null）沒有專案，退回各自文件的 doc scope（與 v43 前相同）。
 *
 * scope_key 格式全 app 只在這裡拼，DB 的 migration 也呼叫同一組函式。
 */
fun flowAiFolderScope(projectRootFolderId: String): String = "folder:$projectRootFolderId"

fun flowAiDocScope(docId: String): String = "doc:$docId"

fun flowAiScopeKey(projectRootFolderId: String?, docId: String): String =
    if (projectRootFolderId != null) flowAiFolderScope(projectRootFolderId) else flowAiDocScope(docId)

/**
 * 從 [folderId] 沿 parentFolderId 往上走到最上層資料夾，回傳專案根。
 *
 * - folderId 為 null／空白、或該資料夾不在清單裡 → null（未分類／孤兒）。
 * - 父層不存在（例如舊資料）就停在目前這層。
 * - visited 防循環（壞資料 A→B→A 時停在循環點，不無限跑）。
 *
 * @param parentFolderById folderId → parentFolderId（根資料夾對應 null）
 */
fun resolveProjectRootFolderId(
    folderId: String?,
    parentFolderById: Map<String, String?>
): String? {
    val start = folderId ?: return null
    if (start.isBlank()) return null
    if (start !in parentFolderById) return null
    var current = start
    val visited = HashSet<String>()
    while (visited.add(current)) {
        val parent = parentFolderById[current] ?: return current
        if (parent.isBlank() || parent !in parentFolderById) return current
        current = parent
    }
    return current
}

/** 專案根解析（給 app 端 repo 用）：讀一次 folders 清單建 parent map。 */
suspend fun resolveProjectRootFolderId(
    repos: com.vic.inkflow.data.repository.InkFlowRepositories,
    folderId: String?
): String? = withContext(Dispatchers.IO) {
    if (folderId.isNullOrBlank()) return@withContext null
    val folders = runCatching { repos.folders.getAllFolders().first() }.getOrDefault(emptyList())
    resolveProjectRootFolderId(folderId, folders.associate { it.id to it.parentFolderId })
}
