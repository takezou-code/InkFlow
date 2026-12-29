package com.vic.inkflow.ios

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import platform.Foundation.NSURL
import platform.UIKit.UIDocumentPickerDelegateProtocol
import platform.UIKit.UIDocumentPickerViewController
import platform.UIKit.UIApplication
import platform.darwin.NSObject

/**
 * Presents the system Files picker and imports the picked file into the
 * sandboxed document store. Kept as a small NSObject delegate so Compose can
 * trigger it from a button.
 */
class IosImportPicker(
    private val onPicked: (NSURL) -> Unit
) : NSObject(), UIDocumentPickerDelegateProtocol {

    fun present() {
        // The key window's root VC is the Compose host or a SwiftUI host wrapping it.
        val root = UIApplication.sharedApplication.keyWindow?.rootViewController ?: return
        var top = root
        while (top.presentedViewController != null) top = top.presentedViewController!!
        val picker = UIDocumentPickerViewController(
            forOpeningContentTypes = listOf("public.data", "com.adobe.pdf", "public.json", "public.plain-text"),
            asCopy = true
        )
        picker.delegate = this
        top.presentViewController(picker, animated = true, completion = null)
    }

    override fun documentPicker(
        controller: UIDocumentPickerViewController,
        didPickDocumentsAtURLs: List<*>
    ) {
        val url = didPickDocumentsAtURLs.firstOrNull() as? NSURL ?: return
        onPicked(url)
    }
}
