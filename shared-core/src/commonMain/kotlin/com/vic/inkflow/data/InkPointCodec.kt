package com.vic.inkflow.data

/**
 * 筆跡點位 BLOB 格式的唯一定義：**每點 12 bytes = 3 個 little-endian float32（x, y, width）**。
 *
 * 為什麼要共用：這條格式是平板 Room（`flow_strokes`／`strokes`）、Windows JDBC
 * （`flow_strokes`／`pdf_strokes`）與同步線路共同讀寫的位元組契約。三個平台各自
 * 手寫一次 `ByteBuffer.order(LITTLE_ENDIAN)`，只要有一處順序或欄位寫反，症狀是
 * 「開檔後墨消失或位置錯亂」，而且只有真機看得到。放在 :shared-core 之後，
 * 格式只存在一份，漂移在編譯期就不可能發生。
 *
 * 實作刻意不用 `java.nio.ByteBuffer`：commonMain 沒有 java.*，而且要能編到 iOS。
 */
object InkPointCodec {

    /** x, y, width 各 4 bytes。 */
    const val BYTES_PER_POINT: Int = 12

    /** 扁平三元組（x0,y0,w0, x1,y1,w1, …）→ BLOB。 */
    fun packFlat(values: FloatArray): ByteArray {
        if (values.isEmpty()) return ByteArray(0)
        val out = ByteArray(values.size * 4)
        var o = 0
        for (v in values) {
            val bits = v.toRawBits()
            out[o++] = bits.toByte()
            out[o++] = (bits ushr 8).toByte()
            out[o++] = (bits ushr 16).toByte()
            out[o++] = (bits ushr 24).toByte()
        }
        return out
    }

    /**
     * BLOB → 扁平三元組。
     *
     * 容錯：長度不是 4 的倍數時只解到最後一個完整 float；不是 12 的倍數時，
     * 呼叫端（[unpack]）只取完整點。寧可少畫一點，也不要在開檔路徑拋例外。
     */
    fun unpackFlat(data: ByteArray?): FloatArray {
        if (data == null) return FloatArray(0)
        val count = data.size / 4
        val out = FloatArray(count)
        for (i in 0 until count) {
            val o = i * 4
            val bits =
                (data[o].toInt() and 0xFF) or
                    ((data[o + 1].toInt() and 0xFF) shl 8) or
                    ((data[o + 2].toInt() and 0xFF) shl 16) or
                    ((data[o + 3].toInt() and 0xFF) shl 24)
            out[i] = Float.fromBits(bits)
        }
        return out
    }

    /** model 點 → BLOB。呼叫端保證 [points] 屬於同一筆。 */
    fun pack(points: List<Point>): ByteArray {
        if (points.isEmpty()) return ByteArray(0)
        val flat = FloatArray(points.size * 3)
        for ((i, p) in points.withIndex()) {
            flat[i * 3] = p.x
            flat[i * 3 + 1] = p.y
            flat[i * 3 + 2] = p.width
        }
        return packFlat(flat)
    }

    /**
     * BLOB → model 點。[strokeId] 由呼叫端提供（BLOB 裡不存）。
     * 解包後的 `id` 是 0..n-1 的索引，保留「順序即筆劃順序」的語意。
     */
    fun unpack(strokeId: String, data: ByteArray?): List<Point> {
        val flat = unpackFlat(data)
        val count = flat.size / 3
        val out = ArrayList<Point>(count)
        for (i in 0 until count) {
            out.add(
                Point(
                    id = i.toLong(),
                    strokeId = strokeId,
                    x = flat[i * 3],
                    y = flat[i * 3 + 1],
                    width = flat[i * 3 + 2]
                )
            )
        }
        return out
    }
}
