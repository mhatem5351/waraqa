package app.waraqa.data

import android.util.Log
import app.waraqa.core.Document
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Normalised OCR text in memory, one entry per page, filled from ocr/<pageId>.txt on the first search.
 * The original text stays on disk and is read only to cut a snippet for a page that matched.
 */
internal class SearchIndex(private val layout: Layout) {
    private val normalized = ConcurrentHashMap<PageRef, String>()
    private val loadLock = Mutex()
    private var loaded = false

    fun put(ref: PageRef, plainText: String) {
        normalized[ref] = SearchText.normalize(plainText)
    }

    fun remove(ref: PageRef) {
        normalized.remove(ref)
    }

    fun removeDocument(documentId: String) {
        normalized.keys.removeAll { it.documentId == documentId }
    }

    suspend fun search(query: String, documents: List<Document>): List<SearchHit> {
        val tokens = SearchText.tokens(query)
        if (tokens.isEmpty()) return emptyList()
        ensureLoaded(documents)

        val hits = ArrayList<SearchHit>()
        for (document in documents) {
            currentCoroutineContext().ensureActive()
            if (SearchText.matches(SearchText.normalize(document.title), tokens)) {
                hits += SearchHit(document.id, document.pages.first().id, document.title)
                if (hits.size >= MAX_HITS) return hits
            }
            for (page in document.pages) {
                val ref = PageRef(document.id, page.id)
                val text = normalized[ref] ?: continue
                if (!SearchText.matches(text, tokens)) continue
                val snippet = readText(ref)?.let { SearchText.snippet(it, tokens) } ?: continue
                hits += SearchHit(document.id, page.id, snippet)
                if (hits.size >= MAX_HITS) return hits
            }
        }
        return hits
    }

    private suspend fun ensureLoaded(documents: List<Document>) {
        loadLock.withLock {
            if (loaded) return
            for (document in documents) {
                currentCoroutineContext().ensureActive()
                for (page in document.pages) {
                    val ref = PageRef(document.id, page.id)
                    if (!normalized.containsKey(ref)) readText(ref)?.let { put(ref, it) }
                }
            }
            loaded = true
        }
    }

    private fun readText(ref: PageRef): String? {
        val file = layout.ocrText(ref.documentId, ref.pageId)
        return try {
            if (file.exists()) file.readText() else null
        } catch (e: Exception) {
            Log.w(TAG, "Can't read $file", e)
            null
        }
    }

    private companion object {
        const val TAG = "SearchIndex"
        const val MAX_HITS = 200
    }
}
