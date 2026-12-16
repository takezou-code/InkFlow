package com.vic.inkflow.ui

import com.vic.inkflow.data.ProjectChunkEntity
import com.vic.inkflow.data.ProjectSourceEntity
import com.vic.inkflow.data.repository.InkFlowRepositories
import com.vic.inkflow.data.repository.RoomFolderRepository
import com.vic.inkflow.data.repository.RoomProjectSourceRepository
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * RoomProjectCorpus：只讀 ready 來源、chunkIndex 用 entity 欄位、seen 記錄供引用驗證。
 */
class RoomProjectCorpusTest {

    private val ready = ProjectSourceEntity(
        id = 1, folderId = "f1", title = "電子學", kind = "pdf",
        pageCount = 10, charCount = 1234, status = ProjectSourceEntity.STATUS_READY
    )
    private val failed = ProjectSourceEntity(
        id = 2, folderId = "f1", title = "壞掉的掃描件", kind = "pdf",
        pageCount = 3, charCount = 0, status = ProjectSourceEntity.STATUS_FAILED
    )

    private fun chunk(sourceId: Long, index: Int, page: Int, text: String) = ProjectChunkEntity(
        sourceId = sourceId, folderId = "f1", chunkIndex = index,
        pageStart = page, pageEnd = page, heading = "第三章", text = text
    )

    private val readyChunks = listOf(
        chunk(1, 4, 2, "電容的定義與 parallel plate 模型。"),
        chunk(1, 5, 3, "傅立葉係數的定義：a_n 為傅立葉係數，公式如下。"),
        chunk(1, 6, 4, "傅立葉轉換的性質與頻譜分析。")
    )

    private fun corpus(): RoomProjectCorpus {
        val repos = mockk<InkFlowRepositories>()
        val folders = mockk<RoomFolderRepository>()
        every { repos.folders } returns folders
        coEvery { folders.getFolderAndDescendantIds("f1") } returns listOf("f2")

        val sources = mockk<RoomProjectSourceRepository>()
        every { repos.projectSources } returns sources
        coEvery { sources.listForFolders(any()) } returns listOf(ready, failed)
        coEvery { sources.chunksForFolders(any()) } returns readyChunks +
            chunk(2, 0, 1, "傅立葉這段在未就緒的來源裡，不該被搜到。")
        coEvery { sources.chunksForSource(1) } returns readyChunks
        coEvery { sources.chunksForSource(2) } returns listOf(chunk(2, 0, 1, "傅立葉"))
        return RoomProjectCorpus(repos, "f1")
    }

    @Test
    fun `sources 只列 ready 來源`() = runTest {
        val infos = corpus().sources()
        assertEquals(listOf(1L), infos.map { it.id })
        assertEquals("電子學", infos.single().title)
    }

    @Test
    fun `search 只搜 ready 來源且 chunkIndex 是 entity 欄位`() = runTest {
        val c = corpus()
        val hits = c.search("傅立葉係數", limit = 6)
        assertTrue(hits.isNotEmpty())
        assertTrue(hits.all { it.sourceId == 1L })
        assertEquals(listOf(5, 6), hits.map { it.chunkIndex }.sorted())
        assertEquals("《電子學》 p.3", hits.first { it.chunkIndex == 5 }.citation())
        // seen 記錄 = 回答尾巴的引用清單來源
        assertEquals(listOf("《電子學》 p.3", "《電子學》 p.4"), c.seenCitations())
    }

    @Test
    fun `同一輪第二次搜尋仍回相同段落`() = runTest {
        // 跨輪去重移到工具層（ProjectSearchTool）才能對模型說「已看過、別重搜」；
        // corpus 一律回全部命中，seen 引用清單照常累積且去重。
        val c = corpus()
        val first = c.search("傅立葉係數", limit = 6)
        val second = c.search("傅立葉係數", limit = 6)

        assertTrue(first.isNotEmpty())
        assertEquals(first.map { it.chunkIndex }, second.map { it.chunkIndex })
        assertEquals(listOf("《電子學》 p.3", "《電子學》 p.4"), c.seenCitations())
    }

    @Test
    fun `search 無命中回空`() = runTest {
        assertTrue(corpus().search("zzzqqq不存在的字串", limit = 6).isEmpty())
    }

    @Test
    fun `read 依 chunkIndex 範圍回傳連續片段`() = runTest {
        val c = corpus()
        val passages = c.read(sourceId = 1, fromChunk = 5, count = 2)
        assertEquals(listOf(5, 6), passages.map { it.chunkIndex })
        assertEquals("《電子學》 p.3", passages.first().citation())
    }

    @Test
    fun `read 未就緒來源回空`() = runTest {
        assertTrue(corpus().read(sourceId = 2, fromChunk = 0, count = 3).isEmpty())
    }
}
