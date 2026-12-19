package com.vic.inkflow.ui

import com.vic.inkflow.data.Folder
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 書庫「專案／資料夾」樹的純函式：最上層＝專案，子資料夾＝路徑階層，壞資料不成環也不消失。
 */
class FolderUiTest {

    private fun folder(
        id: String,
        name: String,
        parentId: String? = null,
        sortOrder: Int = 0
    ) = Folder(
        id = id,
        name = name,
        parentFolderId = parentId,
        sortOrder = sortOrder
    )

    @Test
    fun `最上層資料夾是專案，子資料夾依樹狀順序帶完整路徑`() {
        val folders = listOf(
            folder("a", "研究專案", sortOrder = 0),
            folder("b", "文獻", parentId = "a", sortOrder = 0),
            folder("c", "生活專案", sortOrder = 1),
            folder("d", "方法論", parentId = "b", sortOrder = 0)
        )

        val choices = buildFolderChoices(folders)

        assertEquals(listOf("a", "b", "d", "c"), choices.map { it.folder.id })
        assertEquals(listOf("研究專案", "研究專案 › 文獻", "研究專案 › 文獻 › 方法論", "生活專案"), choices.map { it.path })
        assertEquals(listOf(0, 1, 2, 0), choices.map { it.depth })
        assertEquals(listOf(true, false, false, true), choices.map { it.isProject })
        assertEquals("研究專案（專案）", choices[0].displayLabel)
        assertEquals("研究專案 › 文獻", choices[1].displayLabel)
    }

    @Test
    fun `父層不存在的孤兒資料夾視為頂層專案`() {
        val folders = listOf(folder("orphan", "孤兒專案", parentId = "missing"))

        val choices = buildFolderChoices(folders)

        assertEquals(1, choices.size)
        assertEquals("孤兒專案", choices[0].path)
        assertTrue(choices[0].isProject)
        assertNull(effectiveFolderParents(folders)["orphan"])
    }

    @Test
    fun `成環或指向自己的壞資料被切斷成頂層，不遞迴爆掉也不消失`() {
        val folders = listOf(
            folder("a", "甲", parentId = "b"),
            folder("b", "乙", parentId = "a"),
            folder("self", "自己", parentId = "self")
        )

        val parents = effectiveFolderParents(folders)
        val choices = buildFolderChoices(folders)

        assertEquals(3, choices.size)
        assertEquals(setOf("a", "b", "self"), choices.map { it.folder.id }.toSet())
        assertTrue(choices.any { it.folder.id == "self" && it.isProject })
        assertFalse(parents.values.any { it == "self" })
    }
}
