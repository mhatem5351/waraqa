package app.waraqa.app.library

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.waraqa.R
import app.waraqa.app.WaraqaApp
import app.waraqa.app.common.PageThumbnail
import app.waraqa.app.common.highlighted
import app.waraqa.core.Document
import app.waraqa.data.SearchHit
import app.waraqa.designsystem.PaperSheet
import app.waraqa.designsystem.RoundIconButton
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaIcon
import app.waraqa.designsystem.WaraqaIcons
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private sealed interface SearchState {
    data object Idle : SearchState
    data object Loading : SearchState
    data class Done(val hits: List<SearchHit>) : SearchState
    data object Failed : SearchState
}

/** A full screen for searching, with the field at the bottom where the thumb already is. */
@Composable
fun SearchOverlay(
    app: WaraqaApp,
    onDismiss: () -> Unit,
    onOpenHit: (documentId: String, pageId: String) -> Unit,
) {
    val repository = app.repository
    val allDocuments by repository.documents.collectAsStateWithLifecycle()
    val hidden = app.controller.hiddenDocuments
    val documents = remember(allDocuments, hidden) { allDocuments.filterNot { it.id in hidden } }
    var query by rememberSaveable { mutableStateOf("") }
    var state by remember { mutableStateOf<SearchState>(SearchState.Idle) }
    val focus = remember { FocusRequester() }
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = MaterialTheme.colorScheme

    BackHandler(onBack = onDismiss)
    LaunchedEffect(Unit) { focus.requestFocus() }
    LaunchedEffect(query) {
        val trimmed = query.trim()
        if (trimmed.isEmpty()) {
            state = SearchState.Idle
            return@LaunchedEffect
        }
        delay(180)
        if (state !is SearchState.Done) state = SearchState.Loading
        state = try {
            SearchState.Done(repository.search(trimmed))
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            SearchState.Failed
        }
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(colors.background)
            .statusBarsPadding()
            .navigationBarsPadding()
            .imePadding(),
    ) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            when (val current = state) {
                SearchState.Idle -> CenteredNote(stringResource(R.string.search_prompt))
                SearchState.Loading -> CircularProgressIndicator(
                    Modifier.align(Alignment.Center).size(28.dp),
                    color = colors.onBackground,
                    strokeWidth = 2.dp,
                )
                SearchState.Failed -> CenteredNote(stringResource(R.string.search_failed))
                is SearchState.Done -> {
                    if (current.hits.isEmpty()) {
                        CenteredNote(stringResource(R.string.search_no_results, query.trim()))
                    } else {
                        val byId = remember(documents) { documents.associateBy(Document::id) }
                        // Lazy keys must be unique, and two hits can be the same text on the same page.
                        val hits = remember(current.hits, byId) {
                            current.hits.filter { it.documentId in byId }.distinctBy { hitKey(it) }
                        }
                        LazyColumn(
                            contentPadding = PaddingValues(horizontal = Space.edge, vertical = Space.md),
                        ) {
                            items(hits, key = ::hitKey) { hit ->
                                byId[hit.documentId]?.let { document ->
                                    SearchRow(
                                        app = app,
                                        document = document,
                                        hit = hit,
                                        query = query.trim(),
                                        onClick = {
                                            keyboard?.hide()
                                            onOpenHit(hit.documentId, hit.pageId)
                                        },
                                    )
                                    HorizontalDivider(color = colors.outlineVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
        HorizontalDivider(color = colors.onBackground, thickness = 1.dp)
        Row(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.sm),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RoundIconButton(WaraqaIcons.Back, stringResource(R.string.action_back), onDismiss)
            Box(Modifier.weight(1f).padding(vertical = Space.md), contentAlignment = Alignment.CenterStart) {
                if (query.isEmpty()) {
                    Text(
                        stringResource(R.string.search_hint),
                        style = MaterialTheme.typography.bodyLarge,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                BasicTextField(
                    value = query,
                    onValueChange = { query = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = colors.onBackground,
                        textDirection = TextDirection.Content,
                    ),
                    cursorBrush = SolidColor(colors.onBackground),
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                    modifier = Modifier
                        .fillMaxWidth()
                        .focusRequester(focus),
                )
            }
            if (query.isNotEmpty()) {
                RoundIconButton(WaraqaIcons.Close, stringResource(R.string.search_clear), { query = "" })
            } else {
                Box(Modifier.size(Space.touch), contentAlignment = Alignment.Center) {
                    WaraqaIcon(WaraqaIcons.Search, null, tint = colors.onSurfaceVariant)
                }
            }
        }
    }
}

private fun hitKey(hit: SearchHit): String = "${hit.documentId}/${hit.pageId}/${hit.snippet}"

@Composable
private fun CenteredNote(text: String) {
    Box(Modifier.fillMaxSize().padding(Space.xxl), contentAlignment = Alignment.Center) {
        Text(
            text,
            style = MaterialTheme.typography.titleLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun SearchRow(
    app: WaraqaApp,
    document: Document,
    hit: SearchHit,
    query: String,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val marker = colors.primaryContainer
    val page = document.pages.firstOrNull { it.id == hit.pageId } ?: document.pages.firstOrNull()
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(vertical = Space.md),
        horizontalArrangement = Arrangement.spacedBy(Space.md),
    ) {
        PaperSheet(Modifier.size(width = 54.dp, height = 72.dp)) {
            if (page != null) {
                PageThumbnail(app.repository, document.id, page, document.updatedAtMillis, targetPx = 240)
            }
        }
        Column(Modifier.weight(1f)) {
            Text(
                remember(document.title, query, marker) { highlighted(document.title, query, marker) },
                style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (hit.snippet.isNotBlank() && hit.snippet != document.title) {
                Text(
                    remember(hit.snippet, query, marker) { highlighted(hit.snippet, query, marker) },
                    style = MaterialTheme.typography.bodyMedium.copy(textDirection = TextDirection.Content),
                    color = colors.onSurfaceVariant,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
    }
}
