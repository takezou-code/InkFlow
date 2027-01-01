package com.vic.inkflow.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.vic.inkflow.data.store.DocumentRef
import com.vic.inkflow.data.store.DocumentSource
import com.vic.inkflow.data.store.IosDocumentSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Library state for the iOS shell (M1).
 *
 * The store is the shared [DocumentSource] contract; this class is the one
 * place that turns it into Compose state. Everything else in the iOS UI is
 * pure rendering.
 */
class IosLibraryState(
    private val source: DocumentSource = IosDocumentSource(),
    private val scope: CoroutineScope
) {
    var docs by mutableStateOf<List<DocumentRef>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var status by mutableStateOf<String?>(null)
        private set

    fun setImportStatus(message: String) {
        status = message
    }


    fun delete(doc: DocumentRef) {
        scope.launch {
            try {
                val src = source as? IosDocumentSource
                if (src != null) {
                    src.delete(doc.uri)
                    refresh()
                } else {
                    error = "delete not supported"
                }
            } catch (e: Exception) {
                error = e.message ?: "could not delete ${doc.displayName}"
            }
        }
    }

    fun rename(doc: DocumentRef, newName: String) {
        scope.launch {
            try {
                val src = source as? IosDocumentSource
                if (src != null) {
                    src.rename(doc.uri, newName)
                    refresh()
                } else {
                    error = "rename not supported"
                }
            } catch (e: Exception) {
                error = e.message ?: "could not rename ${doc.displayName}"
            }
        }
    }

    fun refresh() {
        scope.launch {
            try {
                docs = withContext(Dispatchers.Default) { source.list() }
                error = null
            } catch (e: Exception) {
                error = e.message ?: "could not list documents"
            }
        }
    }

    fun newDocument() {
        scope.launch {
            try {
                source.create("Note-${com.vic.inkflow.util.iosNowMillis()}.json")
                refresh()
            } catch (e: Exception) {
                error = e.message ?: "could not create document"
            }
        }
    }

    fun importFrom(url: String, fileName: String) {
        scope.launch {
            try {
                source.import(url, fileName)
                refresh()
            } catch (e: Exception) {
                error = e.message ?: "could not import $fileName"
            }
        }
    }
}
