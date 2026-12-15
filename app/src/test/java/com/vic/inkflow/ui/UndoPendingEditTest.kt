package com.vic.inkflow.ui

import androidx.compose.ui.graphics.Color
import com.vic.inkflow.data.repository.InkFlowRepositories
import com.vic.inkflow.data.repository.RoomStrokeRepository
import com.vic.inkflow.util.StrokePoint
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

/**
 * 復原與「飛行中的寫入」之間的兩條紀律：
 *
 *  1. 一筆跨頁手寫＝**一格** undo（不是按頁數格）。
 *  2. undo 必須等飛行中的寫入落定才取命令（不然按了沒反應／復原到上一筆）。
 *
 * 為什麼要從 ViewModel 這一層驗：這兩件事都不是純函數能證明的——第一條看的是
 * `pushUndo` 被呼叫幾次，第二條看的是「等待」與「取命令」的先後。
 * 測試用一道閘門（[gate]）把 DB 寫入卡住，讓「寫入還在飛」這件事變成可控狀態，
 * 而不是靠 sleep 猜時序。
 */
@OptIn(ExperimentalCoroutinesApi::class)
class UndoPendingEditTest {

    // Main 用 Unconfined：pushUndo／stateIn 這次測試要「同步」看得到。
    // IO 保持真的（launchEdit 就寫在那裡），所以斷言用 mockk 的 timeout 版本。
    private val mainDispatcher = UnconfinedTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(mainDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun seg(points: List<StrokePoint>, page: Int) =
        EditorViewModel.StrokeSegment(points, page)

    private fun twoPoints(y: Float) = listOf(
        StrokePoint(20f, y, 4f),
        StrokePoint(120f, y + 60f, 4f)
    )

    private fun buildVm(
        strokeRepo: RoomStrokeRepository
    ): EditorViewModel {
        val repos = mockk<InkFlowRepositories>(relaxed = true)
        every { repos.strokes } returns strokeRepo
        // transaction 是 suspend + 帶 receiver 的泛型；relaxed mock 對它回不出東西，
        // 這裡直接代跑 block（語意＝交易內執行，不含回滾——本測試不看回滾）。
        coEvery { repos.transaction<Unit>(any()) } coAnswers {
            val block = firstArg<suspend InkFlowRepositories.() -> Unit>()
            block.invoke(repos)
        }
        return EditorViewModel(
            repos = repos,
            documentUri = DOC,
            settingsRepository = FakeEditorSettingsRepository()
        )
    }

    @Test
    fun `跨頁一筆只記一格 undo 且 undo 等得到飛行中的寫入`() = runBlocking {
        val gate = CompletableDeferred<Unit>()
        val strokeRepo = mockk<RoomStrokeRepository>(relaxed = true)
        // 把落庫卡在閘門後面：這段時間＝「使用者剛提筆、寫入還在飛」。
        coEvery { strokeRepo.insertStroke(any()) } coAnswers { gate.await() }

        val vm = buildVm(strokeRepo)

        val ids = vm.saveStrokes(
            segments = listOf(seg(twoPoints(20f), 0), seg(twoPoints(720f), 1)),
            color = Color.Black,
            tool = Tool.PEN,
            baseWidth = 4f,
            frameW = 1000f,
            frameH = 1000f
        )
        assertEquals("兩段都要拿到 id（供提筆交接）", 2, ids.filterNotNull().size)

        // 寫入還沒落庫，但使用者已經可以按復原——按鈕不能在這裡是灰的。
        assertTrue(
            "寫入飛行中 canUndo 必須為 true",
            withTimeout(2_000) { vm.canUndo.first { it } }
        )

        vm.undo()
        // 給 undo 一點時間去「做錯」：如果它沒等寫入就取命令，棧是空的、什麼都不會發生；
        // 若它取了上一格，就會立刻刪掉不該刪的東西。
        Thread.sleep(300)
        coVerify(exactly = 0) { strokeRepo.deleteStrokesByIds(any()) }

        // 放行寫入 → undo 才能取到那一格，而且要把**兩段一起**刪掉。
        gate.complete(Unit)
        coVerify(timeout = 5_000) {
            strokeRepo.deleteStrokesByIds(match { it.size == 2 })
        }
        // 兩段在同一個交易裡insert，也只推一個 AddStrokes。
        coVerify(exactly = 2) { strokeRepo.insertStroke(any()) }
        assertTrue("撤完之後 redo 要能接回來", vm.canRedo.value)
        vm.awaitEditsSettled()
    }

    @Test
    fun `未滿兩點的段不落庫也不佔 undo 格的段位`() = runBlocking {
        val strokeRepo = mockk<RoomStrokeRepository>(relaxed = true)
        val vm = buildVm(strokeRepo)

        val ids = vm.saveStrokes(
            segments = listOf(
                seg(twoPoints(20f), 0),
                seg(listOf(StrokePoint(10f, 10f, 4f)), 1)
            ),
            color = Color.Black,
            tool = Tool.PEN,
            baseWidth = 4f,
            frameW = 1000f,
            frameH = 1000f
        )

        assertEquals("回傳必須與 segments 等長對齊", 2, ids.size)
        assertNull("單點段沒有 id", ids[1])
        coVerify(timeout = 5_000, exactly = 1) { strokeRepo.insertStroke(any()) }
        coVerify(timeout = 5_000, exactly = 1) { strokeRepo.insertPoints(any()) }
        vm.awaitEditsSettled()
    }

    /**
     * IO 工作走完再讓 tearDown 還原 Main。
     *
     * `pendingEdits` 是 private，測試不為了可測性改穩定的 ViewModel；反射只讀這個計數。
     * 若少了這一步，最後一次 StateFlow 更新可能在 resetMain 後才喚醒 Main collector，
     * 例外會被下一個使用 runTest 的類別回報（看起來像別人的測試壞了）。
     */
    private suspend fun EditorViewModel.awaitEditsSettled() {
        val field = EditorViewModel::class.java.getDeclaredField("pendingEdits")
        field.isAccessible = true
        @Suppress("UNCHECKED_CAST")
        val pending = field.get(this) as StateFlow<Int>
        withTimeout(5_000) { pending.first { it == 0 } }
    }

    companion object {
        private const val DOC = "file:///storage/emulated/0/Documents/test.pdf"
    }
}
