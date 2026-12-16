package com.vic.inkflow.data.repository

import androidx.room.withTransaction
import com.vic.inkflow.data.AppDatabase
import com.vic.inkflow.data.FlowStrokeDao
import com.vic.inkflow.data.FlowStrokeEntity
import com.vic.inkflow.data.Point
import com.vic.inkflow.data.StrokeSamplesCodec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

/** SQLite 變數上限 999：IN (...) 查詢／刪除分批大小。 */
private const val IN_CHUNK = 500

/**
 * Flow 手寫筆跡的 Android 存取邊界（D11）。
 *
 * 與 webui 的線格式完全一致：
 * `{"id","anchor":{"key","hint","left","top"},"color","width","points":[{"dx","dy","w"}]}`。
 * 點位打包進 [StrokeSamplesCodec] 的 BLOB（12 bytes/點），不另寫一套 codec。
 * 執行緒自保：所有 suspend 函式自行 withContext(IO)。
 */
class RoomFlowStrokeRepository(
    private val db: AppDatabase,
    private val dao: FlowStrokeDao
) {

    suspend fun listJson(docId: String): JSONArray = withContext(Dispatchers.IO) {
        val out = JSONArray()
        for (stroke in dao.list(docId)) out.put(stroke.toJson())
        out
    }

    /** 整份文件一次覆寫（低頻整體式，D8）；壞掉的筆直接略過，不讓整包寫入失敗。 */
    suspend fun replaceFromJson(docId: String, strokes: JSONArray) = withContext(Dispatchers.IO) {
        val entities = parseEntities(docId, strokes)
        db.withTransaction {
            dao.deleteAll(docId)
            if (entities.isNotEmpty()) dao.upsertAll(entities)
        }
    }

    /**
     * 增量寫入：只新增／更新送來的筆。
     *
     * 既有列走 [FlowStrokeDao.update]（依 primary key，不動 rowid＝z 序、保留 created_at）；
     * 新筆才 insert。壞掉的筆個別略過，不讓整包失敗（與 [replaceFromJson] 同）。
     */
    suspend fun upsertFromJson(docId: String, strokes: JSONArray) = withContext(Dispatchers.IO) {
        val incoming = parseEntities(docId, strokes)
        if (incoming.isEmpty()) return@withContext
        db.withTransaction {
            // SQLite 變數上限 999：分批查既有列。
            val existing = HashMap<String, FlowStrokeEntity>()
            for (chunk in incoming.map { it.id }.chunked(IN_CHUNK)) {
                for (row in dao.listByIds(docId, chunk)) existing[row.id] = row
            }
            val inserts = ArrayList<FlowStrokeEntity>()
            val updates = ArrayList<FlowStrokeEntity>()
            for (entity in incoming) {
                val old = existing[entity.id]
                if (old == null) inserts += entity
                else updates += entity.copy(createdAt = old.createdAt)
            }
            if (inserts.isNotEmpty()) dao.upsertAll(inserts)
            if (updates.isNotEmpty()) dao.update(updates)
        }
    }

    /** 增量刪除：只刪指定 id（分批，避免超過 SQLite 變數上限）。 */
    suspend fun deleteIds(docId: String, ids: List<String>) = withContext(Dispatchers.IO) {
        for (chunk in ids.chunked(IN_CHUNK)) dao.deleteIds(docId, chunk)
    }

    private fun parseEntities(docId: String, strokes: JSONArray): List<FlowStrokeEntity> {
        val entities = ArrayList<FlowStrokeEntity>(strokes.length())
        for (i in 0 until strokes.length()) {
            val o = strokes.optJSONObject(i) ?: continue
            entities += parseEntity(docId, o) ?: continue
        }
        return entities
    }

    private fun parseEntity(docId: String, o: JSONObject): FlowStrokeEntity? {
        val id = o.optString("id").takeIf { it.isNotBlank() } ?: return null
        val a = o.optJSONObject("anchor") ?: return null
        val pts = o.optJSONArray("points") ?: JSONArray()
        val points = ArrayList<Point>(pts.length())
        for (j in 0 until pts.length()) {
            val p = pts.optJSONObject(j) ?: continue
            points += Point(
                id = j.toLong(),
                strokeId = id,
                x = p.optDouble("dx", 0.0).toFloat(),
                y = p.optDouble("dy", 0.0).toFloat(),
                width = p.optDouble("w", 0.0).toFloat()
            )
        }
        return FlowStrokeEntity(
            id = id,
            docId = docId,
            anchorKey = a.optString("key"),
            anchorHint = a.optString("hint"),
            anchorLeft = a.optDouble("left", 0.0).toFloat(),
            anchorTop = a.optDouble("top", 0.0).toFloat(),
            color = o.optString("color", "#1f2328"),
            strokeWidth = o.optDouble("width", 2.5).toFloat(),
            count = points.size,
            data = StrokeSamplesCodec.pack(points)
        )
    }

    /** Flow 文件被墓碑化時一併清筆跡，不留孤兒。 */
    suspend fun deleteForDoc(docId: String) = withContext(Dispatchers.IO) {
        dao.deleteAll(docId)
    }

    private fun FlowStrokeEntity.toJson(): JSONObject {
        val anchor = JSONObject()
            .put("key", anchorKey)
            .put("hint", anchorHint)
            .put("left", anchorLeft.toDouble())
            .put("top", anchorTop.toDouble())
        val points = JSONArray()
        for (p in StrokeSamplesCodec.unpack(id, data)) {
            points.put(
                JSONObject()
                    .put("dx", p.x.toDouble())
                    .put("dy", p.y.toDouble())
                    .put("w", p.width.toDouble())
            )
        }
        return JSONObject()
            .put("id", id)
            .put("anchor", anchor)
            .put("color", color)
            .put("width", strokeWidth.toDouble())
            .put("points", points)
    }
}
