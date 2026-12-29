package com.vic.inkflow.export

import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import platform.CoreGraphics.CGContextAddLineToPoint
import platform.CoreGraphics.CGContextBeginPath
import platform.CoreGraphics.CGContextMoveToPoint
import platform.CoreGraphics.CGContextSetRGBFillColor
import platform.CoreGraphics.CGContextSetLineCap
import platform.CoreGraphics.CGContextSetLineWidth
import platform.CoreGraphics.CGContextSetRGBStrokeColor
import platform.CoreGraphics.CGContextStrokePath
import platform.CoreGraphics.CGContextTranslateCTM
import platform.CoreGraphics.CGContextScaleCTM
import platform.CoreGraphics.CGLineCap
import platform.Foundation.CFBridgingRelease
import platform.Foundation.CFBridgingRetain
import platform.Foundation.NSData
import platform.Foundation.NSMutableData
import platform.Foundation.getBytes
import platform.CoreGraphics.CGRectMake
import platform.UIKit.UIGraphicsBeginPDFContextToData
import platform.UIKit.UIGraphicsBeginPDFPage
import platform.UIKit.UIGraphicsEndPDFContext
import platform.UIKit.UIGraphicsGetCurrentContext
import platform.UIKit.UIGraphicsGetPDFContextBounds

/**
 * Vector PDF export for iOS (M4): draws the note's strokes straight into a PDF
 * graphics context via UIKit/CoreGraphics — the same stroke coordinates the
 * canvas uses (page fractions), so what you see is what exports.
 */
@OptIn(ExperimentalForeignApi::class)
object IosPdfExport {

    suspend fun export(
        strokes: List<Triple<Int, Float, List<Pair<Float, Float>>>>,
        widthPt: Double = 595.0,
        heightPt: Double = 842.0
    ): ByteArray = withContext(Dispatchers.Default) {
        val data = NSMutableData()
        UIGraphicsBeginPDFContextToData(data, CGRectMake(0.0, 0.0, widthPt, heightPt), null)
        UIGraphicsBeginPDFPage()
        val ctx = UIGraphicsGetCurrentContext()
        if (ctx != null) {
            CGContextScaleCTM(ctx, widthPt, heightPt)
            for ((colorArgb, width, points) in strokes) {
                if (points.size < 2) continue
                val r = ((colorArgb ushr 16) and 0xFF) / 255.0
                val g = ((colorArgb ushr 8) and 0xFF) / 255.0
                val b = (colorArgb and 0xFF) / 255.0
                CGContextSetRGBStrokeColor(ctx, r, g, b, 1.0)
                CGContextSetLineWidth(ctx, (width / 100.0).coerceAtLeast(0.002))
                CGContextSetLineCap(ctx, CGLineCap.kCGLineCapRound)
                CGContextBeginPath(ctx)
                val (x0, y0) = points.first()
                CGContextMoveToPoint(ctx, x0.toDouble(), (1.0 - y0).toDouble())
                for (i in 1 until points.size) {
                    val (x, y) = points[i]
                    CGContextAddLineToPoint(ctx, x.toDouble(), (1.0 - y.toDouble()))
                }
                CGContextStrokePath(ctx)
            }
        }
        UIGraphicsEndPDFContext()
        val bytes = ByteArray(data.length.toInt())
        if (bytes.isNotEmpty()) {
            bytes.usePinned { pinned -> data.getBytes(pinned.addressOf(0), data.length) }
        }
        bytes
    }
}
