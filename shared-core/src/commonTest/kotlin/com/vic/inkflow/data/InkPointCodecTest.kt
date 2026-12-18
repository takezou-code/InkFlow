package com.vic.inkflow.data

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * 位元組契約的守門測試：平板 Room、Windows JDBC、同步線路都依賴這條格式。
 * 除了來回一致，還釘住**絕對位元組**（little-endian），避免「兩端一起錯」。
 */
class InkPointCodecTest {

    @Test
    fun `golden bytes are little-endian float32 triples`() {
        // 1.0f = 0x3F800000, 2.0f = 0x40000000, -0.0f = 0x80000000
        val bytes = InkPointCodec.packFlat(floatArrayOf(1f, 2f, -0.0f))
        val expected = byteArrayOf(
            0x00, 0x00, 0x80.toByte(), 0x3F,
            0x00, 0x00, 0x00, 0x40,
            0x00, 0x00, 0x00, 0x80.toByte()
        )
        assertContentEquals(expected, bytes)
    }

    @Test
    fun `roundtrip preserves every float bit`() {
        val src = floatArrayOf(0.1f, -3.25f, 1e-7f, 12345.678f, -0f)
        assertContentEquals(src, InkPointCodec.unpackFlat(InkPointCodec.packFlat(src)))
    }

    @Test
    fun `model points roundtrip with index ids and caller stroke id`() {
        val src = listOf(
            Point(id = 99, strokeId = "ignored", x = 1.5f, y = -2.5f, width = 0.25f),
            Point(id = 7, strokeId = "ignored", x = 3f, y = 4f, width = 5f)
        )
        val out = InkPointCodec.unpack("stroke-x", InkPointCodec.pack(src))
        assertEquals(2, out.size)
        out.forEachIndexed { i, p ->
            assertEquals(src[i].x, p.x)
            assertEquals(src[i].y, p.y)
            assertEquals(src[i].width, p.width)
            assertEquals(i.toLong(), p.id)
            assertEquals("stroke-x", p.strokeId)
        }
    }

    @Test
    fun `truncated blob decodes only whole points instead of throwing`() {
        val bytes = InkPointCodec.packFlat(floatArrayOf(1f, 2f, 3f, 4f, 5f, 6f))
        val cut = bytes.copyOf(bytes.size - 5)
        val flat = InkPointCodec.unpackFlat(cut)
        // 19 bytes → 4 個完整 float → 1 個完整點
        assertEquals(4, flat.size)
        assertEquals(1, InkPointCodec.unpack("s", cut).size)
        assertEquals(1f, flat[0])
    }

    @Test
    fun `empty and null inputs are safe`() {
        assertEquals(0, InkPointCodec.packFlat(FloatArray(0)).size)
        assertEquals(0, InkPointCodec.pack(emptyList()).size)
        assertTrue(InkPointCodec.unpack("s", null).isEmpty())
        assertTrue(InkPointCodec.unpack("s", ByteArray(0)).isEmpty())
    }
}
