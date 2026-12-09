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
        val entities = ArrayList<FlowStrokeEntity>(strokes.length())
        for (i in 0 until strokes.length()) {
            val o = strokes.optJSONObject(i) ?: continue
            val id = o.optString("id").takeIf { it.isNotBlank() } ?: continue
            val a = o.optJSONObject("anchor") ?: continue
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
            entities += FlowStrokeEntity(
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
        db.withTransaction {
            dao.deleteAll(docId)
            if (entities.isNotEmpty()) dao.upsertAll(entities)
        }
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
