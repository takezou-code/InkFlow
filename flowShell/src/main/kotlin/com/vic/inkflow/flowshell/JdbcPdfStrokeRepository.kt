package com.vic.inkflow.flowshell

import com.google.gson.Gson
import com.google.gson.JsonArray
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.sql.Connection

/** 與 webui PdfInkStroke 同構；點位為頁面歸一化座標（0..1）。 */
data class PdfStrokePointDto(
    val x: Double? = null,
    val y: Double? = null,
    val w: Double? = null
)

data class PdfStrokeDto(
    val id: String? = null,
    val page: Int? = null,
    val color: String? = null,
    val width: Double? = null,
    val points: List<PdfStrokePointDto>? = null
)

/**
 * M4b：PDF 手寫筆跡的桌面存取邊界。
 * 點位 BLOB 與 [JdbcFlowStrokeRepository] 同格式（12 bytes/點，little-endian float32）。
 */
class JdbcPdfStrokeRepository(private val connection: Connection) {

    private val gson = Gson()

    fun listJson(docUri: String): JsonArray {
        val out = JsonArray()
        connection.prepareStatement(
            "SELECT id, page, color, stroke_width, data FROM pdf_strokes WHERE doc_uri = ? ORDER BY created_at ASC"
        ).use { ps ->
            ps.setString(1, docUri)
            ps.executeQuery().use { rs ->
                while (rs.next()) {
                    val stroke = PdfStrokeDto(
                        id = rs.getString("id"),
                        page = rs.getInt("page"),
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

    fun replaceFromJson(docUri: String, strokes: JsonArray) {
        val parsed = ArrayList<PdfStrokeDto>()
        for (el in strokes) {
            runCatching { gson.fromJson(el, PdfStrokeDto::class.java) }
                .getOrNull()
                ?.takeIf { it.id?.isNotBlank() == true && (it.page ?: 0) > 0 }
                ?.let { parsed += it }
        }
        val previous = connection.autoCommit
        connection.autoCommit = false
        try {
            connection.prepareStatement("DELETE FROM pdf_strokes WHERE doc_uri = ?").use { ps ->
                ps.setString(1, docUri)
                ps.executeUpdate()
            }
            connection.prepareStatement(
                "INSERT INTO pdf_strokes (id, doc_uri, page, color, stroke_width, count, data, created_at) " +
                    "VALUES (?, ?, ?, ?, ?, ?, ?, ?)"
            ).use { ps ->
                for (s in parsed) {
                    val points = s.points ?: emptyList()
                    ps.setString(1, s.id)
                    ps.setString(2, docUri)
                    ps.setInt(3, s.page ?: 1)
                    ps.setString(4, s.color?.takeIf { it.isNotBlank() } ?: "#cf222e")
                    ps.setDouble(5, s.width ?: 2.5)
                    ps.setInt(6, points.size)
                    ps.setBytes(7, pack(points))
                    ps.setLong(8, System.currentTimeMillis())
                    ps.addBatch()
                }
                ps.executeBatch()
            }
            connection.commit()
        } catch (e: Exception) {
            runCatching { connection.rollback() }
            throw e
        } finally {
            connection.autoCommit = previous
        }
    }

    fun deleteForDoc(docUri: String) {
        connection.prepareStatement("DELETE FROM pdf_strokes WHERE doc_uri = ?").use { ps ->
            ps.setString(1, docUri)
            ps.executeUpdate()
        }
    }

    private fun pack(points: List<PdfStrokePointDto>): ByteArray {
        if (points.isEmpty()) return ByteArray(0)
        val buf = ByteBuffer.allocate(points.size * 12).order(ByteOrder.LITTLE_ENDIAN)
        for (p in points) {
            buf.putFloat((p.x ?: 0.0).toFloat())
            buf.putFloat((p.y ?: 0.0).toFloat())
            buf.putFloat((p.w ?: 0.0).toFloat())
        }
        return buf.array()
    }

    private fun unpack(data: ByteArray?): List<PdfStrokePointDto> {
        if (data == null || data.size < 12) return emptyList()
        val buf = ByteBuffer.wrap(data).order(ByteOrder.LITTLE_ENDIAN)
        val count = data.size / 12
        val out = ArrayList<PdfStrokePointDto>(count)
        for (i in 0 until count) {
            out += PdfStrokePointDto(
                x = buf.getFloat().toDouble(),
                y = buf.getFloat().toDouble(),
                w = buf.getFloat().toDouble()
            )
        }
        return out
    }
}
