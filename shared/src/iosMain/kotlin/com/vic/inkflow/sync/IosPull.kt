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

    private fun ByteArray.toNSData(): NSData =
        if (isEmpty()) NSData()
        else usePinned { pinned -> NSData.dataWithBytes(pinned.addressOf(0), size.toULong()) }
}
