package com.vic.inkflow.flowshell

import com.google.gson.Gson
import com.google.gson.JsonArray
import com.google.gson.JsonObject
import com.google.gson.JsonParser
import org.apache.pdfbox.Loader
import com.vic.inkflow.sync.DiscoveryRequest
import com.vic.inkflow.sync.DiscoveryResponse
import com.vic.inkflow.sync.SyncConstants
import com.vic.inkflow.sync.SyncIdentity
import com.vic.inkflow.sync.SyncPorts
import com.vic.inkflow.sync.SyncRequest
import com.vic.inkflow.sync.SyncResponse
import com.vic.inkflow.sync.SyncRoles
import com.vic.inkflow.sync.SyncWire
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.Socket
import java.net.SocketTimeoutException
import java.nio.charset.StandardCharsets
import java.util.UUID

/**
 * Windows ← 平板 單向 pull（Android 同步伺服器的客戶端）。
 * 協定與 DTO 直接用 :shared 唯一一份（SyncConstants / SyncDtos / SyncIdentity）。
 * 目前拉取 PDF 本體並註冊進書庫；筆跡/註解的逐頁 diff 由 Android 端作為真相來源。
 */
object DesktopSync {
    private val gson = Gson()
    private val identityFile = File(FlowDb.inkflowDir, "sync_identity.json")

    data class Identity(val psk: String, val deviceId: String)

    fun identity(): Identity {
        if (identityFile.isFile) {
            val parsed = runCatching {
                val o = JsonParser.parseString(identityFile.readText()).asJsonObject
                val psk = o.get("psk")?.asString
                if (!psk.isNullOrBlank()) {
                    Identity(psk, o.get("deviceId")?.asString ?: "desktop-${UUID.randomUUID()}")
                } else null
            }.onFailure {
                // 壞檔不靜默吞：配對碼會被換掉，使用者需要看到線索。
                DebugLog.w("Sync", "sync_identity.json 無法解析，重新產生：${it.message}")
            }.getOrNull()
            if (parsed != null) return parsed
        }
        val fresh = Identity(
            (10000000..99999999).random().toString(),
            "desktop-${UUID.randomUUID().toString().take(8)}"
        )
        identityFile.parentFile.mkdirs()
        // 原子寫：中途斷電／當機不會留下半個 JSON，下次讀到壞檔就會換掉配對碼。
        val tmp = File(identityFile.parentFile, "${identityFile.name}.tmp")
        tmp.writeText(gson.toJson(fresh))
        runCatching {
            java.nio.file.Files.move(
                tmp.toPath(), identityFile.toPath(),
                java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                java.nio.file.StandardCopyOption.ATOMIC_MOVE
            )
        }.onFailure {
            DebugLog.w("Sync", "atomic move failed, falling back: ${it.message}")
            tmp.copyTo(identityFile, overwrite = true)
            tmp.delete()
        }
        return fresh
    }

    fun discover(timeoutMs: Int = 3500): List<DiscoveryResponse> {
        val me = identity()
        val out = ArrayList<DiscoveryResponse>()
        val socket = DatagramSocket().apply { soTimeout = timeoutMs; broadcast = true }
        try {
            val req = gson.toJson(
                DiscoveryRequest(
                    requesterRole = SyncRoles.DESKTOP,
                    deviceId = me.deviceId,
                    deviceName = System.getProperty("user.name")
                )
            ).toByteArray(StandardCharsets.UTF_8)
            socket.send(
                DatagramPacket(req, req.size, InetAddress.getByName("255.255.255.255"), SyncPorts.DISCOVERY_PORT)
            )
            val deadline = System.currentTimeMillis() + timeoutMs
            while (System.currentTimeMillis() < deadline) {
                try {
                    val buf = ByteArray(4096)
                    val packet = DatagramPacket(buf, buf.size)
                    socket.receive(packet)
                    val text = String(packet.data, packet.offset, packet.length, StandardCharsets.UTF_8)
                    val r = gson.fromJson(text, DiscoveryResponse::class.java) ?: continue
                    if (r.app == SyncConstants.APP_TAG && r.type == "response" &&
                        r.role == SyncRoles.TABLET && out.none { it.deviceId == r.deviceId }
                    ) out.add(r)
                } catch (_: SocketTimeoutException) {
                    break
                } catch (e: Exception) {
                    // 探索封包本來就可能夾雜垃圾；留線索但不中斷。
                    DebugLog.w("Sync", "discovery ignored packet: ${e.message}")
                }
            }
        } finally {
            socket.close()
        }
        return out
    }

    data class PullResult(val manifest: Int, val downloaded: Int, val skipped: Int, val error: String? = null)

