package com.vic.inkflow.ios

import androidx.compose.ui.window.ComposeUIViewController
import com.vic.inkflow.data.store.DocumentSource
import com.vic.inkflow.data.store.IosDocumentSource
import com.vic.inkflow.ui.InkFlowIosApp

private var appDocumentsBase: String? = null

/** Called once from Swift before the Compose view is created. */
fun setAppDocumentsBase(path: String) {
    appDocumentsBase = path
}

fun iosDocumentSource(): DocumentSource {
    val base = appDocumentsBase
    return if (base != null) IosDocumentSource(base) else IosDocumentSource()
}

@Suppress("FunctionName", "unused")
fun MainViewController() = ComposeUIViewController { InkFlowIosApp(iosDocumentSource()) }
