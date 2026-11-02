package app.waraqa.app.review

import android.content.ClipData
import android.os.Build
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ClipEntry
import androidx.compose.ui.platform.LocalClipboard
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.waraqa.R
import app.waraqa.app.WaraqaApp
import app.waraqa.designsystem.Pill
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaIcons
import app.waraqa.designsystem.WaraqaSheet
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

private sealed interface OcrState {
    data object Loading : OcrState
    data class Ready(val text: String) : OcrState
    data object Pending : OcrState
    data object Empty : OcrState
    data object Failed : OcrState
}

/** Recognised text, selectable and copyable. Each paragraph takes its direction from its own content. */
@Composable
fun OcrSheet(app: WaraqaApp, documentId: String, pageId: String, onDismiss: () -> Unit) {
    val repository = app.repository
    val progress by repository.ocrProgress.collectAsStateWithLifecycle()
    var state by remember(pageId) { mutableStateOf<OcrState>(OcrState.Loading) }
    val clipboard = LocalClipboard.current
    val scope = rememberCoroutineScope()
    val clipLabel = stringResource(R.string.ocr_clip_label)

    // Re-reads whenever the queue moves, so text appears here by itself once its page is done.
    LaunchedEffect(pageId, progress.pendingPages) {
        state = try {
            val text = repository.ocr(documentId, pageId)?.plainText()?.trim()
            when {
                !text.isNullOrEmpty() -> OcrState.Ready(text)
                progress.pendingPages > 0 -> OcrState.Pending
                else -> OcrState.Empty
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            OcrState.Failed
        }
    }

    WaraqaSheet(onDismiss = onDismiss, title = stringResource(R.string.ocr_title)) {
        when (val current = state) {
            OcrState.Loading -> CircularProgressIndicator(
                Modifier
                    .align(Alignment.CenterHorizontally)
                    .padding(Space.xl)
                    .size(24.dp),
                color = MaterialTheme.colorScheme.onSurface,
                strokeWidth = 2.dp,
            )
            OcrState.Pending -> OcrNote(stringResource(R.string.ocr_pending))
            OcrState.Empty -> OcrNote(stringResource(R.string.ocr_empty))
            OcrState.Failed -> OcrNote(stringResource(R.string.ocr_failed))
            is OcrState.Ready -> Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                SelectionContainer(
                    Modifier
                        .fillMaxWidth()
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                ) {
                    Text(
                        current.text,
                        style = MaterialTheme.typography.bodyLarge.copy(textDirection = TextDirection.Content),
                        textAlign = TextAlign.Start,
                    )
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                    Pill(
                        text = stringResource(R.string.ocr_copy),
                        selected = false,
                        icon = WaraqaIcons.Copy,
                        role = Role.Button,
                        onClick = {
                            scope.launch {
                                clipboard.setClipEntry(ClipEntry(ClipData.newPlainText(clipLabel, current.text)))
                                // From Android 13 the system shows its own confirmation.
                                if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) {
                                    app.controller.message(R.string.ocr_copied)
                                }
                            }
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun OcrNote(text: String) {
    Text(
        text,
        style = MaterialTheme.typography.bodyLarge,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(vertical = Space.lg),
    )
}
