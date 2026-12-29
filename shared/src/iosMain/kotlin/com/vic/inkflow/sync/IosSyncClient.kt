package com.vic.inkflow.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.NSUUID

/**
 * A one-shot sync client for iOS (M2).
 *
 * Protocol shape is the tablet's (see `SYNC_PROTOCOL.md` / `TabletSyncServer`):
 *   `[4-byte BE length][UTF-8 JSON]` frames. The first frame is a `handshake`
 *   carrying the pairing code; after that the request types below are available.
 */
class IosSyncClient(
    private val host: String,
    private val port: Int,
    private val deviceId: String,
    private val psk: String
) {
    private var sock: IosSockets? = null
    private var authenticated = false

    /** Server instance id from the handshake ack (for proposal baseInstanceId). */
    var instanceId: String? = null
        private set

    suspend fun connect(): Boolean = withContext(Dispatchers.Default) {
        val s = IosSockets(host, port.toLong())
        if (!s.connect()) return@withContext false
        sock = s
        val reply = if (writeFrame(
                """{"type":"handshake","deviceId":${q(deviceId)},"psk":${q(psk)}}"""
            )
        ) readFrame()?.decodeToString() else null
        authenticated = reply?.contains("\"ok\":true") == true
        instanceId = extractJsonString(reply, "instanceId")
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

    /**
     * Pulls a whole file by looping [fileData] in [chunkSize] slices and
     * writing them to [sink] (an offset writer owned by the caller). Returns
     * the number of bytes written, or null on error.
     */
    suspend fun pullFile(
        documentUri: String,
        chunkSize: Int = 256 * 1024,
        sink: (offset: Long, bytes: ByteArray) -> Unit
    ): Long? {
        val meta = fileMeta(documentUri) ?: return null
        if (!meta.contains("\"exists\":true")) return 0L
        var offset = 0L
        while (true) {
            val chunk = fileData(documentUri, offset, chunkSize) ?: return null
            if (chunk.isEmpty()) return offset
            sink(offset, chunk)
            offset += chunk.size
        }
    }

    /**
     * Pushes a local document change as a proposal (M2 last leg).
     *
     * Shape matches `ProposalSubmitPayload`: proposalId (idempotency key),
     * documentUri, baseDocVersion, actorDeviceId, ops (JSON list of ProposalOp).
     * [instanceId] is the server instance id from the handshake, if the caller
     * kept it.
     */
    suspend fun submitProposal(
        documentUri: String,
        baseDocVersion: String,
        opsJson: String,
        instanceId: String? = null
    ): String? {
        val proposalId = NSUUID().UUIDString
        val instance = if (instanceId != null) q(instanceId) else "null"
        return request(
            """{"type":"proposal_submit","deviceId":${q(deviceId)},"documentUri":${q(documentUri)},"proposal":{"proposalId":${q(proposalId)},"documentUri":${q(documentUri)},"baseDocVersion":${q(baseDocVersion)},"baseInstanceId":$instance,"actorDeviceId":${q(deviceId)},"ops":$opsJson}}"""
        )
    }

    /** Builds one `ProposalOp` JSON object for [submitProposal]. */
    fun upsertStrokeOp(strokeJson: String, baseVersion: Int = 0, baseNonce: Int = 0): String =
        """{"op":"upsert_stroke","stroke":$strokeJson,"baseVersion":$baseVersion,"baseNonce":$baseNonce}"""

    fun deleteStrokeOp(id: String, baseVersion: Int = 0, baseNonce: Int = 0): String =
        """{"op":"delete_stroke","id":${q(id)},"baseVersion":$baseVersion,"baseNonce":$baseNonce}"""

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

    /** Pulls a simple string field out of a flat JSON reply (handshake ack). */
    private fun extractJsonString(json: String?, key: String): String? {
        if (json == null) return null
        val marker = "\"$key\":\""
        val start = json.indexOf(marker)
        if (start < 0) return null
        val from = start + marker.length
        val end = json.indexOf('"', from)
        if (end < 0) return null
        return json.substring(from, end)
    }
}