    fun pull(
        device: DiscoveryResponse,
        pdfs: PdfRepository,
        strokes: JdbcPdfStrokeRepository,
        annotations: JdbcPdfAnnotationRepository
    ): PullResult {
        val me = identity()
        return try {
            Socket(device.ip, device.transferPort).use { socket ->
                socket.soTimeout = 30000
                val input = DataInputStream(socket.getInputStream().buffered())
                val output = DataOutputStream(socket.getOutputStream().buffered())

                val ack = request(output, input, "handshake", mapOf("psk" to me.psk))
                if (!ack.ok) return PullResult(0, 0, 0, "握手失敗：${ack.error}")
                val proof = ack.payload?.let {
                    runCatching { JsonParser.parseString(it).asJsonObject.get("pskProof")?.asString }.getOrNull()
                }
                if (proof == null || !SyncIdentity.constantTimeEquals(proof, SyncIdentity.pskProof(me.psk))) {
                    return PullResult(0, 0, 0, "配對碼不符")
                }

                val manifestResp = request(output, input, "doc_manifest", emptyMap())
                val entries = JsonParser.parseString(manifestResp.payload ?: "[]").asJsonArray
                var downloaded = 0
                var skipped = 0
                for (element in entries) {
                    val e = element.asJsonObject
                    val uri = e.get("uri")?.asString ?: continue
                    if (!(e.get("filePresent")?.asBoolean ?: false)) continue
                    val name = e.get("displayName")?.asString ?: uri.substringAfterLast('/')
                    val local = runCatching { pdfs.resolveFile(uri) }.getOrNull()
                    if (local != null) { skipped++; continue }
                    val metaResp = request(
                        output, input, "file_meta", mapOf("documentUri" to uri)
                    )
                    if (!metaResp.ok) { skipped++; continue }
                    val dest = File(FlowDb.inkflowDir, "documents")
                    dest.mkdirs()
                    val target = File(dest, "${UUID.randomUUID()}.pdf")
                    try {
                        var offset = 0L
                        var complete = false
                        target.outputStream().buffered().use { fileOut ->
                            while (true) {
                                sendOnly(
                                    output, "file_data",
                                    mapOf("documentUri" to uri, "offset" to offset, "limit" to 1024 * 1024)
                                )
                                // 幀上限住在 SyncWire（共用線格式）：壞掉/惡意的長度前綴
                                // 不能讓我們一次配置數 GB。
                                // 只有伺服器送出的空帧才代表「檔案結束」；readFrame 回 null 是連線中斷
                                // （或標頭被截斷），不能當成功，否則半截 PDF 會被當成完整檔匯入。
                                val chunk = SyncWire.readFrame(input) ?: break
                                if (chunk.isEmpty()) {
                                    complete = true
                                    break
                                }
                                fileOut.write(chunk)
                                offset += chunk.size
                            }
                        }
                        if (!complete) {
                            DebugLog.w("Sync", "pulled $name incomplete ($offset bytes), discarded")
                            target.delete()
                            skipped++
                            continue
                        }
                        if (offset == 0L) { target.delete(); skipped++; continue }
                        val localDoc = pdfs.importFile(target, name, null)
                        // 把平板的筆跡/文字註解也帶過來（Android 是唯一真相來源）。
                        runCatching {
                            val sizes = Loader.loadPDF(target).use { doc ->
                                (1..doc.numberOfPages).associate { p ->
                                    val box = doc.getPage(p - 1).mediaBox
                                    p to (box.width.toDouble() to box.height.toDouble())
                                }
                            }
                            importStrokes(output, input, uri, localDoc.uri, sizes, strokes)
                            importTexts(output, input, uri, localDoc.uri, sizes, annotations)
                        }.onFailure { DebugLog.w("Sync", "annotation import failed for $name: ${it.message}") }
                        downloaded++
                        DebugLog.w("Sync", "pulled $name ($offset bytes)")
                    } catch (t: Throwable) {
                        // 中途失敗不留半個 PDF（documents 目錄會被書庫看到）。
                        target.delete()
                        throw t
                    }
                }
                PullResult(entries.size(), downloaded, skipped)
            }
        } catch (e: Exception) {
            DebugLog.w("Sync", e)
            PullResult(0, 0, 0, e.message ?: "同步失敗")
        }
    }

