package com.vic.inkflow.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vic.inkflow.data.store.DocumentSource
import com.vic.inkflow.json.Json
import com.vic.inkflow.json.JsonValue

/** One freehand stroke in editor-local coordinates (points are page fractions 0..1). */
data class IosStroke(
    val colorArgb: Int,
    val width: Float,
    val points: List<Pair<Float, Float>>
)

/**
 * Persistence for the M2 note canvas. The file format is a small JSON document
 * using the shared [Json] reader/writer, so Android/Windows can read the same
 * file once M1's note format is unified.
 */
class IosEditorState(private val source: DocumentSource) {

    suspend fun load(uri: String): List<IosStroke> = withContext(Dispatchers.Default) {
        val size = source.sizeOf(uri) ?: 0L
        if (size <= 0L) return@withContext emptyList()
        val bytes = source.read(uri, 0, size.toInt().coerceAtMost(8 * 1024 * 1024)) ?: return@withContext emptyList()
        val root = Json.parse(bytes.decodeToString()) as? JsonValue.Obj ?: return@withContext emptyList()
        val strokes = root.fields["strokes"] as? JsonValue.Arr ?: return@withContext emptyList()
        strokes.items.mapNotNull { item ->
            val obj = item as? JsonValue.Obj ?: return@mapNotNull null
            val color = (obj.fields["color"] as? JsonValue.Num)?.value?.toInt() ?: 0
            val width = (obj.fields["width"] as? JsonValue.Num)?.value?.toFloat() ?: 4f
            val pts = (obj.fields["points"] as? JsonValue.Arr)?.items.orEmpty()
            val points = pts.mapNotNull { p ->
                val arr = p as? JsonValue.Arr ?: return@mapNotNull null
                val x = (arr.items.getOrNull(0) as? JsonValue.Num)?.value?.toFloat() ?: return@mapNotNull null
                val y = (arr.items.getOrNull(1) as? JsonValue.Num)?.value?.toFloat() ?: return@mapNotNull null
                Pair(x, y)
            }
            if (points.size < 2) null else IosStroke(color, width, points)
        }
    }

    suspend fun save(uri: String, strokes: List<IosStroke>) = withContext(Dispatchers.Default) {
        val arr = strokes.map { s ->
            JsonValue.Obj(
                mapOf(
                    "color" to JsonValue.Num(s.colorArgb.toDouble()),
                    "width" to JsonValue.Num(s.width.toDouble()),
                    "points" to JsonValue.Arr(
                        s.points.map { (x, y) -> JsonValue.Arr(listOf(JsonValue.Num(x.toDouble()), JsonValue.Num(y.toDouble()))) }
                    )
                )
            )
        }
        val root = JsonValue.Obj(mapOf("version" to JsonValue.Num(1.0), "strokes" to JsonValue.Arr(arr)))
        source.write(uri, Json.write(root).encodeToByteArray())
    }
}
