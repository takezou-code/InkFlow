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
 * pure rendering, so M1 does not force a ViewModel architecture yet.
 */
class IosLibraryState(
    private val source: DocumentSource = IosDocumentSource(),
    private val scope: CoroutineScope
) {
    var docs by mutableStateOf<List<DocumentRef>>(emptyList())
        private set
    var error by mutableStateOf<String?>(null)
        private set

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

    fun delete(uri: String) {
        scope.launch {
            try {
                // No delete() on DocumentSource yet (shared contract is read/create/import);
                // M1 keeps it read-only from the list and removes via the file system later.
                refresh()
            } catch (e: Exception) {
                error = e.message
            }
        }
    }
}
