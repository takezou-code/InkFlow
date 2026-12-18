package com.vic.inkflow.util

import android.content.Context
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder as PlatformImageDecoder
import android.net.Uri
import android.util.Log
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import com.vic.inkflow.render.ImageDecoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Android image decoder — `BitmapFactory`, with the size bound applied
 * **during** the decode.
 *
 * ## Why the bound matters
 *
 * A 4000×3000 photo decoded at full size is 48 MB of RGBA. Two of those in a
 * document, and the app is gone. `inSampleSize` halves the dimensions before the
 * pixels are allocated, so a 4000×3000 photo at the 2048 px bound costs a
 * quarter of that.
 *
 * The bound is in the **contract** (not in the implementation) because the
 * decision "how big may an image be" belongs to the shared code — the same
 * decision the canvas, the exporter and the AI import all have to agree on.
 */
internal class AndroidImageDecoder(
    private val context: Context
) : ImageDecoder {

    override suspend fun decode(uri: String, maxSidePx: Int): ImageBitmap? =
        withContext(Dispatchers.IO) {
            val parsed = Uri.parse(uri)
            val resolver = context.contentResolver
            val (width, height) = resolver.openInputStream(parsed)?.use { stream ->
                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeStream(stream, null, opts)
                opts.outWidth to opts.outHeight
            } ?: return@withContext null

            if (width <= 0 || height <= 0) {
                // A format BitmapFactory does not know (or a broken file). Decode
                // through ImageDecoder with the same bound: a plain hardware-free
                // decode would allocate 48 MB for a 4000×3000 photo, the exact
                // failure this class exists to prevent.
                return@withContext try {
                    val source = PlatformImageDecoder.createSource(resolver, parsed)
                    PlatformImageDecoder.decodeBitmap(source) { decoder, info, _ ->
                        decoder.allocator = PlatformImageDecoder.ALLOCATOR_SOFTWARE
                        val w = info.size.width
                        val h = info.size.height
                        if (w > 0 && h > 0 && maxSidePx > 0) {
                            val longSide = maxOf(w, h)
                            if (longSide > maxSidePx) {
                                val scale = maxSidePx.toFloat() / longSide
                                decoder.setTargetSize(
                                    (w * scale).toInt().coerceAtLeast(1),
                                    (h * scale).toInt().coerceAtLeast(1)
                                )
                            }
                        }
                    }.asImageBitmap()
                } catch (e: Exception) {
                    Log.w("AndroidImageDecoder", "fallback decode failed for $uri", e)
                    null
                }
            }

            var sample = 1
            while (width / sample > maxSidePx || height / sample > maxSidePx) sample *= 2
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            resolver.openInputStream(parsed)?.use {
                BitmapFactory.decodeStream(it, null, opts)?.asImageBitmap()
            }
        }
}
