package com.vic.inkflow.ui

import android.graphics.Bitmap
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.text.TextRecognition
import com.google.mlkit.vision.text.chinese.ChineseTextRecognizerOptions
import java.io.Closeable
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * ML Kit 中文 OCR（bundled 模型：跟著 APK 打包，離線可用、不依賴 Google Play 服務）。
 *
 * 中文模型同時認拉丁字母，所以不必再加一份 `text-recognition` 的拉丁模型。
 * 一個實例只給一次 OCR 流程用，結束一定要 [close]——ML Kit 的 recognizer 會持有
 * 原生資源，長期不關會漏。
 */
internal class MlKitOcrEngine : Closeable {

    private val recognizer =
        TextRecognition.getClient(ChineseTextRecognizerOptions.Builder().build())

    suspend fun recognize(bitmap: Bitmap): String = suspendCancellableCoroutine { cont ->
        recognizer.process(InputImage.fromBitmap(bitmap, 0))
            .addOnSuccessListener { result -> cont.resume(result.text.trim()) }
            .addOnFailureListener { error -> cont.resumeWithException(error) }
    }

    override fun close() {
        runCatching { recognizer.close() }
    }
}
