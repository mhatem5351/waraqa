package app.waraqa.app.review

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
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import app.waraqa.R
import app.waraqa.app.Route
import app.waraqa.app.WaraqaApp
import app.waraqa.app.common.openPdf
import app.waraqa.app.common.sharePdfs
import app.waraqa.core.Document
import app.waraqa.core.Page
import app.waraqa.core.PageFilter
import app.waraqa.data.PdfQuality
import app.waraqa.designsystem.ActionTile
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaIcons
import app.waraqa.designsystem.WaraqaTheme
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** The low-resolution filter preview being shown over a page until its full render arrives. */
internal data class FilterPreview(val pageId: String, val filter: PageFilter, val image: ImageBitmap)

@Composable
fun ReviewScreen(
    route: Route.Review,
    app: WaraqaApp,
    onBack: () -> Unit,
    onCrop: (pageId: String) -> Unit,
    onRetake: (pageId: String) -> Unit,
    onAddFromCamera: () -> Unit,
    onNewScan: () -> Unit,
) {
    val documents by app.repository.documents.collectAsStateWithLifecycle()
    val controller = app.controller
    val document = documents.firstOrNull { it.id == route.documentId }
    val hiddenWhole = route.documentId in controller.hiddenDocuments

    if (hiddenWhole) {
        // Deleting the last page already navigated back; this only shows during the exit transition.
        Box(Modifier.fillMaxSize())
        return
    }
    if (document == null) {
        // After process death the list can arrive a moment after we do. Only leave if it stays gone.
        LaunchedEffect(Unit) {
            delay(1500)
            onBack()
        }
        Box(Modifier.fillMaxSize().statusBarsPadding(), contentAlignment = Alignment.Center) {
            CircularProgressIndicator(Modifier.size(28.dp), color = MaterialTheme.colorScheme.onBackground, strokeWidth = 2.dp)
        }
        return
    }
    val hiddenPages = controller.hiddenPages
    val pages = remember(document.pages, hiddenPages) { document.pages.filterNot { it.id in hiddenPages } }
    if (pages.isEmpty()) {
        Box(Modifier.fillMaxSize())
        return
    }
    ReviewContent(route, app, document, pages, onBack, onCrop, onRetake, onAddFromCamera, onNewScan)
}

