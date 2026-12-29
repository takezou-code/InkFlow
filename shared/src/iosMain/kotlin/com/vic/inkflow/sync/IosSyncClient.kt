package com.vic.inkflow.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A one-shot sync client for iOS (M2).
 *
 * Protocol shape is the tablet's (see `SYNC_PROTOCOL.md` / `TabletSyncServer`):
 *   `[4-byte BE length][UTF-8 JSON]` frames. The first frame is a `handshake`
 *   carrying the pairing code; after that the request types below are available.
 *
 * JSON is built as plain strings because every key is a fixed ASCII identifier
 * and every value (deviceId/psk/documentUri) is quoted; the responses stay raw
 * JSON text for now — the UI only needs the manifest count and file bytes.
 */
class IosSyncClient(
    private val host: String,
    private val port: Int,
    private val deviceId: String,
    private val psk: String
) {
    private var sock: IosSockets? = null
    private var authenticated = false

    suspend fun connect(): Boolean = withContext(Dispatchers.Default) {
        val s = IosSockets(host, port.toLong())
        if (!s.connect()) return@withContext false
        sock = s
        val reply = if (writeFrame(
                """{"type":"handshake","deviceId":${q(deviceId)},"psk":${q(psk)}}"""
            )
        ) readFrame()?.decodeToString() else null
        authenticated = reply?.contains("\"ok\":true") == true
        authenticated
    }

    suspend fun docManifest(): String? = request("""{"type":"doc_manifest","deviceId":${q(deviceId)}}""")

    suspend fun documentDetail(documentUri: String): String? =
        request("""{"type":"document_detail","deviceId":${q(deviceId)},"documentUri":${q(documentUri)}}""")

    suspend fun strokeDelta(documentUri: String): String? =
        request("""{"type":"stroke_delta","deviceId":${q(deviceId)},"documentUri":${q(documentUri)}}""")

    suspend fun strokePage(documentUri: String, pageIndex: Int): String? =
        request(
            """{"type":"stroke_page","deviceId":${q(deviceId)},"documentUri":${q(documentUri)},"pageIndex":$pageIndex}"""
        )

    suspend fun pageCounts(documentUri: String): String? =
        request("""{"type":"page_counts","deviceId":${q(deviceId)},"documentUri":${q(documentUri)}}""")

    suspend fun fileMeta(documentUri: String): String? =
        request("""{"type":"file_meta","deviceId":${q(deviceId)},"documentUri":${q(documentUri)}}""")

    /** Pulls a slice of the document file; empty array means EOF. */
    suspend fun fileData(documentUri: String, offset: Long, limit: Int): ByteArray? =
        withContext(Dispatchers.Default) {
            if (!authenticated) return@withContext null
            val json =
                """{"type":"file_data","deviceId":${q(deviceId)},"documentUri":${q(documentUri)},"offset":$offset,"limit":$limit}"""
            if (!writeFrame(json)) return@withContext null
            readFrame()
        }

    fun close() {
        sock?.close()
        sock = null
        authenticated = false
    }

    // -- framing ----------------------------------------------------------

    private suspend fun request(json: String): String? = withContext(Dispatchers.Default) {
        if (!authenticated) return@withContext null
        if (!writeFrame(json)) return@withContext null
        readFrame()?.decodeToString()
    }

    private fun writeFrame(json: String): Boolean {
        val s = sock ?: return false
        val payload = json.encodeToByteArray()
        val header = SyncFrame.lengthHeader(payload.size)
        return s.sendAll(header) && s.sendAll(payload)
    }

    private fun readFrame(): ByteArray? {
        val s = sock ?: return null
        val lenBytes = s.recvExact(4) ?: return null
        val size = SyncFrame.payloadLength(lenBytes)
        if (size <= 0) return ByteArray(0)
        return s.recvExact(size)
    }

    private fun q(value: String): String =
        "\"" + value.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}
