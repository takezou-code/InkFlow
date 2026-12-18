package com.vic.inkflow.util

import android.content.Context
import android.graphics.Bitmap
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.vic.inkflow.render.PageBox
import com.vic.inkflow.render.PdfEngine
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * The Android PDF engine — `android.graphics.pdf.PdfRenderer`, the framework's own.
 *
 * ## Why the contract asks for pixels and not for a page
 *
 * The editor, the exporter and the sync preview all want "the page as an image",
 * and each of the three engines rasterises at a different DPI with different
 * anti-aliasing. So the shared code asks for a page **in pixels** and gets
 * whatever the platform produces — it never sees a PDF object, and it never has
 * to know that Android has `PdfRenderer`, Windows has PDFBox and iOS has PDFKit
 * (which is the best of the three: it is what Preview uses).
 *
 * ## The page's origin
 *
 * A page whose CropBox does not start at (0, 0) has that origin subtracted from
 * every coordinate, or the ink lands next to the page instead of on it. That is
 * why [pageSize] reports the origin and not just the size. `PdfRenderer.Page`
 * exposes no CropBox origin, so that one field is read through PDFBox.
 */
internal class AndroidPdfEngine(
    private val context: Context
) : PdfEngine {

    override suspend fun pageCount(uri: String): Int = withContext(Dispatchers.IO) {
        withPdfRenderer(uri) { renderer -> renderer.pageCount } ?: 0
    }

    override suspend fun pageSize(uri: String, pageIndex: Int): PageBox? =
        withContext(Dispatchers.IO) {
            val size = withPdfPage(uri, pageIndex) { page ->
                page.width.toFloat() to page.height.toFloat()
            } ?: return@withContext null
            val origin = readCropBoxOrigin(uri, pageIndex)
            PageBox(
                widthPt = size.first,
                heightPt = size.second,
                originX = origin?.first ?: 0f,
                originY = origin?.second ?: 0f
            )
        }

    override suspend fun renderPage(uri: String, pageIndex: Int, widthPx: Int): ImageBitmap? =
        withContext(Dispatchers.IO) {
            if (widthPx <= 0) return@withContext null
            withPdfPage(uri, pageIndex) { page ->
                // The height follows the page's aspect ratio: the caller asked for
                // a width, not a size.
                val scale = widthPx.toFloat() / page.width.toFloat().coerceAtLeast(1f)
                val heightPx = (page.height * scale).toInt().coerceAtLeast(1)
                val bitmap = Bitmap.createBitmap(widthPx, heightPx, Bitmap.Config.ARGB_8888)
                bitmap.eraseColor(android.graphics.Color.WHITE)
                page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                bitmap.asImageBitmap()
            }
        }

    /**
     * Opens the URI's descriptor and builds a [PdfRenderer], closing both exactly
     * once. The old copies called `renderer?.close()` and then
     * [PdfManager.closePdfRenderer] (double close) and never closed the descriptor.
     */
    private fun <T> withPdfRenderer(uri: String, block: (PdfRenderer) -> T?): T? {
        val pfd = PdfManager.openPdfFileDescriptor(context, Uri.parse(uri)) ?: return null
        var renderer: PdfRenderer? = null
        return try {
            renderer = PdfRenderer(pfd)
            block(renderer)
        } catch (e: Exception) {
            Log.w(TAG, "PdfRenderer failed for $uri", e)
            null
        } finally {
            closeQuietly("PdfRenderer($uri)") { renderer?.close() }
            closeQuietly("pfd($uri)") { pfd.close() }
        }
    }

    private fun <T> withPdfPage(
        uri: String,
        pageIndex: Int,
        block: (PdfRenderer.Page) -> T?
    ): T? = withPdfRenderer(uri) { renderer ->
        if (pageIndex !in 0 until renderer.pageCount) {
            null
        } else {
            val page = renderer.openPage(pageIndex)
            try {
                block(page)
            } finally {
                closeQuietly("page($uri#$pageIndex)") { page.close() }
            }
        }
    }

    private fun closeQuietly(label: String, action: () -> Unit) {
        try {
            action()
        } catch (e: Exception) {
            Log.w(TAG, "close failed: $label", e)
        }
    }

    /**
     * CropBox lower-left origin of [pageIndex] in points. `PdfRenderer.Page` has
     * no CropBox accessor, so PDFBox reads it; an unparsable file leaves the
     * origin at (0, 0) rather than failing the whole page size.
     */
    private fun readCropBoxOrigin(uri: String, pageIndex: Int): Pair<Float, Float>? {
        return try {
            val parsed = Uri.parse(uri)
            val stream = if (parsed.scheme == "file") {
                File(parsed.path!!).inputStream()
            } else {
                context.contentResolver.openInputStream(parsed)
            }
            stream?.use { input ->
                PDDocument.load(input, PdfManager.pdfMemoryUsage()).use { doc ->
                    if (pageIndex !in 0 until doc.numberOfPages) return@use null
                    val page = doc.getPage(pageIndex)
                    val crop: PDRectangle? = page.cropBox
                    val box = crop?.takeIf { it.width > 0f && it.height > 0f } ?: page.mediaBox
                    box.lowerLeftX to box.lowerLeftY
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "readCropBoxOrigin failed for $uri[$pageIndex]", e)
            null
        }
    }

    private companion object {
        private const val TAG = "AndroidPdfEngine"
    }
}
