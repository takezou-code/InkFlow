package com.vic.inkflow.data.repository

import androidx.room.withTransaction
import com.vic.inkflow.data.AppDatabase
import com.vic.inkflow.data.MergeVersion
import com.vic.inkflow.data.PageStrokeCount
import com.vic.inkflow.data.Stroke
import com.vic.inkflow.data.StrokeDao
import com.vic.inkflow.data.StrokeVersionRow
import com.vic.inkflow.data.StrokeWithSamples
import com.vic.inkflow.data.toModel
import com.vic.inkflow.data.toRow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * 筆跡資料存取邊界的 **Room 實作**。
 *
 * 介面在 `:shared`（`StrokeRepository`），講共用文件模型；這裡是儲存的形狀。
 * 映射發生在邊界：進來是模型，出去是 row。
 *
 * [db] 只在 [saveStrokeWithPoints] 需要（跨 stroke+points 兩張表的交易）；
 * 單表操作一律直接委派給 DAO。
 */
class RoomStrokeRepository(
    private val db: AppDatabase,
    private val dao: StrokeDao
) : StrokeRepository {

    override suspend fun insertStroke(stroke: Stroke) = dao.insertStroke(stroke.toRow())

    /**
     * 寫入一筆的所有點。**語意是「覆蓋這一筆的點」**，不是 append：
     * 所有呼叫端都在 `insertStroke` 之後、或用 `replaceStrokeSnapshots` 先刪再寫，
     * 因此同一批點必然屬於同一個 strokeId（v34 起一筆一列 BLOB，重複呼叫會整筆覆蓋）。
     */
    suspend fun insertPoints(points: List<com.vic.inkflow.data.Point>) {
        if (points.isEmpty()) return
        // 依 strokeId 分組後打包：正常情況只有一組（一筆一個交易），
        // 分組是為了讓「不小心傳了兩筆」也不會互相覆蓋成錯誤資料。
        val rows = points.groupBy { it.strokeId }.map { (strokeId, pts) ->
            com.vic.inkflow.data.StrokeSamplesEntity(
                strokeId = strokeId,
                count = pts.size,
                data = com.vic.inkflow.data.StrokeSamplesCodec.pack(pts)
            )
        }
        dao.insertSamples(rows)
    }

    override suspend fun saveStrokeWithPoints(stroke: Stroke, points: List<com.vic.inkflow.data.Point>) {
        db.withTransaction {
            dao.insertStroke(stroke.toRow())
            insertPoints(points)
        }
    }

    override fun getStrokesForPage(documentUri: String, pageIndex: Int): Flow<List<StrokeWithSamples>> =
        dao.getStrokeRowsForPage(documentUri, pageIndex).map { strokes ->
            if (strokes.isEmpty()) {
                emptyList()
            } else {
                assemble(strokes, dao.getSamplesForPage(documentUri, pageIndex))
            }
        }

    override suspend fun getStrokesForPageSync(documentUri: String, pageIndex: Int): List<StrokeWithSamples> {
        val strokes = dao.getStrokeRowsForPageSync(documentUri, pageIndex)
        if (strokes.isEmpty()) return emptyList()
        return assemble(strokes, dao.getSamplesForPage(documentUri, pageIndex))
    }

    /**
     * 把 strokes 與它們的點位 BLOB 組回模型。
     *
     * v34 過渡期：還沒有 BLOB 的筆（背景搬遷尚未處理到）走舊 `points` 表 fallback，
     * 一次只查那一筆的 x/y/width——沒有 per-row String，記憶體有界。
     * 搬遷完成後這條分支自然消失，不需要改任何程式。
     */
    private suspend fun assemble(
        strokes: List<com.vic.inkflow.data.StrokeEntity>,
        samples: List<com.vic.inkflow.data.StrokeSamplesEntity>
    ): List<StrokeWithSamples> {
        val byId = samples.associateBy { it.strokeId }
        return strokes.map { s ->
            val packed = byId[s.id]
            StrokeWithSamples(
                stroke = s.toModel(),
                points = if (packed != null) {
                    com.vic.inkflow.data.StrokeSamplesCodec.unpack(s.id, packed.data)
                } else {
                    legacyPoints(s.id)
                }
            )
        }
    }

    private suspend fun legacyPoints(strokeId: String): List<com.vic.inkflow.data.Point> {
        val rows = dao.getLegacyPointRows(strokeId)
        if (rows.isEmpty()) return emptyList()
        return rows.mapIndexed { i, r ->
            com.vic.inkflow.data.Point(
                id = i.toLong(),
                strokeId = strokeId,
                x = r.x,
                y = r.y,
                width = r.width
            )
        }
    }

    override suspend fun strokeBottomY(documentUri: String, pageIndex: Int): Float =
        dao.strokeBottomY(documentUri, pageIndex)

    override suspend fun hasLiveStrokes(documentUri: String, pageIndex: Int): Boolean =
        dao.hasLiveStrokes(documentUri, pageIndex)

    override suspend fun getAllStrokesForDocument(documentUri: String): List<StrokeWithSamples> {
        val strokes = dao.getStrokeRowsForDocument(documentUri)
        if (strokes.isEmpty()) return emptyList()
        return assemble(strokes, dao.getSamplesForDocument(documentUri))
    }

    override suspend fun getStrokesForRange(documentUri: String, y0: Float, y1: Float): List<StrokeWithSamples> {
        val strokes = dao.getStrokeRowsForRange(documentUri, y0, y1)
        if (strokes.isEmpty()) return emptyList()
        return assemble(strokes, dao.getSamplesForRange(documentUri, y0, y1))
    }

    override suspend fun countStrokesByPage(documentUri: String): List<PageStrokeCount> =
        dao.countStrokesByPage(documentUri)

    override suspend fun deleteStrokesByIds(strokeIds: List<String>): Int =
        dao.deleteStrokesByIds(strokeIds)

    override suspend fun tombstoneStrokesByIds(strokeIds: List<String>): Int {
        if (strokeIds.isEmpty()) return 0
        // 點也一起收：墓碑讓列留下來，但 points 若留著就是純浪費——這筆已經不存在了，
        // 沒有任何仲裁會去比對它的點。留著只會讓 points 表隨刪除次數無限膨脹。
        //
        // 同一交易：UPDATE＋DELETE 各自 auto-commit 就是兩次 fsync；橡皮擦最高
        // 40 批／秒（24ms 節流），fsync 次數直接決定連擦跟不跟得上手指。
        return db.withTransaction {
            val tombstoned = dao.tombstoneStrokes(strokeIds, System.currentTimeMillis(), MergeVersion.nextNonce())
            if (tombstoned > 0) dao.deleteSamplesForTombstoned(strokeIds)
            tombstoned
        }
    }

    override suspend fun clearPage(documentUri: String, pageIndex: Int): Int =
        dao.clearPage(documentUri, pageIndex)

    override suspend fun deleteStrokesForDocument(documentUri: String) =
        dao.deleteStrokesForDocument(documentUri)

    override suspend fun deletePointsForStroke(strokeId: String) = dao.deleteSamplesForStroke(strokeId)

    override suspend fun shiftPageIndicesDown(documentUri: String, deletedPageIndex: Int) =
        dao.shiftPageIndicesDown(documentUri, deletedPageIndex)

    override suspend fun shiftPageIndicesUp(documentUri: String, startingIndex: Int, amount: Int) =
        dao.shiftPageIndicesUp(documentUri, startingIndex, amount)

    override suspend fun moveToTempIndex(documentUri: String, fromIndex: Int, tempIndex: Int) =
        dao.moveToTempIndex(documentUri, fromIndex, tempIndex)

    override suspend fun shiftForMoveDown(documentUri: String, fromIndex: Int, toIndex: Int) =
        dao.shiftForMoveDown(documentUri, fromIndex, toIndex)

    override suspend fun shiftForMoveUp(documentUri: String, fromIndex: Int, toIndex: Int) =
        dao.shiftForMoveUp(documentUri, fromIndex, toIndex)

    override suspend fun shiftDocYBelow(documentUri: String, yThreshold: Float, dy: Float): Int =
        dao.shiftDocYBelow(documentUri, yThreshold, dy)

    override suspend fun shiftDocYRange(documentUri: String, y0: Float, y1: Float, dy: Float): Int =
        dao.shiftDocYRange(documentUri, y0, y1, dy)

    override suspend fun countMissingDocY(documentUri: String): Int = dao.countMissingDocY(documentUri)

    override suspend fun backfillStrokeDocY(documentUri: String, stride: Float): Int =
        dao.backfillStrokeDocY(documentUri, stride)

    override suspend fun countStrokeDocMismatch(documentUri: String, stride: Float): Int =
        dao.countStrokeDocMismatch(documentUri, stride)

    override suspend fun bumpStrokeVersion(id: String): Int = dao.bumpStrokeVersion(id, MergeVersion.nextNonce())

    /**
     * 快照整批覆蓋＋序號前進（移動／縮放的寫入漏斗）。
     *
     * **不能只覆蓋不 bump。** 呼叫端傳進來的 swp.stroke 帶的是讀取時的**舊 version**，
     * 只覆蓋不前進，仲裁就再也看不出這筆被改過。筆數、座標都變了但 version 不動，
     * 正是「修改 vs 修改時平板恆輸」的那個 bug。
     *
     * **已存在的列走 UPDATE，不走 REPLACE。** 這不是風格問題：`insertStroke` 是
     * `INSERT OR REPLACE`，而主鍵是 TEXT → REPLACE 等於 DELETE＋INSERT，rowid 會變。
     * 頁面查詢沒有 ORDER BY，渲染順序就是 rowid 插入序（`StrokePipeline` 已用這個
     * 前提接樂觀筆），所以 REPLACE 一次＝把這筆搬到所有筆跡的最上層。橡皮擦 undo
     * （列還在，只是墓碑）與套索移動／縮放（列一直在）都會經過這裡——使用者回報的
     * 「undo 之後筆畫順序錯亂」就是這樣來的。UPDATE 保 rowid，z 序不動。
     *
     * 真的不在表裡的（AddStroke 的 redo、本機自生自滅的複製品）才 INSERT：那些
     * 本來就該回到最上層。
     *
     * 為什麼在同一個交易里：bump 的 UPDATE 讀的是 SQLite 在寫入當下的舊值（見
     * [StrokeDao.bumpStrokeVersion] 的註解），覆蓋與遞增必須原子，否則中間插入的
     * 同步交易會讓序號算錯。
     *
     * 空快照不 bump：replaceStrokeSnapshots 的呼叫端都先判了非空才進來，這裡不再
     * 設防，保持單一職責。
     */
    override suspend fun replaceStrokeSnapshots(snapshots: List<StrokeWithSamples>) {
        db.withTransaction {
            snapshots.forEach { swp ->
                // 序號要從**資料庫當下的值** +1，不能靠快照裡帶的版號。
                // 快照是圈選當下讀出來的：同一組選取連續移動第二次，快照還是同一個舊版號，
                // REPLACE 先把序號蓋回舊值、再 +1 又回到上一個寫入的數字——本機看是「沒改過」，
                // 頁流指紋（id + version）不變 → distinctUntilChanged 把這次移動整筆吃掉，
                // 畫面停在第一次的位置（實機 2026-11-16：第 1 次會動，第 2 次以後不動）。
                //
                // 墓碑也算「存在」：`getStrokeVersion` 不看 deletedAt，橡皮擦 undo 要的
                // 正是把墓碑那一列就地復活（rowid 不變），不是插一列新的。
                val existing = dao.getStrokeVersion(swp.stroke.id)
                val row = swp.stroke.toRow().copy(
                    version = (existing?.version ?: swp.stroke.version) + 1,
                    versionNonce = MergeVersion.nextNonce()
                )
                dao.deleteSamplesForStroke(swp.stroke.id)
                // 已存在就就地改（保 rowid＝保 z 序）；只有真的不在表裡才插入。
                // 交易內照理不會有「查到之後被刪掉」，仍以 affected rows 兜底：
                // 回 0 就補插，寧可多一列也不要讓 undo 靜默吃掉一筆墨。
                val updatedInPlace = existing != null && dao.updateStroke(row) > 0
                if (!updatedInPlace) {
                    dao.insertStroke(row)
                }
                insertPoints(swp.points)
            }
        }
    }

    override suspend fun getStrokeVersions(documentUri: String): List<StrokeVersionRow> = dao.getStrokeVersions(documentUri)

    override suspend fun getStrokeVersion(id: String): StrokeVersionRow? = dao.getStrokeVersion(id)

    override suspend fun countLiveStrokes(documentUri: String): Int = dao.countLiveStrokes(documentUri)

    override suspend fun purgeTombstonedStrokes(cutoff: Long): Int = dao.purgeTombstonedStrokes(cutoff)

    override suspend fun tombstoneStrokes(strokeIds: List<String>): Int =
        dao.tombstoneStrokes(strokeIds, System.currentTimeMillis(), MergeVersion.nextNonce())

    override suspend fun reviveStrokes(strokeIds: List<String>): Int = dao.reviveStrokes(strokeIds)
}
