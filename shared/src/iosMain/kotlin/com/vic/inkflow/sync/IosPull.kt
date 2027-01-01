package com.vic.inkflow.sync

import com.vic.inkflow.data.store.DocumentSource
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSFileHandle
import platform.Foundation.dataWithBytes
import platform.Foundation.fileHandleForUpdatingAtPath
import platform.Foundation.writeData
import platform.Foundation.seekToFileOffset
import platform.Foundation.closeFile

/**
 * Pull side of the iOS sync (M2): streams `file_data` slices into a local
 * document = the mirror of Push (`upsert_stroke`). Large PDFs are written with
 * a seek handle, never held whole in memory.
 */
@OptIn(ExperimentalForeignApi::class)
class IosPull(private val client: IosSyncClient) {

    /**
     * Pulls [documentUri] into [source] as [localFileName]. Returns the local
     * URI, or null on failure. Chunk size is 256 KiB.
     */
    suspend fun pullDocument(
        documentUri: String,
        source: DocumentSource,
        localFileName: String,
        chunkSize: Int = 256 * 1024,
        onBytes: (Long) -> Unit = {}
    ): String? = withContext(Dispatchers.Default) {
        val target = source.create(localFileName)
        val path = target.removePrefix("file://")
        val handle = NSFileHandle.fileHandleForUpdatingAtPath(path) ?: return@withContext null
        try {
            var offset = 0L
            while (true) {
                val chunk = client.fileData(documentUri, offset, chunkSize) ?: return@withContext null
                if (chunk.isEmpty()) break
                if (offset > 0) handle.seekToFileOffset(offset.toULong())
                handle.writeData(chunk.toNSData())
                offset += chunk.size
                onBytes(offset)
            }
            target
        } finally {
            handle.closeFile()
        }
    }



    /**
     * Pulls a document's strokes (`stroke_delta`) and converts the shared
     * `StrokeWithSamples` JSON into the iOS note JSON (pages → strokes).
     * Uses the shared Json parser; returns the number of strokes written, or
     * null when the request failed.
     */
    suspend fun pullStrokesToNote(
        documentUri: String,
        source: DocumentSource,
        localFileName: String
    ): Int? {
        val raw = client.strokeDelta(documentUri) ?: return null
        val root = com.vic.inkflow.json.Json.parse(raw) as? com.vic.inkflow.json.JsonValue.Obj ?: return null
        // `payload` is normally a JSON string (Gson-style nested), but accept an object too.
        val payloadJson: com.vic.inkflow.json.JsonValue.Obj = when (val payload = root.fields["payload"]) {
            is com.vic.inkflow.json.JsonValue.Str ->
                com.vic.inkflow.json.Json.parse(payload.value) as? com.vic.inkflow.json.JsonValue.Obj ?: return null
            is com.vic.inkflow.json.JsonValue.Obj -> payload
            else -> return null
        }
        val strokesArr = payloadJson.fields["strokes"] as? com.vic.inkflow.json.JsonValue.Arr
            ?: return null
        val byPage = LinkedHashMap<Int, MutableList<com.vic.inkflow.ui.IosStroke>>()
        for (item in strokesArr.items) {
            val obj = item as? com.vic.inkflow.json.JsonValue.Obj ?: continue
            val page = (obj.fields["pageIndex"] as? com.vic.inkflow.json.JsonValue.Num)?.value?.toInt() ?: 0
            val color = (obj.fields["color"] as? com.vic.inkflow.json.JsonValue.Num)?.value?.toInt() ?: 0
            val width = (obj.fields["strokeWidth"] as? com.vic.inkflow.json.JsonValue.Num)?.value?.toFloat() ?: 4f
            val samplesArr = obj.fields["samples"] as? com.vic.inkflow.json.JsonValue.Arr ?: continue
            val points = samplesArr.items.mapNotNull { sp ->
                val so = sp as? com.vic.inkflow.json.JsonValue.Obj ?: return@mapNotNull null
                val x = (so.fields["x"] as? com.vic.inkflow.json.JsonValue.Num)?.value?.toFloat() ?: return@mapNotNull null
                val y = (so.fields["y"] as? com.vic.inkflow.json.JsonValue.Num)?.value?.toFloat() ?: return@mapNotNull null
                val w = (so.fields["w"] as? com.vic.inkflow.json.JsonValue.Num)?.value?.toFloat() ?: width
                com.vic.inkflow.ui.IosSample(x, y, w)
            }
            if (points.size < 2) continue
            val highlighter = (obj.fields["isHighlighter"] as? com.vic.inkflow.json.JsonValue.Bool)?.value ?: false
            byPage.getOrPut(page) { mutableListOf() }
                .add(com.vic.inkflow.ui.IosStroke(color, width, points, highlighter))
        }
        val editor = com.vic.inkflow.ui.IosEditorState(source)
        editor.saveAllPages(source.create(localFileName), byPage.mapValues { it.value.toList() })
        return byPage.values.sumOf { it.size }
    }

    private fun ByteArray.toNSData(): NSData =
        if (isEmpty()) NSData()
        else usePinned { pinned -> NSData.dataWithBytes(pinned.addressOf(0), size.toULong()) }
}
