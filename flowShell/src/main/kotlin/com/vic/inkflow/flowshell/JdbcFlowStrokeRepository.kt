package com.vic.inkflow.flowshell

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.vic.inkflow.data.InkPointCodec
import java.sql.Connection

/** 與 webui InkStroke 同構（anchor 為巢狀物件，點位用相對偏移 dx/dy/w）。 */
// 欄位刻意可空：Gson 遇到缺欄會直接塞 null（無視 Kotlin 預設值），
// 由 repository 統一補預設，避免 NOT NULL constraint 把整包寫入炸掉。
data class FlowStrokeAnchorDto(
    val key: String? = null,
    val hint: String? = null,
    val left: Double? = null,
    val top: Double? = null
)

data class FlowStrokePointDto(
    val dx: Double? = null,
    val dy: Double? = null,
    val w: Double? = null
)

data class FlowStrokeDto(
    val id: String? = null,
    val anchor: FlowStrokeAnchorDto? = null,
    val color: String? = null,
    val width: Double? = null,
    val points: List<FlowStrokePointDto>? = null
)

/**
 * Flow 手寫筆跡的桌面存取邊界（D11）。與 Android RoomFlowStrokeRepository 同一語意與線格式。
 *
 * 點位 BLOB 格式與 Android StrokeSamplesCodec 逐位元組一致（12 bytes/點：
 * 3 個 little-endian float32 = dx, dy, w）。codec 本身在 :app 且是 internal，
 * 所以這裡重現格式而不是複製類別（格式才是最重要的契約）。
 */
class JdbcFlowStrokeRepository(private val db: SerialDb) {

    // 只在 SerialDb.io 的 DB 執行緒上取用；違反即拋錯（見 SerialDb 說明）。
    private val connection: Connection
        get() {
            db.checkOnDbThread()
            return db.connection
        }

    private val gson = Gson()

