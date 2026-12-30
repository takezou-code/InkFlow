package com.vic.inkflow.ui

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.vic.inkflow.data.store.DocumentSource
import com.vic.inkflow.json.Json
import com.vic.inkflow.json.JsonValue

/** One sample: page fraction (0..1) plus its drawn width in points. */
data class IosSample(val x: Float, val y: Float, val w: Float)

/** One freehand stroke in editor-local coordinates (points are page fractions 0..1). */
data class IosStroke(
    val colorArgb: Int,
    val width: Float,
    val points: List<IosSample>,
    val isHighlighter: Boolean = false
)

/**
 * Persistence for the note canvas, plus the proposal-op encoding the sync
 * client needs (M2 proposal_submit).
 *
 * The file format is a small JSON document using the shared [Json] reader and
 * writer: `{version, strokes:[{id,color,width,points:[[x,y,w],…]}]}`.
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
            val highlighter = (obj.fields["highlighter"] as? JsonValue.Bool)?.value ?: false
            val pts = (obj.fields["points"] as? JsonValue.Arr)?.items.orEmpty()
            val points = pts.mapNotNull { p ->
                val arr = p as? JsonValue.Arr ?: return@mapNotNull null
                val x = (arr.items.getOrNull(0) as? JsonValue.Num)?.value?.toFloat() ?: return@mapNotNull null
                val y = (arr.items.getOrNull(1) as? JsonValue.Num)?.value?.toFloat() ?: return@mapNotNull null
                val w = (arr.items.getOrNull(2) as? JsonValue.Num)?.value?.toFloat() ?: width
                IosSample(x, y, w)
            }
            if (points.size < 2) null else IosStroke(color, width, points, highlighter)
        }
    }

    /**
     * Page-aware view: the file is `{version:2, pages:{"0":{strokes:[…]}, …}}`.
     * The flat `{strokes}` shape is read as page 0 for backward compatibility.
     */
    suspend fun loadAllPages(uri: String): Map<Int, List<IosStroke>> = withContext(Dispatchers.Default) {
        val size = source.sizeOf(uri) ?: 0L
        if (size <= 0L) return@withContext emptyMap()
        val bytes = source.read(uri, 0, size.toInt().coerceAtMost(8 * 1024 * 1024)) ?: return@withContext emptyMap()
        val root = Json.parse(bytes.decodeToString()) as? JsonValue.Obj ?: return@withContext emptyMap()
        val pages = root.fields["pages"] as? JsonValue.Obj
        if (pages != null) {
            pages.fields.mapNotNull { (key, value) ->
                val page = key.toIntOrNull() ?: return@mapNotNull null
                page to parseStrokeArray(value)
            }.toMap()
        } else {
            mapOf(0 to parseStrokeArray(root))
        }
    }

    suspend fun saveAllPages(uri: String, pages: Map<Int, List<IosStroke>>) = withContext(Dispatchers.Default) {
        val pageObj = pages.entries.sortedBy { it.key }.joinToString(",") { (page, strokes) ->
            val arr = strokes.mapIndexed { index, st -> strokeToJson(st, index) }.joinToString(",")
            "\"" + page + "\":{\"strokes\":[" + arr + "]}"
        }
        val root = "{\"version\":2,\"pages\":{" + pageObj + "}}"
        source.write(uri, root.encodeToByteArray())
    }

    private fun parseStrokeArray(value: JsonValue): List<IosStroke> {
        val strokes = (value as? JsonValue.Obj)?.fields?.get("strokes") as? JsonValue.Arr
            ?: value as? JsonValue.Arr
            ?: return emptyList()
        return strokes.items.mapNotNull { item ->
            val obj = item as? JsonValue.Obj ?: return@mapNotNull null
            val color = (obj.fields["color"] as? JsonValue.Num)?.value?.toInt() ?: 0
            val width = (obj.fields["width"] as? JsonValue.Num)?.value?.toFloat() ?: 4f
            val highlighter = (obj.fields["highlighter"] as? JsonValue.Bool)?.value ?: false
            val pts = (obj.fields["points"] as? JsonValue.Arr)?.items.orEmpty()
            val points = pts.mapNotNull { p ->
                val arr = p as? JsonValue.Arr ?: return@mapNotNull null
                val x = (arr.items.getOrNull(0) as? JsonValue.Num)?.value?.toFloat() ?: return@mapNotNull null
                val y = (arr.items.getOrNull(1) as? JsonValue.Num)?.value?.toFloat() ?: return@mapNotNull null
                val w = (arr.items.getOrNull(2) as? JsonValue.Num)?.value?.toFloat() ?: width
                IosSample(x, y, w)
            }
            if (points.size < 2) null else IosStroke(color, width, points, highlighter)
        }
    }

    private fun strokeToJson(s: IosStroke, index: Int): String {
        val obj = JsonValue.Obj(
            mapOf(
                "id" to JsonValue.Str(strokeId(index)),
                "color" to JsonValue.Num(s.colorArgb.toDouble()),
                "width" to JsonValue.Num(s.width.toDouble()),
                "points" to JsonValue.Arr(
                    s.points.map { p ->
                        JsonValue.Arr(
                            listOf(JsonValue.Num(p.x.toDouble()), JsonValue.Num(p.y.toDouble()), JsonValue.Num(p.w.toDouble()))
                        )
                    }
                )
            )
        )
        return Json.write(obj)
    }

    suspend fun save(uri: String, strokes: List<IosStroke>) = withContext(Dispatchers.Default) {
        val arr = strokes.mapIndexed { index, s ->
            JsonValue.Obj(
                mapOf(
                    "id" to JsonValue.Str(strokeId(index)),
                    "color" to JsonValue.Num(s.colorArgb.toDouble()),
                    "width" to JsonValue.Num(s.width.toDouble()),
                    "highlighter" to JsonValue.Bool(s.isHighlighter),
                    "points" to JsonValue.Arr(
                        s.points.map { p ->
                            JsonValue.Arr(
                                listOf(
                                    JsonValue.Num(p.x.toDouble()),
                                    JsonValue.Num(p.y.toDouble()),
                                    JsonValue.Num(p.w.toDouble())
                                )
                            )
                        }
                    )
                )
            )
        }
        val root = JsonValue.Obj(mapOf("version" to JsonValue.Num(1.0), "strokes" to JsonValue.Arr(arr)))
        source.write(uri, Json.write(root).encodeToByteArray())
    }

    /**
     * Builds the `StrokeWithSamples`-shaped JSON the tablet's `upsert_stroke`
     * proposal op expects: samples (with per-sample width), bounding box,
     * color, base width.
     */
    fun strokeJson(documentUri: String, pageIndex: Int, stroke: IosStroke, index: Int = 0): String {
        val xs = stroke.points.map { it.x }
        val ys = stroke.points.map { it.y }
        val samples = stroke.points.joinToString(",") { p ->
            """{"x":${p.x},"y":${p.y},"w":${p.w}}"""
        }
        val id = strokeId(index)
        val tool = if (stroke.isHighlighter) "HIGHLIGHTER" else "PEN"
        return """{"id":${q(id)},"documentUri":${q(documentUri)},"pageIndex":$pageIndex,"color":${stroke.colorArgb},"strokeWidth":${stroke.width},"boundsLeft":${xs.minOrNull() ?: 0f},"boundsTop":${ys.minOrNull() ?: 0f},"boundsRight":${xs.maxOrNull() ?: 0f},"boundsBottom":${ys.maxOrNull() ?: 0f},"isHighlighter":${stroke.isHighlighter},"toolKind":${q(tool)},"samples":[$samples]}"""
    }

    private fun strokeId(index: Int): String = "ios-note-$index"

    private fun q(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
