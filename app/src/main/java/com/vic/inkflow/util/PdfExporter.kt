package com.vic.inkflow.util

import android.content.ContentValues
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import android.widget.Toast
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.graphics.image.PDImageXObject
import com.tom_roush.pdfbox.pdmodel.graphics.state.PDExtendedGraphicsState
import com.tom_roush.pdfbox.util.Matrix
import com.vic.inkflow.data.ImageAnnotation
import com.vic.inkflow.data.PointF
import com.vic.inkflow.data.StrokeWithSamples
import com.vic.inkflow.data.TextAnnotation
import com.vic.inkflow.ui.HIGHLIGHTER_ALPHA
import com.vic.inkflow.ui.wrapTextLines
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

/**
 * Handles the expert-level logic for exporting annotated PDFs.
 */
object PdfExporter {

    /** Fixed model coordinate space (A4 PDF points). Must match EditorViewModel constants. */
    private const val MODEL_W = 595f
    private const val MODEL_H = 842f

    /**
     * Bitmap scale factor used when rasterising text annotations.
     * 2 pixels per model-point ≈ 144 DPI — good quality without excessive file size.
     */
    private const val BITMAP_SCALE = 2f

    /**
     * 分頁資料來源：長文件匯出時逐頁向 DB 取，取代「三表全拉進記憶體」。
     * null 時走舊的整批 groupBy 路徑（相容既有呼叫端）。
     */
    fun interface PageDataProvider {
        suspend fun load(pageIndex: Int): Triple<List<StrokeWithSamples>, List<TextAnnotation>, List<ImageAnnotation>>
    }

    /**
     * Exports a new PDF with vector strokes, shapes, text, and images drawn on top.
     *
     * [pageDataProvider] 非 null 時逐頁取資料（長文件不爆 heap）；為 null 時沿用整批 groupBy。
     */
    suspend fun export(
        originalPdfUri: Uri,
        strokes: List<StrokeWithSamples>,
        textAnnotations: List<TextAnnotation> = emptyList(),
        imageAnnotations: List<ImageAnnotation> = emptyList(),
        context: Context,
        fileName: String = "InkFlow_Export.pdf",
        modelW: Float = MODEL_W,
        modelH: Float = MODEL_H,
        pageDataProvider: PageDataProvider? = null
    ) {
        withContext(Dispatchers.IO) {
            var destinationUri: Uri? = null
            try {
                val resolver = context.contentResolver
                val contentValues = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, fileName)
                    put(MediaStore.MediaColumns.MIME_TYPE, "application/pdf")
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                        put(MediaStore.MediaColumns.RELATIVE_PATH, "Download/")
                        put(MediaStore.MediaColumns.IS_PENDING, 1)
                    }
                }