    fun listJson(docId: String): JsonArray {
        val out = JsonArray()
        connection.prepareStatement(
            "SELECT id, anchor_key, anchor_hint, anchor_left, anchor_top, color, stroke_width, data " +
                "FROM flow_strokes WHERE doc_id = ? ORDER BY created_at ASC"
        ).use { ps ->
            ps.setString(1, docId)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    val id = rs.getString("id")
                    val anchor = FlowStrokeAnchorDto(
                        key = rs.getString("anchor_key"),
                        hint = rs.getString("anchor_hint"),
                        left = rs.getDouble("anchor_left"),
                        top = rs.getDouble("anchor_top")
                    )
                    val stroke = FlowStrokeDto(
                        id = id,
                        anchor = anchor,
                        color = rs.getString("color"),
                        width = rs.getDouble("stroke_width"),
                        points = unpack(rs.getBytes("data"))
                    )
                    out.add(gson.toJsonTree(stroke))
                }
            }
        }
        return out
    }

    /** 整份文件一次覆寫（低頻整體式，D8）。壞筆略過，不讓整包失敗。 */
    fun replaceFromJson(docId: String, strokes: JsonArray) {
        val parsed = parseStrokes(strokes)
        val previousAutoCommit = connection.autoCommit
        connection.autoCommit = false
        try {
            connection.prepareStatement("DELETE FROM flow_strokes WHERE doc_id = ?").use { ps ->
                ps.setString(1, docId)
                ps.executeUpdate()
            }
            connection.prepareStatement(
                "INSERT INTO flow_strokes " +
                    "(id, doc_id, anchor_key, anchor_hint, anchor_left, anchor_top, color, stroke_width, count, data, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
            ).use { ps ->
                for (s in parsed) {
                    val points = s.points ?: emptyList()
                    ps.setString(1, s.id)
                    ps.setString(2, docId)
                    ps.setString(3, s.anchor?.key ?: "")
                    ps.setString(4, s.anchor?.hint ?: "")
                    ps.setDouble(5, s.anchor?.left ?: 0.0)
                    ps.setDouble(6, s.anchor?.top ?: 0.0)
                    ps.setString(7, s.color?.takeIf { it.isNotBlank() } ?: "#1f2328")
                    ps.setDouble(8, s.width ?: 2.5)
                    ps.setInt(9, points.size)
                    ps.setBytes(10, pack(points))
                    ps.setLong(11, System.currentTimeMillis())
                    ps.addBatch()
                }
                ps.executeBatch()
            }
            connection.commit()
        } catch (e: Exception) {
            runCatching { connection.rollback() }
            throw e
        } finally {
            connection.autoCommit = previousAutoCommit
        }
    }

    /**
     * 增量寫入：既有列 UPDATE（保留 created_at 與 rowid＝z 序），新筆才 INSERT。
     *
     * 為什麼不整列 REPLACE：REPLACE 是刪除＋插入，rowid 會換，疊在一起時的上下層級
     * 與 created_at 都會被重排。
     */
    fun upsertFromJson(docId: String, strokes: JsonArray) {
        val parsed = parseStrokes(strokes)
        if (parsed.isEmpty()) return
        val previousAutoCommit = connection.autoCommit
        connection.autoCommit = false
        try {
            val existing = HashSet<String>()
            connection.prepareStatement("SELECT id FROM flow_strokes WHERE doc_id = ?").use { ps ->
                ps.setString(1, docId)
                ps.executeQuery().use { rs ->
                    while (rs.next()) existing += rs.getString(1)
                }
            }
            val updates = ArrayList<FlowStrokeDto>()
            val inserts = ArrayList<FlowStrokeDto>()
            for (s in parsed) {
                val id = s.id ?: continue
                if (id in existing) updates += s else inserts += s
            }
            applyUpdates(docId, updates)
            applyInserts(docId, inserts)
            connection.commit()
        } catch (e: Exception) {
            runCatching { connection.rollback() }
            throw e
        } finally {
            connection.autoCommit = previousAutoCommit
        }
    }

    private fun applyUpdates(docId: String, updates: List<FlowStrokeDto>) {
        if (updates.isEmpty()) return
        connection.prepareStatement(
            "UPDATE flow_strokes SET anchor_key=?, anchor_hint=?, anchor_left=?, anchor_top=?, " +
                "color=?, stroke_width=?, count=?, data=? WHERE id=? AND doc_id=?"
        ).use { ps ->
            for (s in updates) {
                val points = s.points ?: emptyList()
                ps.setString(1, s.anchor?.key ?: "")
                ps.setString(2, s.anchor?.hint ?: "")
                ps.setDouble(3, s.anchor?.left ?: 0.0)
                ps.setDouble(4, s.anchor?.top ?: 0.0)
                ps.setString(5, s.color?.takeIf { it.isNotBlank() } ?: "#1f2328")
                ps.setDouble(6, s.width ?: 2.5)
                ps.setInt(7, points.size)
                ps.setBytes(8, pack(points))
                ps.setString(9, s.id)
                ps.setString(10, docId)
                ps.addBatch()
            }
            ps.executeBatch()
        }
    }

    private fun applyInserts(docId: String, inserts: List<FlowStrokeDto>) {
        if (inserts.isEmpty()) return
        connection.prepareStatement(
            "INSERT INTO flow_strokes " +
                "(id, doc_id, anchor_key, anchor_hint, anchor_left, anchor_top, color, stroke_width, count, data, created_at) " +
                "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)"
        ).use { ps ->
            for (s in inserts) {
                val points = s.points ?: emptyList()
                ps.setString(1, s.id)
                ps.setString(2, docId)
                ps.setString(3, s.anchor?.key ?: "")
                ps.setString(4, s.anchor?.hint ?: "")
                ps.setDouble(5, s.anchor?.left ?: 0.0)
                ps.setDouble(6, s.anchor?.top ?: 0.0)
                ps.setString(7, s.color?.takeIf { it.isNotBlank() } ?: "#1f2328")
                ps.setDouble(8, s.width ?: 2.5)
                ps.setInt(9, points.size)
                ps.setBytes(10, pack(points))
                ps.setLong(11, System.currentTimeMillis())
                ps.addBatch()
            }
            ps.executeBatch()
        }
    }

    /** 增量刪除：只刪指定 id。 */
    fun deleteIds(docId: String, ids: List<String>) {
        if (ids.isEmpty()) return
        connection.prepareStatement("DELETE FROM flow_strokes WHERE doc_id = ? AND id = ?").use { ps ->
            for (id in ids) {
                ps.setString(1, docId)
                ps.setString(2, id)
                ps.addBatch()
            }
            ps.executeBatch()
        }
    }

    private fun parseStrokes(strokes: JsonArray): List<FlowStrokeDto> {
        val parsed = ArrayList<FlowStrokeDto>()
        for (el in strokes) {
            runCatching { gson.fromJson(el, FlowStrokeDto::class.java) }
                .getOrNull()
                ?.takeIf { it.id?.isNotBlank() == true }
                ?.let { parsed += it }
        }
        return parsed
    }

    /** Flow 文件被墓碑化時一併清筆跡。 */
    fun deleteForDoc(docId: String) {
        connection.prepareStatement("DELETE FROM flow_strokes WHERE doc_id = ?").use { ps ->
            ps.setString(1, docId)
            ps.executeUpdate()
        }
    }

    private fun pack(points: List<FlowStrokePointDto>): ByteArray {
        if (points.isEmpty()) return ByteArray(0)
        val flat = FloatArray(points.size * 3)
        for ((i, p) in points.withIndex()) {
            flat[i * 3] = (p.dx ?: 0.0).toFloat()
            flat[i * 3 + 1] = (p.dy ?: 0.0).toFloat()
            flat[i * 3 + 2] = (p.w ?: 0.0).toFloat()
        }
        return InkPointCodec.packFlat(flat)
    }

    private fun unpack(data: ByteArray?): List<FlowStrokePointDto> {
        val flat = InkPointCodec.unpackFlat(data)
        val count = flat.size / 3
        val out = ArrayList<FlowStrokePointDto>(count)
        for (i in 0 until count) {
            out += FlowStrokePointDto(
                dx = flat[i * 3].toDouble(),
                dy = flat[i * 3 + 1].toDouble(),
                w = flat[i * 3 + 2].toDouble()
            )
        }
        return out
    }
}
