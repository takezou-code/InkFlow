package com.vic.inkflow.ui

import com.vic.inkflow.data.Folder

/**
 * 書庫樹／移動對話框用的資料夾顯示模型。
 *
 * 產品語彙（v44 起）：最外層的資料夾＝**專案**；專案底下的巢狀資料夾＝**資料夾**，
 * 只是文件分類，AI 對話與專案語料仍以最上層的專案根為準。
 */
internal data class FolderChoice(
    val folder: Folder,
    /** 由專案根到這層的完整路徑（`專案 › 子資料夾`）。 */
    val path: String,
    val depth: Int,
    val isProject: Boolean
) {
    /** 對話框選項用：專案根標明（專案），子資料夾直接顯示路徑。 */
    val displayLabel: String get() = if (isProject) "$path（專案）" else path
}

/**
 * 求出每個資料夾實際可用的父層。
 *
 * - 父層必須存在、不能是自己。
 * - 壞資料成環（A→B→A）時，把 encounter 到的節點切斷成頂層（專案），
 *   避免樹狀渲染遞迴爆掉，也避免整個資料夾在書庫裡消失。
 */
internal fun effectiveFolderParents(folders: List<Folder>): Map<String, String?> {
    val ids = folders.mapTo(HashSet()) { it.id }
    val parents = folders.associate { folder ->
        val parentId = folder.parentFolderId
        folder.id to if (parentId != null && parentId != folder.id && parentId in ids) parentId else null
    }.toMutableMap()
    for (folder in folders) {
        val visited = HashSet<String>()
        var current: String? = folder.id
        while (current != null) {
            if (!visited.add(current)) {
                parents[folder.id] = null
                break
            }
            current = parents[current]
        }
    }
    return parents
}

/**
 * 依實際樹狀順序（父在子前、各層照 sortOrder／名稱）輸出所有資料夾與路徑，
 * 給移動對話框與 Flow 文件移動選單使用。
 */
internal fun buildFolderChoices(folders: List<Folder>): List<FolderChoice> {
    if (folders.isEmpty()) return emptyList()
    val parents = effectiveFolderParents(folders)
    val childrenByParent = folders.groupBy { parents[it.id] }
    val order = compareBy<Folder>({ it.sortOrder }, { it.name.lowercase() })
    val result = ArrayList<FolderChoice>(folders.size)

    fun walk(parentId: String?, parentPath: String?, depth: Int) {
        for (folder in childrenByParent[parentId].orEmpty().sortedWith(order)) {
            val path = if (parentPath == null) folder.name else "$parentPath › ${folder.name}"
            result += FolderChoice(
                folder = folder,
                path = path,
                depth = depth,
                isProject = depth == 0
            )
            walk(folder.id, path, depth + 1)
        }
    }
    walk(null, null, 0)
    return result
}
