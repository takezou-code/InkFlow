package com.vic.inkflow.sync

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.ObjCObjectVar
import kotlinx.cinterop.alloc
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.memScoped
import kotlinx.cinterop.ptr
import kotlinx.cinterop.usePinned
import kotlinx.cinterop.reinterpret
import kotlinx.cinterop.value
import platform.Foundation.NSInputStream
import platform.Foundation.NSOutputStream
import platform.Foundation.NSStream
import platform.Foundation.getStreamsToHostWithName

/**
 * TCP transport for the iOS sync client (M2), built on Foundation's
 * `NSStream.getStreamsToHostWithName` pair. Keeps one connection open and
 * exchanges raw bytes; framing and crypto live in the shared wire code
 * ([SyncWire]'s format, `Sha256`, `SyncDtos`).
 */
@OptIn(ExperimentalForeignApi::class)
class IosSockets(private val host: String, private val port: Long) {

    private var input: NSInputStream? = null
    private var output: NSOutputStream? = null

    suspend fun connect(): Boolean {
        return memScoped {
            val inVar = alloc<ObjCObjectVar<NSInputStream?>>()
            val outVar = alloc<ObjCObjectVar<NSOutputStream?>>()
            inVar.value = null
            outVar.value = null
            NSStream.getStreamsToHostWithName(
                hostname = host,
                port = port,
                inputStream = inVar.ptr,
                outputStream = outVar.ptr
            )
            val i = inVar.value ?: return@memScoped false
            val o = outVar.value ?: return@memScoped false
            i.open()
            o.open()
            input = i
            output = o
            true
        }
    }

    fun sendAll(bytes: ByteArray): Boolean {
        val out = output ?: return false
        var off = 0
        while (off < bytes.size) {
            val n = bytes.usePinned { pinned ->
                out.write(pinned.addressOf(off).reinterpret(), (bytes.size - off).toULong())
            }
            if (n <= 0) return false
            off += n.toInt()
        }
        return true
    }

    fun recvExact(n: Int): ByteArray? {
        val inp = input ?: return null
        val out = ByteArray(n)
        var off = 0
        while (off < n) {
            val got = out.usePinned { pinned ->
                inp.read(pinned.addressOf(off).reinterpret(), (n - off).toULong())
            }
            if (got <= 0) return null
            off += got.toInt()
        }
        return out
    }

    fun close() {
        output?.close()
        input?.close()
        output = null
        input = null
    }
}