    /** 把 Android stroke_delta（StrokeWithSamples JSON）轉成 Windows 的歸一化 pdf_strokes。 */
    private fun importStrokes(
        output: DataOutputStream,
        input: DataInputStream,
        remoteUri: String,
        localUri: String,
        sizes: Map<Int, Pair<Double, Double>>,
        strokes: JdbcPdfStrokeRepository
    ) {
        val resp = request(output, input, "stroke_delta", mapOf("documentUri" to remoteUri))
        if (!resp.ok || resp.payload == null) return
        val root = JsonParser.parseString(resp.payload).asJsonObject
        val deleted = JsonParser.parseString(root.get("deletedStrokeIds")?.toString() ?: "[]")
            .asJsonArray.map { it.asString }.toSet()
        val out = JsonArray()
        for (element in root.getAsJsonArray("strokes") ?: JsonArray()) {
            val o = element.asJsonObject
            val st = o.getAsJsonObject("stroke") ?: continue
            val id = st.get("id")?.asString ?: continue
            if (id in deleted) continue
            val page = (st.get("pageIndex")?.asInt ?: 0) + 1
            val (pw, ph) = sizes[page] ?: continue
            val points = JsonArray()
            for (pe in o.getAsJsonArray("points") ?: JsonArray()) {
                val p = pe.asJsonObject
                val jp = JsonObject()
                jp.addProperty("x", (p.get("x")?.asDouble ?: 0.0) / pw)
                jp.addProperty("y", (p.get("y")?.asDouble ?: 0.0) / ph)
                jp.addProperty("w", p.get("width")?.asDouble ?: 1.0)
                points.add(jp)
            }
            if (points.size() == 0) continue
            val j = JsonObject()
            j.addProperty("id", id)
            j.addProperty("page", page)
            j.addProperty("color", "#%06X".format((st.get("color")?.asInt ?: -1) and 0xFFFFFF))
            j.addProperty("width", st.get("strokeWidth")?.asDouble ?: 2.5)
            j.add("points", points)
            out.add(j)
        }
        if (out.size() > 0) {
            strokes.replaceFromJson(localUri, out)
            DebugLog.w("Sync", "imported ${out.size()} strokes -> $localUri")
        }
    }

    /** 把 Android text_annotations 轉成 Windows pdf_annotations 的 text 註解。 */
    private fun importTexts(
        output: DataOutputStream,
        input: DataInputStream,
        remoteUri: String,
        localUri: String,
        sizes: Map<Int, Pair<Double, Double>>,
        annotations: JdbcPdfAnnotationRepository
    ) {
        val all = JsonParser.parseString(annotations.listJson(localUri)).asJsonArray
        for ((page, size) in sizes) {
            val resp = request(
                output, input, "text_page",
                mapOf("documentUri" to remoteUri, "pageIndex" to page - 1)
            )
            if (!resp.ok || resp.payload == null) continue
            val texts = JsonParser.parseString(resp.payload).asJsonObject.getAsJsonArray("texts") ?: continue
            for (element in texts) {
                val t = element.asJsonObject
                val id = t.get("id")?.asString ?: continue
                val (pw, ph) = size
                val data = JsonObject().apply {
                    addProperty("x", (t.get("modelX")?.asDouble ?: 0.0) / pw)
                    addProperty("y", (t.get("modelY")?.asDouble ?: 0.0) / ph)
                    addProperty("text", t.get("text")?.asString ?: "")
                    addProperty("color", "#1f2328")
                    addProperty("fontSize", t.get("fontSize")?.asDouble ?: 16.0)
                }
                all.add(JsonObject().apply {
                    addProperty("id", id)
                    addProperty("page", page)
                    addProperty("kind", "text")
                    add("data", data)
                })
            }
        }
        if (all.size() > 0) annotations.replaceAll(localUri, all)
    }

    /** 只送出請求（file_data 的回應是二進位幀，不是 SyncResponse）。 */
    private fun sendOnly(out: DataOutputStream, type: String, extra: Map<String, Any>) {
        val map = LinkedHashMap<String, Any>(extra).apply {
            put("type", type)
            put("deviceId", identity().deviceId)
        }
        SyncWire.writeText(out, gson.toJson(map))
    }

    private fun request(
        out: DataOutputStream,
        input: DataInputStream,
        type: String,
        extra: Map<String, Any>
    ): SyncResponse {
        val map = LinkedHashMap<String, Any>(extra).apply {
            put("type", type)
            put("deviceId", identity().deviceId)
        }
        SyncWire.writeText(out, gson.toJson(map))
        val text = SyncWire.readText(input)
            ?: return SyncResponse(type = type, ok = false, error = "連線已關閉")
        if (text.isEmpty()) return SyncResponse(type = type, ok = false, error = "空的同步回應")
        return gson.fromJson(text, SyncResponse::class.java)
            ?: SyncResponse(type = type, ok = false, error = "無法解析同步回應")
    }
}
