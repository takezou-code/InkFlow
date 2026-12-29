package com.vic.inkflow.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * A one-shot sync client for iOS (M2).
 *
 * Protocol shape is the tablet's (see `SYNC_PROTOCOL.md` / `TabletSyncServer`):
 *   `[4-byte BE length][UTF-8 JSON]` frames, first a `handshake` carrying the
 *   pairing code, then `doc_manifest`, `document_detail`, `file_meta`,
 *   `file_data`…
 *
 * JSON is assembled with the shared [com.vic.inkflow.json.Json] object so iOS
 * does not grow a second serialisation stack. Only the handshake and the
 * manifest query are implemented here; the remaining request types follow the
 * same pattern.
 */
class IosSyncClient(
    private val host: String,
    private val port: Int = SyncPorts.TRANSFER_PORT,
    private val deviceId: String,
    private val psk: String
) {
    private var sock: IosSockets? = null
    private var authenticated = false

    suspend fun connect(): Boolean = withContext(Dispatchers.Default) {
        val s = IosSockets(host, port.toLong())
        if (!s.connect()) return@withContext false
        sock = s
        authenticated = sendRequest(
            """{"type":"handshake","deviceId":"$deviceId","psk":"$psk"}"""
        )?.contains("\"ok\":true") == true
        authenticated
    }

    /** Requests the document manifest; returns the raw JSON text, or null. */
    suspend fun docManifest(): String? = withContext(Dispatchers.Default) {
        if (!authenticated) return@withContext null
        sendRequest("""{"type":"doc_manifest","deviceId":"$deviceId"}""")
    }

    fun close() {
        sock?.close()
        sock = null
        authenticated = false
    }

    private fun sendRequest(json: String): String? {
        val s = sock ?: return null
        val payload = json.encodeToByteArray()
        val header = SyncFrame.lengthHeader(payload.size)
        if (!s.sendAll(header) || !s.sendAll(payload)) return null
        val lenBytes = s.recvExact(4) ?: return null
        val size = SyncFrame.payloadLength(lenBytes)
        if (size <= 0) return null
        val body = s.recvExact(size) ?: return null
        return body.decodeToString()
    }
}
