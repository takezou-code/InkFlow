package com.vic.inkflow.render

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import platform.CoreGraphics.CGContextScaleCTM
import platform.CoreGraphics.CGRectGetHeight
import platform.CoreGraphics.CGRectGetWidth
import platform.CoreGraphics.CGSizeMake
import platform.Foundation.NSURL
import platform.Foundation.getBytes
import platform.PDFKit.PDFDisplayBox
import platform.PDFKit.PDFDocument
import platform.PDFKit.PDFPage
import platform.PDFKit.kPDFDisplayBoxCropBox
import platform.PDFKit.kPDFDisplayBoxMediaBox
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetCurrentContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImagePNGRepresentation

private fun pathOf(uri: String): String =
    if (uri.startsWith("file://")) uri.removePrefix("file://") else uri

/**
 * iOS PDF rasteriser, backed by PDFKit — the same engine Preview.app uses.
 */
@OptIn(ExperimentalForeignApi::class)
class IosPdfEngine : PdfEngine {

    override suspend fun pageSize(uri: String, pageIndex: Int): PageBox? =
        withContext(Dispatchers.Default) {
            val page = pageAt(uri, pageIndex) ?: return@withContext null
            val r = page.boundsForBox(kPDFDisplayBoxCropBox)
            val w = CGRectGetWidth(r).toFloat()
            val h = CGRectGetHeight(r).toFloat()
            if (w > 0f && h > 0f) PageBox(w, h)
            else {
                val m = page.boundsForBox(kPDFDisplayBoxMediaBox)
                PageBox(CGRectGetWidth(m).toFloat(), CGRectGetHeight(m).toFloat())
            }
        }

    override suspend fun renderPage(uri: String, pageIndex: Int, widthPx: Int): ImageBitmap? =
        withContext(Dispatchers.Default) {
            val page = pageAt(uri, pageIndex) ?: return@withContext null
            val bounds = page.boundsForBox(kPDFDisplayBoxMediaBox)
            val bw = CGRectGetWidth(bounds)
            val bh = CGRectGetHeight(bounds)
            if (bw <= 0.0 || bh <= 0.0) return@withContext null
            val w = widthPx.coerceAtLeast(1).toDouble()
            val h = w * bh / bw

            UIGraphicsBeginImageContextWithOptions(CGSizeMake(w, h), true, 1.0)
            val ctx = UIGraphicsGetCurrentContext()
            if (ctx != null) CGContextScaleCTM(ctx, w / bw, h / bh)
            val box: PDFDisplayBox = kPDFDisplayBoxMediaBox
            page.drawWithBox(box, toContext = ctx)
            val image = UIGraphicsGetImageFromCurrentImageContext()
            UIGraphicsEndImageContext()
            val png = image?.let { UIImagePNGRepresentation(it) }
                ?: return@withContext null
            val bytes = png.toByteArray()
            Image.makeFromEncoded(bytes).toComposeImageBitmap()
        }

    override suspend fun pageCount(uri: String): Int = withContext(Dispatchers.Default) {
        document(uri)?.pageCount()?.toInt() ?: 0
    }

    private fun document(uri: String): PDFDocument? =
        PDFDocument(NSURL.fileURLWithPath(pathOf(uri)))

    private fun pageAt(uri: String, pageIndex: Int): PDFPage? =
        document(uri)?.pageAtIndex(pageIndex.toULong())
}

@OptIn(ExperimentalForeignApi::class)
private fun platform.Foundation.NSData.toByteArray(): ByteArray {
    val n = length.toInt()
    val out = ByteArray(n)
    if (n == 0) return out
    out.usePinned { pinned ->
        getBytes(pinned.addressOf(0), n.toULong())
    }
    return out
}
