package app.waraqa.app.library

import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.waraqa.R
import app.waraqa.app.WaraqaApp
import app.waraqa.app.common.sharePdfs
import app.waraqa.app.settings.AppSettings
import app.waraqa.app.settings.SettingsSheet
import app.waraqa.data.PdfQuality
import app.waraqa.designsystem.ActionTile
import app.waraqa.designsystem.RoundIconButton
import app.waraqa.designsystem.SealButton
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaIcons

private val DockHeight = 132.dp

// Only the first landing in a process gets the stamped entrance.
private var hasStampedIn = false

@Composable
fun LibraryScreen(
    app: WaraqaApp,
    onScan: () -> Unit,
    onOpenDocument: (documentId: String, pageId: String?) -> Unit,
) {
    val controller = app.controller
    val repository = app.repository
    val allDocuments by repository.documents.collectAsStateWithLifecycle()
    val hidden = controller.hiddenDocuments
    val documents = remember(allDocuments, hidden) { allDocuments.filterNot { it.id in hidden } }
    val ocr by repository.ocrProgress.collectAsStateWithLifecycle()
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val context = LocalContext.current

    var searching by rememberSaveable { mutableStateOf(false) }
    var settingsOpen by rememberSaveable { mutableStateOf(false) }
    var renaming by rememberSaveable { mutableStateOf<String?>(null) }
    var selected by rememberSaveable(saver = selectionSaver) { mutableStateOf(emptySet<String>()) }
    val selecting = selected.isNotEmpty()

    // Documents arrive just after launch: the empty state waits, so it never flashes at people who have some.
    val emptyAllowed by repository.isLoaded.collectAsStateWithLifecycle()

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris: List<Uri> ->
        controller.importImages(uris, documentId = null) { document -> onOpenDocument(document.id, null) }
    }
    val openPicker = {
        picker.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
    }

    BackHandler(enabled = selecting) { selected = emptySet() }

    val stampIn = remember { !hasStampedIn }
    LaunchedEffect(Unit) { hasStampedIn = true }

    val gridState = rememberLazyStaggeredGridState()
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val navBottom = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()

    Box(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))) {
        // Search replaces the library rather than covering it, so nothing beneath takes touches or
        // accessibility focus. The grid's scroll position is held above and survives.
        if (searching) {
            SearchOverlay(
                app = app,
                onDismiss = { searching = false },
                onOpenHit = { documentId, pageId ->
                    searching = false
                    onOpenDocument(documentId, pageId)
                },
            )
        } else if (documents.isEmpty() && emptyAllowed) {
            Box(Modifier.fillMaxSize().padding(top = statusTop)) {
                Masthead(
                    documentCount = 0,
                    ocrPending = ocr.pendingPages,
                    onSettings = { settingsOpen = true },
                    animateRule = stampIn,
                    modifier = Modifier.padding(horizontal = Space.edge),
                )
                EmptyLibrary(Modifier.fillMaxSize().padding(top = 148.dp, bottom = DockHeight + navBottom))
            }
        } else {
            LazyVerticalStaggeredGrid(
                columns = StaggeredGridCells.Adaptive(152.dp),
                state = gridState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(
                    start = Space.lg,
                    end = Space.lg,
                    top = statusTop,
                    bottom = DockHeight + navBottom + Space.xl,
                ),
                horizontalArrangement = Arrangement.spacedBy(Space.md),
                verticalItemSpacing = Space.lg,
            ) {
                item(key = "masthead", span = StaggeredGridItemSpan.FullLine, contentType = "masthead") {
                    Masthead(
                        documentCount = documents.size,
                        ocrPending = ocr.pendingPages,
                        onSettings = { settingsOpen = true },
                        animateRule = stampIn,
                        modifier = Modifier.padding(horizontal = Space.xs),
                    )
                }
                documents.firstOrNull()?.let { first ->
                    item(key = first.id, contentType = "document") {
                        DocumentCard(
                            document = first,
                            repository = repository,
                            selected = first.id in selected,
                            onClick = {
                                if (selecting) selected = selected.toggled(first.id) else onOpenDocument(first.id, null)
                            },
                            onLongClick = { selected = selected.toggled(first.id) },
                            modifier = Modifier.animateItem(),
                        )
                    }
                }
                // A short gap starts the second column lower, so the shelf reads as sheets on a desk, not a table.
                item(key = "column-offset", contentType = "offset") { Spacer(Modifier.height(Space.xl)) }
                items(documents.drop(1), key = { it.id }, contentType = { "document" }) { document ->
                    DocumentCard(
                        document = document,
                        repository = repository,
                        selected = document.id in selected,
                        onClick = {
                            if (selecting) selected = selected.toggled(document.id) else onOpenDocument(document.id, null)
                        },
                        onLongClick = { selected = selected.toggled(document.id) },
                        modifier = Modifier.animateItem(),
                    )
                }
            }
        }

        if (!searching) {
            val canvas = MaterialTheme.colorScheme.background
            // Scrolled sheets fade out under the status bar rather than colliding with its icons.
            Box(
                Modifier
                    .fillMaxWidth()
                    .height(statusTop)
                    .background(Brush.verticalGradient(0f to canvas, 1f to canvas.copy(alpha = 0.6f))),
            )
            AnimatedContent(
                targetState = when {
                    selecting -> DockMode.Selecting
                    else -> DockMode.Normal
                },
                transitionSpec = { fadeIn() togetherWith fadeOut() },
                modifier = Modifier.align(Alignment.BottomCenter),
                label = "dock",
            ) { mode ->
                Box(
                    Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(0f to Color.Transparent, 0.32f to canvas.copy(alpha = 0.94f), 1f to canvas))
                        .navigationBarsPadding()
                        .padding(top = Space.xl, bottom = Space.sm, start = Space.lg, end = Space.lg),
                ) {
                    when (mode) {
                        DockMode.Normal -> Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            ActionTile(WaraqaIcons.Gallery, stringResource(R.string.action_gallery), { openPicker() }, Modifier.weight(1f))
                            SealButton(
                                label = stringResource(R.string.action_scan),
                                icon = WaraqaIcons.Scan,
                                onClick = onScan,
                                stampIn = stampIn,
                            )
                            ActionTile(WaraqaIcons.Search, stringResource(R.string.action_search), { searching = true }, Modifier.weight(1f))
                        }
                        DockMode.Selecting -> SelectionDock(
                            count = selected.size,
                            onClear = { selected = emptySet() },
                            onShare = {
                                val ids = selected.toList()
                                val quality = settings?.defaultQuality ?: PdfQuality.BALANCED
                                selected = emptySet()
                                controller.launchGuarded(R.string.error_export, retryable = true) {
                                    val uris = ids.map { repository.exportPdfForSharing(it, quality) }
                                    if (!context.sharePdfs(uris, controller.string(R.string.chooser_title))) {
                                        controller.message(R.string.error_no_share_target)
                                    }
                                }
                            },
                            onRename = selected.singleOrNull()?.let { only -> { renaming = only } },
                            onDelete = {
                                controller.deleteDocuments(selected)
                                selected = emptySet()
                            },
                        )
                    }
                }
            }

        }
    }

    if (settingsOpen) {
        val current = settings ?: AppSettings()
        SettingsSheet(current, app.settings, onDismiss = { settingsOpen = false })
    }

    val renamingDocument = renaming?.let { id -> documents.firstOrNull { it.id == id } }
    if (renamingDocument != null) {
        RenameSheet(
            initialTitle = renamingDocument.title,
            onConfirm = { title ->
                controller.rename(renamingDocument, title)
                renaming = null
                selected = emptySet()
            },
            onDismiss = { renaming = null },
        )
    }
}

private enum class DockMode { Normal, Selecting }

private fun Set<String>.toggled(id: String): Set<String> = if (id in this) this - id else this + id

private val selectionSaver = listSaver<MutableState<Set<String>>, String>(
    save = { it.value.toList() },
    restore = { mutableStateOf(it.toSet()) },
)

@Composable
private fun SelectionDock(
    count: Int,
    onClear: () -> Unit,
    onShare: () -> Unit,
    onRename: (() -> Unit)?,
    onDelete: () -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            RoundIconButton(WaraqaIcons.Close, stringResource(R.string.action_close), onClear)
            Text(
                pluralStringResource(R.plurals.selected_count, count, count),
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.padding(start = Space.xs),
            )
        }
        Row(Modifier.fillMaxWidth().padding(top = Space.xs)) {
            ActionTile(WaraqaIcons.Share, stringResource(R.string.action_share), onShare, Modifier.weight(1f))
            ActionTile(
                WaraqaIcons.Pencil,
                stringResource(R.string.action_rename),
                { onRename?.invoke() },
                Modifier.weight(1f),
                enabled = onRename != null,
            )
            ActionTile(WaraqaIcons.Delete, stringResource(R.string.action_delete), onDelete, Modifier.weight(1f))
        }
    }
}