@Composable
private fun ReviewContent(
    route: Route.Review,
    app: WaraqaApp,
    document: Document,
    pages: List<Page>,
    onBack: () -> Unit,
    onCrop: (String) -> Unit,
    onRetake: (String) -> Unit,
    onAddFromCamera: () -> Unit,
    onNewScan: () -> Unit,
) {
    val context = LocalContext.current
    val controller = app.controller
    val repository = app.repository
    val settings by app.settings.state.collectAsStateWithLifecycle()
    val scope = rememberCoroutineScope()

    val startIndex = remember { pages.indexOfFirst { it.id == route.startPageId }.coerceAtLeast(0) }
    val pagerState = rememberPagerState(initialPage = startIndex) { pages.size }
    val current = pages.getOrElse(pagerState.currentPage.coerceAtMost(pages.lastIndex)) { pages.first() }

    var filtersOpen by rememberSaveable { mutableStateOf(false) }
    var exportOpen by rememberSaveable { mutableStateOf(false) }
    var addOpen by rememberSaveable { mutableStateOf(false) }
    var ocrOpen by rememberSaveable { mutableStateOf(false) }
    // Sharing is only "done" for the version that was shared: any later edit brings Share PDF back.
    var sharedVersion by rememberSaveable { mutableStateOf<Long?>(null) }
    val shared = sharedVersion == document.updatedAtMillis
    var exporting by remember { mutableStateOf(false) }
    var chosenQuality by rememberSaveable { mutableStateOf<PdfQuality?>(null) }
    val quality = chosenQuality ?: settings?.defaultQuality ?: PdfQuality.BALANCED
    var preview by remember { mutableStateOf<FilterPreview?>(null) }

    // Newly added pages are what the user wants to check next. This counts the document's pages, not
    // the visible ones, because undoing a delete brings a page back without adding anything.
    val storedCount = document.pages.size
    var lastCount by rememberSaveable { mutableIntStateOf(storedCount) }
    LaunchedEffect(storedCount) {
        if (storedCount > lastCount) pagerState.animateScrollToPage(pages.lastIndex)
        lastCount = storedCount
    }

    BackHandler(enabled = filtersOpen) { filtersOpen = false }

    // Undoing a delete should bring back what was on screen, not leave a neighbour there.
    var restoredPageId by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(restoredPageId, pages) {
        val index = pages.indexOfFirst { it.id == restoredPageId }
        if (index >= 0) {
            pagerState.scrollToPage(index)
            restoredPageId = null
        }
    }

    val pickPages = rememberLauncherForActivityResult(ActivityResultContracts.PickMultipleVisualMedia()) { uris: List<Uri> ->
        controller.importImages(uris, documentId = document.id) { }
    }

    val saveAs = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/pdf")) { target: Uri? ->
        if (target != null) {
            controller.launchGuarded(R.string.error_export, retryable = true) {
                repository.writePdf(document.id, target, quality)
                controller.message(R.string.saved_file)
            }
        }
    }

    fun share() {
        if (exporting) return
        controller.launchGuarded(R.string.error_export, retryable = true, onSettled = { exporting = false }) {
            // In the block, so that Try again shows progress and blocks a second export as well.
            exporting = true
            val uri = repository.exportPdfForSharing(document.id, quality)
            if (context.sharePdfs(listOf(uri), controller.string(R.string.chooser_title))) {
                sharedVersion = document.updatedAtMillis
            } else {
                controller.message(R.string.error_no_share_target)
            }
        }
    }

    val topBar: @Composable (Modifier) -> Unit = { modifier ->
        ReviewTopBar(
            document = document,
            pageNumber = pagerState.currentPage + 1,
            pageTotal = pages.size,
            onBack = onBack,
            onRename = { controller.rename(document, it) },
            onShowText = { ocrOpen = true },
            modifier = modifier,
        )
    }
    val pager: @Composable (Modifier) -> Unit = { modifier ->
        PagePager(
            state = pagerState,
            document = document,
            pages = pages,
            repository = repository,
            preview = preview,
            onPreviewConsumed = { pageId, filter ->
                if (preview?.pageId == pageId && preview?.filter == filter) preview = null
            },
            modifier = modifier,
        )
    }
    val tools: @Composable () -> Unit = {
        ThumbnailStrip(
            document = document,
            pages = pages,
            currentPageId = current.id,
            repository = repository,
            onSelect = { index -> scope.launch { pagerState.animateScrollToPage(index) } },
            onMove = { from, to ->
                // The strip counts visible pages. The stored order also holds pages awaiting undo.
                val storedFrom = document.pages.indexOfFirst { it.id == pages.getOrNull(from)?.id }
                val storedTo = document.pages.indexOfFirst { it.id == pages.getOrNull(to)?.id }
                if (storedFrom >= 0 && storedTo >= 0) controller.movePage(document.id, storedFrom, storedTo)
            },
            modifier = Modifier.padding(vertical = Space.sm),
        )
        AnimatedContent(
            targetState = filtersOpen,
            transitionSpec = { fadeIn() togetherWith fadeOut() },
            label = "review-tools",
        ) { showFilters ->
            if (showFilters) {
                FilterPanel(
                    page = current,
                    originalFile = { repository.originalFile(document.id, current.id) },
                    applyAllEnabled = pages.size > 1,
                    onPick = { filter, image ->
                        // The same filter again changes nothing, so no render would ever replace a preview.
                        if (filter != current.edit.filter) {
                            preview = image?.let { FilterPreview(current.id, filter, it) }
                            controller.editPage(document.id, current.id) { it.copy(filter = filter) }
                        }
                    },
                    onApplyAll = {
                        val filter = current.edit.filter
                        controller.editAllPages(document.id, { it.copy(filter = filter) }) {
                            controller.message(R.string.filter_applied_all)
                        }
                    },
                    onClose = { filtersOpen = false },
                )
            } else {
                ToolRow(
                    onCrop = { onCrop(current.id) },
                    onRotate = { controller.editPage(document.id, current.id) { it.copy(rotation = it.rotation.next()) } },
                    onFilter = { filtersOpen = true },
                    onRetake = { onRetake(current.id) },
                    onDelete = {
                        if (pages.size == 1) {
                            controller.deleteDocuments(setOf(document.id))
                            onBack()
                        } else {
                            val pageId = current.id
                            controller.deletePage(document.id, pageId) { restoredPageId = pageId }
                        }
                    },
                    onAdd = { addOpen = true },
                )
            }
        }
        ExportBar(
            shared = shared,
            exporting = exporting,
            onShare = ::share,
            onOptions = { exportOpen = true },
            onNewScan = onNewScan,
        )
    }

    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .background(WaraqaTheme.extras.desk)
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal)),
    ) {
        if (maxWidth > maxHeight) {
            // Landscape: the page gets the height, and the tools move to a side panel.
            Row(Modifier.fillMaxSize()) {
                Column(Modifier.weight(1f).fillMaxHeight()) {
                    topBar(Modifier.statusBarsPadding())
                    pager(Modifier.weight(1f).fillMaxWidth())
                }
                Column(
                    Modifier
                        .width(360.dp)
                        .fillMaxHeight()
                        .background(MaterialTheme.colorScheme.background)
                        .statusBarsPadding()
                        .navigationBarsPadding()
                        .verticalScroll(rememberScrollState()),
                ) { tools() }
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                topBar(Modifier.statusBarsPadding())
                pager(Modifier.weight(1f).fillMaxWidth())
                Column(
                    Modifier
                        .fillMaxWidth()
                        .background(MaterialTheme.colorScheme.background)
                        .navigationBarsPadding(),
                ) {
                    HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
                    tools()
                }
            }
        }
    }

    if (exportOpen) {
        ExportSheet(
            estimate = { option -> runCatching { repository.estimatePdfBytes(document.id, option) }.getOrNull() },
            selected = quality,
            onSelect = { chosenQuality = it },
            onSaveDownloads = {
                exportOpen = false
                controller.launchGuarded(R.string.error_export, retryable = true) {
                    val uri = repository.savePdfToDownloads(document.id, quality)
                    controller.snackbar.currentSnackbarData?.dismiss()
                    val opened = controller.snackbar.showSnackbar(
                        message = controller.string(R.string.saved_downloads),
                        actionLabel = controller.string(R.string.action_open),
                        duration = SnackbarDuration.Long,
                    )
                    if (opened == SnackbarResult.ActionPerformed && !context.openPdf(uri)) {
                        controller.message(R.string.error_no_pdf_viewer)
                    }
                }
            },
            onSaveAs = {
                exportOpen = false
                saveAs.launch("${document.title}.pdf")
            },
            onDismiss = { exportOpen = false },
        )
    }
    if (addOpen) {
        AddPagesSheet(
            onCamera = {
                addOpen = false
                onAddFromCamera()
            },
            onGallery = {
                addOpen = false
                pickPages.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly))
            },
            onDismiss = { addOpen = false },
        )
    }
    if (ocrOpen) {
        OcrSheet(app, document.id, current.id, onDismiss = { ocrOpen = false })
    }
}

@Composable
private fun ToolRow(
    onCrop: () -> Unit,
    onRotate: () -> Unit,
    onFilter: () -> Unit,
    onRetake: () -> Unit,
    onDelete: () -> Unit,
    onAdd: () -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = Space.xs),
        horizontalArrangement = Arrangement.SpaceEvenly,
    ) {
        val tile = Modifier.weight(1f)
        ActionTile(WaraqaIcons.Crop, stringResource(R.string.tool_crop), onCrop, tile)
        ActionTile(WaraqaIcons.Rotate, stringResource(R.string.tool_rotate), onRotate, tile)
        ActionTile(WaraqaIcons.Filter, stringResource(R.string.tool_filter), onFilter, tile)
        ActionTile(WaraqaIcons.Retake, stringResource(R.string.tool_retake), onRetake, tile)
        ActionTile(WaraqaIcons.Delete, stringResource(R.string.tool_delete), onDelete, tile)
        ActionTile(WaraqaIcons.AddPage, stringResource(R.string.tool_add), onAdd, tile)
    }
}
