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
        strokes: List<com.vic.inkflow.ui.IosStroke>,
        widthPt: Double = 595.0,
        heightPt: Double = 842.0
    ): ByteArray = withContext(Dispatchers.Default) {
        val data = NSMutableData()
        UIGraphicsBeginPDFContextToData(data, CGRectMake(0.0, 0.0, widthPt, heightPt), null)
        UIGraphicsBeginPDFPage()
        val ctx = UIGraphicsGetCurrentContext()
        if (ctx != null) {
            CGContextScaleCTM(ctx, widthPt, heightPt)
            for (stroke in strokes) {
                val points = stroke.points
                if (points.size < 2) continue
                val r = ((stroke.colorArgb ushr 16) and 0xFF) / 255.0
                val g = ((stroke.colorArgb ushr 8) and 0xFF) / 255.0
                val b = (stroke.colorArgb and 0xFF) / 255.0
                val alpha = if (stroke.isHighlighter) com.vic.inkflow.ui.HIGHLIGHTER_ALPHA.toDouble() else 1.0
                CGContextSetRGBStrokeColor(ctx, r, g, b, alpha)
                CGContextSetLineCap(ctx, CGLineCap.kCGLineCapRound)
                for (i in 1 until points.size) {
                    val a = points[i - 1]
                    val c = points[i]
                    CGContextSetLineWidth(ctx, (maxOf(a.w, c.w) / widthPt).coerceAtLeast(0.001))
                    CGContextBeginPath(ctx)
                    CGContextMoveToPoint(ctx, a.x.toDouble(), (1.0 - a.y).toDouble())
                    CGContextAddLineToPoint(ctx, c.x.toDouble(), (1.0 - c.y).toDouble())
                    CGContextStrokePath(ctx)
                }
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
