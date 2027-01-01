package com.vic.inkflow.data.store

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.Foundation.NSData
import platform.Foundation.NSDate
import platform.Foundation.NSDocumentDirectory
import platform.Foundation.NSFileHandle
import platform.Foundation.fileHandleForReadingAtPath
import platform.Foundation.NSFileManager
import platform.Foundation.readDataOfLength
import platform.Foundation.seekToFileOffset
import platform.Foundation.closeFile
import platform.Foundation.NSFileModificationDate
import platform.Foundation.NSFileSize
import platform.Foundation.NSNumber
import platform.Foundation.NSSearchPathForDirectoriesInDomains
import platform.Foundation.NSUserDomainMask
import platform.Foundation.create
import platform.Foundation.dataWithBytes
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.getBytes
import platform.Foundation.timeIntervalSince1970
import platform.Foundation.writeToFile

private fun pathOf(uri: String): String =
    if (uri.startsWith("file://")) uri.removePrefix("file://") else uri

@OptIn(ExperimentalForeignApi::class)
private fun ByteArray.toNSData(): NSData =
    if (isEmpty()) NSData.create(bytes = null, length = 0u)
    else usePinned { pinned -> NSData.dataWithBytes(pinned.addressOf(0), size.toULong()) }

@OptIn(ExperimentalForeignApi::class)
private fun NSData.toByteArray(): ByteArray {
    val n = length.toInt()
    if (n == 0) return ByteArray(0)
    val out = ByteArray(n)
    out.usePinned { pinned -> getBytes(pinned.addressOf(0), n.toULong()) }
    return out
}

/**
 * iOS [DocumentSource]: a flat "InkFlow" directory inside the app's Documents
 * folder, addressed by `file://` URLs.
 *
 * iOS app documents live in the app sandbox, so there is no permission model
 * to juggle (unlike Android SAF or macOS security-scoped bookmarks).
 */
@OptIn(ExperimentalForeignApi::class)
class IosDocumentSource(private val baseDir: String = defaultDir()) : DocumentSource {

    private val fm: NSFileManager get() = NSFileManager.defaultManager

    override suspend fun list(): List<DocumentRef> = withContext(Dispatchers.Default) {
        val names = fm.contentsOfDirectoryAtPath(baseDir, error = null) ?: return@withContext emptyList()
        names.mapNotNull { name ->
            val n = name as? String ?: return@mapNotNull null
            val path = "$baseDir/$n"
            if (!fm.fileExistsAtPath(path)) return@mapNotNull null
            DocumentRef(
                uri = "file://$path",
                displayName = n,
                sizeBytes = attrs(path)?.get(NSFileSize)?.let { (it as? NSNumber)?.longLongValue },
                lastModified = (attrs(path)?.get(NSFileModificationDate) as? NSDate)
                    ?.let { (it.timeIntervalSince1970() * 1000.0).toLong() }
            )
        }.sortedBy { it.displayName }
    }

    override fun displayName(uri: String): String =
        pathOf(uri).substringAfterLast('/')

    override suspend fun sizeOf(uri: String): Long? = withContext(Dispatchers.Default) {
        attrs(pathOf(uri))?.get(NSFileSize)?.let { (it as? NSNumber)?.longLongValue }
    }

    override suspend fun read(uri: String, offset: Long, length: Int): ByteArray? =
        withContext(Dispatchers.Default) {
            val path = pathOf(uri)
            if (!fm.fileExistsAtPath(path)) return@withContext null
            if (offset < 0 || length <= 0) return@withContext ByteArray(0)
            val handle = NSFileHandle.fileHandleForReadingAtPath(path) ?: return@withContext null
            try {
                val size = attrs(path)?.get(NSFileSize)?.let { (it as? NSNumber)?.longLongValue } ?: return@withContext null
                if (offset >= size) return@withContext ByteArray(0)
                val count = minOf(length.toLong(), size - offset).toInt()
                handle.seekToFileOffset(offset.toULong())
                handle.readDataOfLength(count.toULong()).toByteArray()
            } finally {
                handle.closeFile()
            }
        }

    override suspend fun write(uri: String, bytes: ByteArray) = withContext(Dispatchers.Default) {
        ensureBaseDir()
        val ok = bytes.toNSData().writeToFile(pathOf(uri), atomically = true)
        if (!ok) throw DocumentAccessException("could not write $uri")
    }

    override suspend fun create(fileName: String): String = withContext(Dispatchers.Default) {
        ensureBaseDir()
        val path = uniquePath(baseDir, fileName)
        val ok = NSData.create(bytes = null, length = 0u).writeToFile(path, atomically = true)
        if (!ok) throw DocumentAccessException("could not create $path")
        "file://$path"
    }

    override suspend fun import(sourceUri: String, fileName: String): String =
        withContext(Dispatchers.Default) {
            ensureBaseDir()
            val src = pathOf(sourceUri)
            if (!fm.fileExistsAtPath(src)) throw DocumentAccessException("no such file: $src")
            val dst = uniquePath(baseDir, fileName)
            val ok = fm.copyItemAtPath(src, toPath = dst, error = null)
            if (!ok) throw DocumentAccessException("could not copy $src -> $dst")
            "file://$dst"
        }


    /** Deletes a document (not part of the shared DocumentSource contract). */
    suspend fun delete(uri: String): Boolean = withContext(Dispatchers.Default) {
        val path = pathOf(uri)
        if (!fm.fileExistsAtPath(path)) return@withContext false
        fm.removeItemAtPath(path, error = null)
    }

    /** Renames a document in place; returns the new URI or null. */
    suspend fun rename(uri: String, newName: String): String? = withContext(Dispatchers.Default) {
        val old = pathOf(uri)
        if (!fm.fileExistsAtPath(old)) return@withContext null
        val dir = old.substringBeforeLast('/')
        val dst = uniquePath(dir, newName)
        if (!fm.moveItemAtPath(old, toPath = dst, error = null)) return@withContext null
        "file://$dst"
    }

    private fun attrs(path: String): Map<Any?, *>? =
        fm.attributesOfItemAtPath(path, error = null)

    private fun ensureBaseDir() {
        if (!fm.fileExistsAtPath(baseDir)) {
            fm.createDirectoryAtPath(
                path = baseDir,
                withIntermediateDirectories = true,
                attributes = null,
                error = null
            )
        }
    }

    private fun uniquePath(dir: String, fileName: String): String {
        val safe = fileName.substringAfterLast('/').ifBlank { "untitled" }
        val dot = safe.lastIndexOf('.')
        val stem = if (dot > 0) safe.substring(0, dot) else safe
        val ext = if (dot > 0) safe.substring(dot) else ""
        var candidate = "$dir/$stem$ext"
        var n = 1
        while (fm.fileExistsAtPath(candidate)) {
            candidate = "$dir/$stem-$n$ext"
            n++
        }
        return candidate
    }

    companion object {
        fun defaultDir(): String {
            val docs = NSSearchPathForDirectoriesInDomains(
                NSDocumentDirectory, NSUserDomainMask, true
            ).firstOrNull() as? String ?: error("no Documents dir")
            return "$docs/InkFlow"
        }
    }
}
