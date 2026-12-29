package com.vic.inkflow.render

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import kotlinx.cinterop.ExperimentalForeignApi
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.readValue
import kotlinx.cinterop.useContents
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.jetbrains.skia.Image
import platform.CoreGraphics.CGSizeMake
import platform.CoreGraphics.CGRectMake
import platform.Foundation.NSData
import platform.Foundation.dataWithContentsOfFile
import platform.Foundation.getBytes
import platform.UIKit.UIGraphicsBeginImageContextWithOptions
import platform.UIKit.UIGraphicsEndImageContext
import platform.UIKit.UIGraphicsGetImageFromCurrentImageContext
import platform.UIKit.UIImage
import platform.UIKit.UIImagePNGRepresentation
import platform.UIKit.drawInRect

private fun pathOf(uri: String): String =
    if (uri.startsWith("file://")) uri.removePrefix("file://") else uri

/**
 * Decodes an image with UIKit and bounds the result to [ImageDecoder.DEFAULT_MAX_SIDE_PX]
 * (downscale during decode, not after).
 */
@OptIn(ExperimentalForeignApi::class)
class IosImageDecoder : ImageDecoder {

    override suspend fun decode(uri: String, maxSidePx: Int): ImageBitmap? =
        withContext(Dispatchers.Default) {
            val data = NSData.dataWithContentsOfFile(pathOf(uri)) ?: return@withContext null
            val image = UIImage.imageWithData(data) ?: return@withContext null
            val size = image.size()
            val sw = size.useContents { width }
            val sh = size.useContents { height }
            if (sw <= 0.0 || sh <= 0.0) return@withContext null

            val longest = if (sw > sh) sw else sh
            val scale = if (longest > maxSidePx) maxSidePx / longest else 1.0
            val tw = sw * scale
            val th = sh * scale

            val out = if (scale == 1.0) image else {
                UIGraphicsBeginImageContextWithOptions(CGSizeMake(tw, th), false, 1.0)
                image.drawInRect(CGRectMake(0.0, 0.0, tw, th))
                val scaled = UIGraphicsGetImageFromCurrentImageContext()
                UIGraphicsEndImageContext()
                scaled ?: return@withContext null
            }
            val png = UIImagePNGRepresentation(out) ?: return@withContext null
            val bytes = ByteArray(png.length.toInt())
            bytes.usePinned { pinned -> png.getBytes(pinned.addressOf(0), png.length) }
            Image.makeFromEncoded(bytes).toComposeImageBitmap()
        }
}