                destinationUri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, contentValues)
                if (destinationUri == null) {
                    showToast(context, "Failed to create destination file.")
                    return@withContext
                }

                context.contentResolver.openInputStream(originalPdfUri).use { inputStream ->
                    // 與 PdfManager 同一套混合記憶體策略：預設的 main-memory-only 模式
                    // 在整本教科書上會直接 OOM。
                    val document = PDDocument.load(inputStream, PdfManager.pdfMemoryUsage())
                    try {
                        // 分頁模式才建 groupBy（整批常駐）；逐頁模式每頁取完即棄。
                        val strokesByPage = if (pageDataProvider == null) strokes.groupBy { it.stroke.pageIndex } else null
                        val textByPage   = if (pageDataProvider == null) textAnnotations.groupBy { it.pageIndex } else null
                        val imageByPage  = if (pageDataProvider == null) imageAnnotations.groupBy { it.pageIndex } else null
                        val tStart = System.currentTimeMillis()

                        document.pages.forEachIndexed { pageIndex, page ->
                            val pageStrokes: List<StrokeWithSamples>?
                            val pageTexts: List<TextAnnotation>?
                            val pageImages: List<ImageAnnotation>?
                            if (pageDataProvider != null) {
                                val (s, t, i) = pageDataProvider.load(pageIndex)
                                pageStrokes = s
                                pageTexts = t
                                pageImages = i
                            } else {
                                pageStrokes = strokesByPage?.get(pageIndex)
                                pageTexts = textByPage?.get(pageIndex)
                                pageImages = imageByPage?.get(pageIndex)
                            }

                            if (!pageStrokes.isNullOrEmpty() || !pageTexts.isNullOrEmpty() || !pageImages.isNullOrEmpty()) {
                                // Annotations live in the ROTATED view space (what PdfRenderer shows);
                                // map it onto each page's real CropBox, honouring /Rotate.
                                val cropBox = safeCropBox(page)
                                val rotation = normalizeRotation(page.rotation)
                                val (viewW, viewH) = rotatedViewSize(rotation, cropBox)

                                val contentStream = PDPageContentStream(document, page, PDPageContentStream.AppendMode.APPEND, true, true)
                                try {
                                    contentStream.transform(pageViewMatrix(rotation, cropBox))

                                    pageImages?.forEach { ann ->
                                        drawImageAnnotation(contentStream, document, context, ann, viewW, viewH, modelW, modelH)
                                    }

                                    pageStrokes?.forEach { stroke ->
                                        if (stroke.stroke.shapeType != null) {
                                            drawShape(contentStream, stroke, viewW, viewH, modelW, modelH)
                                        } else {
                                            drawStroke(contentStream, stroke, viewW, viewH, modelW, modelH)
                                        }
                                    }

                                    pageTexts?.forEach { ann ->
                                        drawTextAnnotation(contentStream, document, context, ann, viewW, viewH, modelW, modelH)
                                    }
                                } catch (e: Exception) {
                                    // 單頁失敗不能讓整份匯出失敗：外層 catch 會把 destination 整份刪掉。
                                    // 記下頁碼與原因；該頁只損失畫到一半的註解，其餘頁面照常輸出。
                                    android.util.Log.w("PdfExporter", "page $pageIndex partially skipped", e)
                                } finally {
                                    // close() 會把緩衝區寫進頁面，壞掉的流在這裡也可能再丟一次。
                                    runCatching { contentStream.close() }
                                        .onFailure { android.util.Log.w("PdfExporter", "page $pageIndex close failed", it) }
                                }
                            }
                            if (pageIndex % 20 == 0) {
                                android.util.Log.d(
                                    "PdfExporter perf",
                                    "progress page=$pageIndex/${document.numberOfPages} " +
                                        "elapsed=${System.currentTimeMillis() - tStart}ms " +
                                        "heap=${(Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory()) shr 20}MB " +
                                        "mode=${if (pageDataProvider != null) "paged" else "bulk"}"
                                )
                            }
                        }

                        val outputStream = resolver.openOutputStream(destinationUri)
                            ?: throw IllegalStateException("Failed to open output stream.")
                        outputStream.use { document.save(it) }
                        android.util.Log.d(
                            "PdfExporter perf",
                            "done pages=${document.numberOfPages} total=${System.currentTimeMillis() - tStart}ms mode=${if (pageDataProvider != null) "paged" else "bulk"}"
                        )
                    } finally {
                        document.close()
                    }
                }

                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    contentValues.clear()
                    contentValues.put(MediaStore.MediaColumns.IS_PENDING, 0)
                    resolver.update(destinationUri, contentValues, null, null)
                }

                showToast(context, "PDF Exported to Downloads folder!")

            } catch (e: Exception) {
                android.util.Log.e("PdfExporter", "Export failed", e)
                destinationUri?.let { uri ->
                    runCatching { context.contentResolver.delete(uri, null, null) }
                }
                showToast(context, "Error during PDF export: ${e.message}")
            }
        }
    }

    internal fun normalizeRotation(rawRotation: Int): Int =
        ((rawRotation % 360) + 360) % 360

    private fun safeCropBox(page: PDPage): PDRectangle =
        try {
            val box = page.cropBox
            if (box.width > 0f && box.height > 0f) box else page.mediaBox
        } catch (_: Exception) {
            page.mediaBox
        }

    /** Viewport size of a page after its /Rotate is applied (matches PdfRenderer.Page.width/height). */
    internal fun rotatedViewSize(rotation: Int, cropBox: PDRectangle): Pair<Float, Float> {
        val r = normalizeRotation(rotation)
        return if (r == 90 || r == 270) Pair(cropBox.height, cropBox.width)
        else Pair(cropBox.width, cropBox.height)
    }

    /**
     * Maps Y-up coordinates in the rotated view space onto unrotated CropBox user space,
     * so annotations exported at the on-screen orientation land correctly in every viewer.
     */
    internal fun pageViewMatrix(rotation: Int, cropBox: PDRectangle): Matrix {
        val r = normalizeRotation(rotation)
        val llx = cropBox.lowerLeftX
        val lly = cropBox.lowerLeftY
        val urx = cropBox.upperRightX
        val ury = cropBox.upperRightY
        return when (r) {
            90  -> Matrix(0f, 1f, -1f, 0f, urx, lly)
            180 -> Matrix(-1f, 0f, 0f, -1f, urx, ury)
            270 -> Matrix(0f, -1f, 1f, 0f, llx, ury)
            else -> Matrix(1f, 0f, 0f, 1f, llx, lly)
        }
    }

    private fun drawStroke(stream: PDPageContentStream, stroke: StrokeWithSamples, pageWidth: Float, pageHeight: Float, modelW: Float = MODEL_W, modelH: Float = MODEL_H) {
        val points = stroke.points.map {
            val width = if (it.width > 0f) it.width else stroke.stroke.strokeWidth
            StrokePoint(it.x, it.y, width)
        }
        if (points.isEmpty()) return

        val ratioX = pageWidth  / modelW
        val ratioY = pageHeight / modelH

        val color = android.graphics.Color.valueOf(stroke.stroke.color)
        val fillAlpha = if (stroke.stroke.isHighlighter) HIGHLIGHTER_ALPHA else color.alpha() / 255f

        fun mx(x: Float) = x * ratioX
        fun my(y: Float) = pageHeight - y * ratioY

        stream.saveGraphicsState()
        val gs = PDExtendedGraphicsState().apply {
            setStrokingAlphaConstant(fillAlpha)
            setNonStrokingAlphaConstant(fillAlpha)
        }
        stream.setGraphicsStateParameters(gs)
        stream.setStrokingColor(color.red(), color.green(), color.blue())
        stream.setNonStrokingColor(color.red(), color.green(), color.blue())

        if (points.size == 1) {
            val p = points.first()
            drawFilledEllipsePdf(stream, mx(p.x), my(p.y), (p.width / 2f) * ratioX, (p.width / 2f) * ratioY)
            stream.restoreGraphicsState()
            return
        }

        val leftPoints = mutableListOf<PointF>()
        val rightPoints = mutableListOf<PointF>()

        for (i in points.indices) {
            val curr = points[i]

            var prevIndex = i - 1
            while (prevIndex >= 0 && hypot(curr.x - points[prevIndex].x, curr.y - points[prevIndex].y) < 1f) {
                prevIndex--
            }
            val prev = if (prevIndex >= 0) points[prevIndex] else curr

            var nextIndex = i + 1
            while (nextIndex < points.size && hypot(points[nextIndex].x - curr.x, points[nextIndex].y - curr.y) < 1f) {
                nextIndex++
            }
            val next = if (nextIndex < points.size) points[nextIndex] else curr

            var dx = next.x - prev.x
            var dy = next.y - prev.y
            if (prev === curr && next !== curr) {
                dx = next.x - curr.x
                dy = next.y - curr.y
            } else if (next === curr && prev !== curr) {
                dx = curr.x - prev.x
                dy = curr.y - prev.y
            }

            val len = hypot(dx, dy)
            if (len > 0.01f) {
                dx /= len
                dy /= len
            } else {
                dx = 1f
                dy = 0f
            }

            val nx = -dy
            val ny = dx
            val r = curr.width / 2f
            leftPoints.add(PointF(curr.x + nx * r, curr.y + ny * r))
            rightPoints.add(PointF(curr.x - nx * r, curr.y - ny * r))

            drawFilledEllipsePdf(stream, mx(curr.x), my(curr.y), r * ratioX, r * ratioY)
        }

        var curX = mx(leftPoints.first().x)
        var curY = my(leftPoints.first().y)
        stream.moveTo(curX, curY)

        fun quadToModel(control: PointF, end: PointF) {
            val qx = mx(control.x)
            val qy = my(control.y)
            val ex = mx(end.x)
            val ey = my(end.y)
            val c1x = curX + (2f / 3f) * (qx - curX)
            val c1y = curY + (2f / 3f) * (qy - curY)
            val c2x = ex + (2f / 3f) * (qx - ex)
            val c2y = ey + (2f / 3f) * (qy - ey)
            stream.curveTo(c1x, c1y, c2x, c2y, ex, ey)
            curX = ex
            curY = ey
        }

        for (i in 1 until leftPoints.size) {
            val p1 = leftPoints[i - 1]
            val p2 = leftPoints[i]
            val mid = PointF((p1.x + p2.x) / 2f, (p1.y + p2.y) / 2f)
            quadToModel(p1, mid)
        }

        val leftLast = leftPoints.last()
        curX = mx(leftLast.x)
        curY = my(leftLast.y)
        stream.lineTo(curX, curY)

        val endPt = points.last()
        val endR = endPt.width / 2f
        val endDx = leftPoints.last().x - endPt.x
        val endDy = leftPoints.last().y - endPt.y
        val endAngle = atan2(endDy, endDx)
        val capSteps = 12
        for (i in 0..capSteps) {
            val a = endAngle - (Math.PI.toFloat() * i / capSteps)
            curX = mx(endPt.x + cos(a) * endR)
            curY = my(endPt.y + sin(a) * endR)
            stream.lineTo(curX, curY)
        }

        val rightLast = rightPoints.last()
        curX = mx(rightLast.x)
        curY = my(rightLast.y)
        stream.lineTo(curX, curY)

        for (i in rightPoints.indices.reversed().drop(1)) {
            val p1 = rightPoints[i + 1]
            val p2 = rightPoints[i]
            val mid = PointF((p1.x + p2.x) / 2f, (p1.y + p2.y) / 2f)
            quadToModel(p1, mid)
        }

        val rightFirst = rightPoints.first()
        curX = mx(rightFirst.x)
        curY = my(rightFirst.y)
        stream.lineTo(curX, curY)

        val startPt = points.first()
        val startR = startPt.width / 2f
        val startDx = rightPoints.first().x - startPt.x
        val startDy = rightPoints.first().y - startPt.y
        val startAngle = atan2(startDy, startDx)
        for (i in 0..capSteps) {
            val a = startAngle - (Math.PI.toFloat() * i / capSteps)
            curX = mx(startPt.x + cos(a) * startR)
            curY = my(startPt.y + sin(a) * startR)
            stream.lineTo(curX, curY)
        }

        stream.closePath()
        stream.fill()
        stream.restoreGraphicsState()
    }

    private fun drawFilledEllipsePdf(
        stream: PDPageContentStream,
        cx: Float,
        cy: Float,
        rx: Float,
        ry: Float
    ) {
        if (rx <= 0f || ry <= 0f) return
        val k = 0.5522848f
        stream.moveTo(cx, cy + ry)
        stream.curveTo(cx + k * rx, cy + ry, cx + rx, cy + k * ry, cx + rx, cy)
        stream.curveTo(cx + rx, cy - k * ry, cx + k * rx, cy - ry, cx, cy - ry)
        stream.curveTo(cx - k * rx, cy - ry, cx - rx, cy - k * ry, cx - rx, cy)
        stream.curveTo(cx - rx, cy + k * ry, cx - k * rx, cy + ry, cx, cy + ry)
        stream.closePath()
        stream.fill()
    }

    private fun drawShape(stream: PDPageContentStream, stroke: StrokeWithSamples, pageWidth: Float, pageHeight: Float, modelW: Float = MODEL_W, modelH: Float = MODEL_H) {
        // Fix #1: scale model-space bounds to actual PDF page dimensions.
        val ratioX = pageWidth  / modelW
        val ratioY = pageHeight / modelH

        val color = android.graphics.Color.valueOf(stroke.stroke.color)
        // android.graphics.Color.alpha() 回傳 0..255（不是 0..1！）；PDF 的 alpha 常數要 0..1。
        val alpha = color.alpha() / 255f

        val s = stroke.stroke
        val pdfLeft   = s.boundsLeft * ratioX
        val pdfBottom = pageHeight - s.boundsBottom * ratioY
        val pdfWidth  = (s.boundsRight  - s.boundsLeft) * ratioX
        val pdfHeight = (s.boundsBottom - s.boundsTop)  * ratioY
        val scaledSW  = s.strokeWidth * ratioX

        stream.saveGraphicsState()
        val gs = PDExtendedGraphicsState()
        gs.setStrokingAlphaConstant(alpha)
        stream.setGraphicsStateParameters(gs)
        stream.setStrokingColor(color.red(), color.green(), color.blue())
        stream.setLineWidth(scaledSW)

        val shapeType = ShapeGeometry.parseType(s.shapeType)
        when (shapeType) {
            ShapeType.RECT -> {
                stream.addRect(pdfLeft, pdfBottom, pdfWidth, pdfHeight)
                stream.stroke()
            }
            ShapeType.CIRCLE -> {
                // Approximate ellipse with 4 cubic Bézier arcs (κ ≈ 0.5523).
                val cx = pdfLeft + pdfWidth  / 2f
                val cy = pdfBottom + pdfHeight / 2f
                val rx = pdfWidth  / 2f
                val ry = pdfHeight / 2f
                val k  = 0.5522848f
                stream.moveTo(cx, cy + ry)
                stream.curveTo(cx + k * rx, cy + ry, cx + rx, cy + k * ry, cx + rx, cy)
                stream.curveTo(cx + rx, cy - k * ry, cx + k * rx, cy - ry, cx, cy - ry)
                stream.curveTo(cx - k * rx, cy - ry, cx - rx, cy - k * ry, cx - rx, cy)
                stream.curveTo(cx - rx, cy + k * ry, cx - k * rx, cy + ry, cx, cy + ry)
                stream.closeAndStroke()
            }
            ShapeType.LINE, ShapeType.ARROW -> {
                val pts = stroke.points
                if (pts.size >= 2) {
                    // Convert to PDF space before drawing (Y-flipped, scaled).
                    val pdfP0x = pts.first().x * ratioX
                    val pdfP0y = pageHeight - pts.first().y * ratioY
                    val pdfP1x = pts.last().x  * ratioX
                    val pdfP1y = pageHeight - pts.last().y  * ratioY
                    stream.moveTo(pdfP0x, pdfP0y)
                    stream.lineTo(pdfP1x, pdfP1y)
                    stream.stroke()
                    if (shapeType == ShapeType.ARROW) {
                        // Pass PDF-space coords; drawArrowHeadPdf no longer needs pageHeight.
                        drawArrowHeadPdf(stream, pdfP0x, pdfP0y, pdfP1x, pdfP1y, scaledSW)
                    }
                }
            }
            else -> {
                // 不認得的 shapeType：不要靜默消失；記錄並以兩端點直線保底。
                if (s.shapeType != null) {
                    android.util.Log.w(
                        "PdfExporter",
                        "drawShape: unknown shapeType '${s.shapeType}' — falling back to line"
                    )
                }
                val pts = stroke.points
                if (pts.size >= 2) {
                    stream.moveTo(pts.first().x * ratioX, pageHeight - pts.first().y * ratioY)
                    stream.lineTo(pts.last().x * ratioX, pageHeight - pts.last().y * ratioY)
                    stream.stroke()
                }
            }
        }
        stream.restoreGraphicsState()
    }

    /**
     * Draws a two-line arrow head.
     * All coordinates must already be in PDF space (Y-up, scaled).
     * [sw] is the already-scaled stroke width in PDF points.
     */
    private fun drawArrowHeadPdf(
        stream: PDPageContentStream,
        sx: Float, sy: Float, ex: Float, ey: Float,
        sw: Float
    ) {
        val headSize   = sw * 5f + 10f
        // Angle is computed in PDF space (Y-up), so atan2 is correct as-is.
        val angle      = atan2((ey - sy).toDouble(), (ex - sx).toDouble())
        val leftAngle  = angle + Math.PI * 0.75
        val rightAngle = angle - Math.PI * 0.75
        val lx = ex + (headSize * cos(leftAngle)).toFloat()
        val ly = ey + (headSize * sin(leftAngle)).toFloat()
        val rx = ex + (headSize * cos(rightAngle)).toFloat()
        val ry = ey + (headSize * sin(rightAngle)).toFloat()

        // Coords are already in PDF space, no Y-flip needed.
        stream.moveTo(ex, ey)
        stream.lineTo(lx, ly)
        stream.stroke()
        stream.moveTo(ex, ey)
        stream.lineTo(rx, ry)
        stream.stroke()
    }

    /**
     * Fix #3: Renders text (including CJK, emoji, stamps) via Android Canvas → Bitmap → PDF image.
     * This avoids the Latin-only limitation of PDType1Font and supports the full Unicode range.
     */
    private fun drawTextAnnotation(
        stream: PDPageContentStream,
        document: PDDocument,
        context: Context,
        ann: TextAnnotation,
        pageWidth: Float,
        pageHeight: Float,
        modelW: Float,
        modelH: Float
    ) {
        try {
            val ratioX = pageWidth  / modelW
            val ratioY = pageHeight / modelH

            val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
                textSize = ann.fontSize * BITMAP_SCALE
                color    = ann.colorArgb
                typeface = if (ann.isStamp) android.graphics.Typeface.DEFAULT
                           else android.graphics.Typeface.DEFAULT_BOLD
            }

            val boxW = ann.boxWidth?.takeIf { it > 0f }
            val lines = if (boxW != null) wrapTextLines(ann.text, ann.fontSize, boxW)
                        else ann.text.split("\n")
            val fm        = paint.fontMetrics
            val lineHeight = -fm.ascent + fm.descent + fm.leading
            val textWidth = if (boxW != null) boxW * BITMAP_SCALE
                            else (lines.maxOfOrNull { paint.measureText(it) } ?: 1f).coerceAtLeast(1f)
            val bmpW      = (textWidth + 4f).toInt()
            val bmpH      = (lineHeight * lines.size + 4f).toInt().coerceAtLeast(1)

            val bmp = android.graphics.Bitmap.createBitmap(bmpW, bmpH, android.graphics.Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            val boxWPx = boxW?.times(BITMAP_SCALE) ?: 0f
            lines.forEachIndexed { i, line ->
                val off = when (ann.alignment) {
                    1 -> ((boxWPx - paint.measureText(line)) / 2f).coerceAtLeast(0f)
                    2 -> (boxWPx - paint.measureText(line)).coerceAtLeast(0f)
                    else -> 0f
                }
                canvas.drawText(line, 2f + off, -fm.ascent + 2f + i * lineHeight, paint)
            }

            val baos = ByteArrayOutputStream()
            bmp.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, baos)
            bmp.recycle()

            val imgXObj = PDImageXObject.createFromByteArray(document, baos.toByteArray(), "txt")

            // Convert bitmap pixel dimensions back to PDF points, then apply page ratio.
            val pdfW = bmpW / BITMAP_SCALE * ratioX
            val pdfH = bmpH / BITMAP_SCALE * ratioY
            val pdfX = ann.modelX * ratioX
            // PDF Y-origin is bottom-left; subtract pdfH so the text top aligns with modelY.
            val pdfY = pageHeight - ann.modelY * ratioY - pdfH

            stream.drawImage(imgXObj, pdfX, pdfY, pdfW, pdfH)
        } catch (e: Exception) {
            android.util.Log.w("PdfExporter", "text annotation render failed; skipped", e)
        }
    }

    private fun drawImageAnnotation(
        stream: PDPageContentStream,
        document: PDDocument,
        context: Context,
        ann: ImageAnnotation,
        pageWidth: Float,
        pageHeight: Float,
        modelW: Float,
        modelH: Float
    ) {
        try {
            val bmp = decodeBoundedForExport(context, ann, pageWidth, pageHeight, modelW, modelH) ?: return

            // Fix #1: scale model coords to PDF page dimensions.
            val ratioX = pageWidth  / modelW
            val ratioY = pageHeight / modelH

            val baos = ByteArrayOutputStream()
            // Fix #4: preserve alpha channel — use PNG for images with transparency, JPEG otherwise.
            val format  = if (bmp.hasAlpha()) android.graphics.Bitmap.CompressFormat.PNG
                          else android.graphics.Bitmap.CompressFormat.JPEG
            val quality = if (format == android.graphics.Bitmap.CompressFormat.PNG) 100 else 90
            bmp.compress(format, quality, baos)
            bmp.recycle()

            val imgXObj = PDImageXObject.createFromByteArray(document, baos.toByteArray(), "img")

            val pdfX = ann.modelX     * ratioX
            val pdfW = ann.modelWidth  * ratioX
            val pdfH = ann.modelHeight * ratioY
            val pdfY = pageHeight - ann.modelY * ratioY - pdfH
            // M5: model rotation is clockwise on screen (y-down) = clockwise in PDF
            // user space too, i.e. a negative PDF (counterclockwise-positive) angle.
            if (ann.rotation != 0f) {
                val pdfCx = (ann.modelX + ann.modelWidth / 2f) * ratioX
                val pdfCy = pageHeight - (ann.modelY + ann.modelHeight / 2f) * ratioY
                stream.saveGraphicsState()
                stream.transform(
                    Matrix.getRotateInstance(Math.toRadians(-ann.rotation.toDouble()), pdfCx, pdfCy)
                )
                stream.drawImage(imgXObj, pdfX, pdfY, pdfW, pdfH)
                stream.restoreGraphicsState()
            } else {
                stream.drawImage(imgXObj, pdfX, pdfY, pdfW, pdfH)
            }
        } catch (e: Exception) {
            android.util.Log.w("PdfExporter", "image annotation render failed; skipped", e)
        }
    }

    /**
     * 匯出用有界解碼：照片原圖可達數千 px，但寫進 PDF 只需 pdfW×pdfH 點（2x 足夠）。
     * 先讀尺寸挑 inSampleSize 再解碼，避免一頁多圖就吃掉數百 MB（長文件匯出爆 heap 主因）。
     */
    private fun decodeBoundedForExport(
        context: Context,
        ann: ImageAnnotation,
        pageWidth: Float,
        pageHeight: Float,
        modelW: Float,
        modelH: Float,
        maxTargetPx: Int = 2048
    ): android.graphics.Bitmap? {
        val uri = Uri.parse(ann.uri)
        // 目標像素＝實際要寫進 PDF 的點尺寸 × 2（144dpi，與 BITMAP_SCALE 同級）
        val pdfW = (ann.modelWidth * (pageWidth / modelW)).coerceAtLeast(1f)
        val pdfH = (ann.modelHeight * (pageHeight / modelH)).coerceAtLeast(1f)
        val targetW = (pdfW * BITMAP_SCALE).toInt().coerceIn(1, maxTargetPx)
        val targetH = (pdfH * BITMAP_SCALE).toInt().coerceIn(1, maxTargetPx)

        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, bounds)
        }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return null

        var sample = 1
        while (bounds.outWidth / (sample * 2) >= targetW && bounds.outHeight / (sample * 2) >= targetH) {
            sample *= 2
        }
        val opts = BitmapFactory.Options().apply { inSampleSize = sample }
        val decoded = context.contentResolver.openInputStream(uri)?.use {
            BitmapFactory.decodeStream(it, null, opts)
        } ?: return null

        // 邊界保險：解出來仍遠超目標就再縮一次（decodeStream 不支援縮放，只能 recycle 重解）
        val stillTooBig = decoded.width > targetW * 4 || decoded.height > targetH * 4
        if (stillTooBig) {
            val w = decoded.width.toFloat()
            val h = decoded.height.toFloat()
            val shrink = minOf(targetW / w, targetH / h).coerceAtLeast(0.01f)
            val scaled = android.graphics.Bitmap.createScaledBitmap(
                decoded, (w * shrink).toInt().coerceAtLeast(1), (h * shrink).toInt().coerceAtLeast(1), true
            )
            if (scaled !== decoded) decoded.recycle()
            return scaled
        }
        return decoded
    }

    private suspend fun showToast(context: Context, message: String) {
        withContext(Dispatchers.Main) {
            Toast.makeText(context, message, Toast.LENGTH_LONG).show()
        }
    }
}
