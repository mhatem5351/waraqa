package app.waraqa.app

import android.content.Context
import android.net.Uri
import android.text.format.DateFormat
import androidx.annotation.StringRes
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import app.waraqa.R
import app.waraqa.core.CapturedPage
import app.waraqa.core.Document
import app.waraqa.core.PageEdit
import app.waraqa.data.DocumentRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class ImportProgress(val done: Int, val total: Int)

private const val UNDO_WINDOW_MILLIS = 6_000L

/**
 * The app's actions that outlive any one screen: mutations, undo and user messages. It lives in the
 * Application, so a snackbar and its pending commit also survive the activity being recreated.
 */
class AppController(
    private val context: Context,
    val repository: DocumentRepository,
    val scope: CoroutineScope,
) {
    val snackbar = SnackbarHostState()

    /** Documents deleted but still within their undo window. */
    var hiddenDocuments by mutableStateOf(emptySet<String>())
        private set

    /** Pages deleted but still within their undo window. */
    var hiddenPages by mutableStateOf(emptySet<String>())
        private set

    var importProgress by mutableStateOf<ImportProgress?>(null)
        private set

    private val editLock = Mutex()

    fun string(@StringRes id: Int, vararg args: Any): String = context.getString(id, *args)

    fun plural(id: Int, count: Int): String = context.resources.getQuantityString(id, count, count)

    fun message(text: String) {
        scope.launch {
            snackbar.currentSnackbarData?.dismiss()
            snackbar.showSnackbar(text)
        }
    }

    fun message(@StringRes id: Int) = message(string(id))

    /** Runs [block] so that no failure can crash the app. A failure offers Try again when [retryable]. */
    fun launchGuarded(
        @StringRes failure: Int,
        retryable: Boolean = false,
        onSettled: () -> Unit = {},
        block: suspend () -> Unit,
    ): Job = scope.launch {
        try {
            block()
            onSettled()
        } catch (e: CancellationException) {
            onSettled()
            throw e
        } catch (_: Exception) {
            // Settled before the snackbar, which can stay up for a while.
            onSettled()
            val retry = showFailure(failure, retryable)
            if (retry) launchGuarded(failure, retryable, onSettled, block)
        } catch (_: OutOfMemoryError) {
            onSettled()
            showFailure(failure, retryable = false)
        }
    }

    private suspend fun showFailure(@StringRes failure: Int, retryable: Boolean): Boolean {
        snackbar.currentSnackbarData?.dismiss()
        val result = snackbar.showSnackbar(
            message = string(failure),
            actionLabel = if (retryable) string(R.string.action_retry) else null,
            duration = if (retryable) SnackbarDuration.Long else SnackbarDuration.Short,
        )
        return result == SnackbarResult.ActionPerformed
    }

    /** Applies a change to a page based on its latest saved edit, so quick repeated taps all count. */
    fun editPage(documentId: String, pageId: String, change: (PageEdit) -> PageEdit) {
        launchGuarded(R.string.error_edit) {
            editLock.withLock {
                val page = repository.documents.value.firstOrNull { it.id == documentId }
                    ?.pages?.firstOrNull { it.id == pageId } ?: return@withLock
                val edit = change(page.edit)
                if (edit != page.edit) repository.updatePage(documentId, pageId, edit)
            }
        }
    }

    fun editAllPages(documentId: String, change: (PageEdit) -> PageEdit, onDone: () -> Unit = {}) {
        launchGuarded(R.string.error_edit) {
            editLock.withLock { repository.updatePages(documentId, change) }
            onDone()
        }
    }

    fun movePage(documentId: String, from: Int, to: Int) {
        launchGuarded(R.string.error_edit) {
            editLock.withLock { repository.movePage(documentId, from, to) }
        }
    }

    fun rename(document: Document, title: String) {
        val trimmed = title.trim()
        if (trimmed.isEmpty() || trimmed == document.title) return
        launchGuarded(R.string.error_edit) {
            repository.rename(document.id, trimmed)
            val undone = offerUndo(string(R.string.renamed))
            if (undone) repository.rename(document.id, document.title)
        }
    }

    /** Hides documents at once and only erases them when the undo window closes. */
    fun deleteDocuments(ids: Set<String>) {
        if (ids.isEmpty()) return
        hiddenDocuments = hiddenDocuments + ids
        scope.launch {
            val undone = offerUndo(plural(R.plurals.deleted_documents, ids.size))
            try {
                if (!undone) ids.forEach { repository.delete(it) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message(R.string.error_delete)
            } finally {
                hiddenDocuments = hiddenDocuments - ids
            }
        }
    }

    fun deletePage(documentId: String, pageId: String, onUndo: () -> Unit = {}) {
        hiddenPages = hiddenPages + pageId
        scope.launch {
            val undone = offerUndo(string(R.string.page_deleted))
            try {
                if (undone) onUndo() else editLock.withLock { repository.deletePage(documentId, pageId) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                message(R.string.error_delete)
            } finally {
                hiddenPages = hiddenPages - pageId
            }
        }
    }

    private suspend fun offerUndo(text: String): Boolean {
        // Closing the current snackbar commits its action, so nothing waits behind the new one.
        snackbar.currentSnackbarData?.dismiss()
        // Material's Long is 10 s, too long to hold back a delete or to sit over the page.
        val result = withTimeoutOrNull(UNDO_WINDOW_MILLIS) {
            snackbar.showSnackbar(text, actionLabel = string(R.string.action_undo), duration = SnackbarDuration.Indefinite)
        }
        return result == SnackbarResult.ActionPerformed
    }

    fun defaultTitle(): String {
        val pattern = DateFormat.getBestDateTimePattern(Locale.getDefault(), "dMMMjmm")
        return string(R.string.default_title, SimpleDateFormat(pattern, Locale.getDefault()).format(Date()))
    }

    /**
     * Stores what the capture screen produced according to [route]. On failure it reports through
     * [onBusy] and offers Try again, keeping the pages in memory for as long as the offer stands.
     */
    fun saveCaptured(
        route: Route.Capture,
        pages: List<CapturedPage>,
        onBusy: (Boolean) -> Unit,
        onSaved: (Document) -> Unit,
    ) {
        // A stale Try again from an earlier failure must not save these pages a second time.
        snackbar.currentSnackbarData?.dismiss()
        scope.launch {
            onBusy(true)
            try {
                val documentId = route.documentId
                val replaced = route.replacePageId
                val document = when {
                    documentId == null -> repository.createDocument(pages, defaultTitle())
                    replaced != null -> repository.replacePageImage(documentId, replaced, pages.first())
                    else -> repository.addPages(documentId, pages)
                }
                onBusy(false)
                onSaved(document)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                onBusy(false)
                if (showFailure(R.string.error_save, retryable = true)) saveCaptured(route, pages, onBusy, onSaved)
            }
        }
    }

    /**
     * Imports gallery images into [documentId], or into a new document when it's null. An unreadable
     * image is skipped and counted instead of failing the whole batch.
     */
    fun importImages(uris: List<Uri>, documentId: String?, onSaved: (Document) -> Unit) {
        if (uris.isEmpty()) return
        launchGuarded(R.string.error_import) {
            try {
                importProgress = ImportProgress(0, uris.size)
                val pages = ArrayList<CapturedPage>(uris.size)
                uris.forEachIndexed { index, uri ->
                    try {
                        pages += repository.importImage(uri)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // Reported as a count below.
                    }
                    importProgress = ImportProgress(index + 1, uris.size)
                }
                val failed = uris.size - pages.size
                if (pages.isEmpty()) {
                    message(R.string.error_import)
                    return@launchGuarded
                }
                val document = if (documentId == null) {
                    repository.createDocument(pages, defaultTitle())
                } else {
                    repository.addPages(documentId, pages)
                }
                onSaved(document)
                if (failed > 0) message(plural(R.plurals.import_some_failed, failed))
            } finally {
                importProgress = null
            }
        }
    }
}
