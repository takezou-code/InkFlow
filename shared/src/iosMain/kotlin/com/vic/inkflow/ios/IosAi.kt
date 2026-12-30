package com.vic.inkflow.ios

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSHTTPURLResponse
import platform.Foundation.NSMutableURLRequest
import platform.Foundation.NSURL
import platform.Foundation.NSURLSession
import platform.Foundation.dataTaskWithRequest
import platform.Foundation.dataWithBytes
import platform.Foundation.getBytes
import platform.Foundation.setValue
import platform.Foundation.setHTTPBody
import platform.Foundation.setHTTPMethod
import kotlin.coroutines.resume

/**
 * Minimal OpenAI-compatible chat client for iOS (M4).
 *
 * `NSURLSession.dataTaskWithRequest(request, completionHandler)` bridged to a
 * coroutine via `suspendCancellableCoroutine` — no `dispatch_semaphore` (that
 * would need a libdispatch cinterop klib the K/N bundle does not ship).
 */
@OptIn(ExperimentalForeignApi::class)
class IosAiClient(
    private val endpoint: String = "https://api.openai.com/v1/chat/completions",
    private val apiKey: String,
    private val model: String = "gpt-4o-mini"
) {
    suspend fun ask(prompt: String): String? = withContext(Dispatchers.Default) {
        val url = NSURL.URLWithString(endpoint) ?: return@withContext null
        val request = NSMutableURLRequest(uRL = url)
        request.setHTTPMethod("POST")
        request.setValue("application/json", forHTTPHeaderField = "Content-Type")
        request.setValue("Bearer $apiKey", forHTTPHeaderField = "Authorization")
        request.setHTTPBody(bodyJson(prompt).encodeToByteArray().toNSData())

        suspendCancellableCoroutine { cont ->
            NSURLSession.sharedSession.dataTaskWithRequest(request) { data, response, _ ->
                val code = (response as? NSHTTPURLResponse)?.statusCode() ?: 0L
                if (code in 200L..299L && data != null) {
                    cont.resume(data.toByteArray().decodeToString())
                } else {
                    cont.resume(null)
                }
            }.resume()
        }
    }

    /** Posts an arbitrary OpenAI-compatible chat body (used by the AgentLoop provider). */
    suspend fun postRaw(bodyJson: String): String? = withContext(Dispatchers.Default) {
        val url = NSURL.URLWithString(endpoint) ?: return@withContext null
        val request = NSMutableURLRequest(uRL = url)
        request.setHTTPMethod("POST")
        request.setValue("application/json", forHTTPHeaderField = "Content-Type")
        request.setValue("Bearer $apiKey", forHTTPHeaderField = "Authorization")
        request.setHTTPBody(bodyJson.encodeToByteArray().toNSData())
        suspendCancellableCoroutine { cont ->
            NSURLSession.sharedSession.dataTaskWithRequest(request) { data, response, _ ->
                val code = (response as? NSHTTPURLResponse)?.statusCode() ?: 0L
                if (code in 200L..299L && data != null) cont.resume(data.toByteArray().decodeToString())
                else cont.resume(null)
            }.resume()
        }
    }

    private fun bodyJson(prompt: String): String {
        val msgs =
            """[{"role":"system","content":"You are InkFlow's assistant. Answer concisely in the user's language."},{"role":"user","content":${q(prompt)}}]"""
        return """{"model":${q(model)},"messages":$msgs,"temperature":0.2}"""
    }

    private fun q(v: String) = "\"" + v.replace("\\", "\\\\").replace("\"", "\\\"") + "\""
}

@OptIn(ExperimentalForeignApi::class)
private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData()
    else usePinned { pinned -> NSData.dataWithBytes(pinned.addressOf(0), size.toULong()) }

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val n = length.toInt()
    if (n == 0) return ByteArray(0)
    val out = ByteArray(n)
    out.usePinned { pinned -> getBytes(pinned.addressOf(0), n.toULong()) }
    return out
}
