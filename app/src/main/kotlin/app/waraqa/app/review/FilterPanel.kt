package app.waraqa.app.review

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import app.waraqa.R
import app.waraqa.app.common.labelRes
import app.waraqa.core.Page
import app.waraqa.core.PageFilter
import app.waraqa.designsystem.ImageLoader
import app.waraqa.designsystem.PaperSheet
import app.waraqa.designsystem.Pill
import app.waraqa.designsystem.RoundIconButton
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaIcons
import app.waraqa.imaging.Imaging
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

private const val PREVIEW_LONG_SIDE = 384

/**
 * Renders [page]'s crop through each filter at low resolution, publishing each as it finishes so
 * the row fills in left to right and stays cancellable.
 */
private suspend fun renderPreviews(
    page: Page,
    original: File,
    onPreview: (PageFilter, ImageBitmap) -> Unit,
) {
    withContext(Dispatchers.Default) {
        val source = ImageLoader.decodeSampled(original, PREVIEW_LONG_SIDE, software = true) ?: return@withContext
        var cropped: Bitmap? = null
        try {
            cropped = Imaging.warp(source, page.edit.quad, page.edit.rotation)
            for (filter in PageFilter.entries) {
                coroutineContext.ensureActive()
                val filtered = Imaging.applyFilter(cropped, filter).asImageBitmap()
                withContext(Dispatchers.Main.immediate) { onPreview(filter, filtered) }
            }
        } finally {
            cropped?.recycle()
            source.recycle()
        }
    }
}

/**
 * Sits where the tools were, not in a modal, so the page stays in view while choosing. Tapping
 * applies at once: [onPick] gets the low-res preview to show until the full render is ready.
 */
@Composable
fun FilterPanel(
    page: Page,
    originalFile: () -> File,
    applyAllEnabled: Boolean,
    onPick: (PageFilter, ImageBitmap?) -> Unit,
    onApplyAll: () -> Unit,
    onClose: () -> Unit,
) {
    val previews = remember(page.id, page.edit.quad, page.edit.rotation) { mutableStateMapOf<PageFilter, ImageBitmap>() }
    LaunchedEffect(page.id, page.edit.quad, page.edit.rotation) {
        try {
            renderPreviews(page, originalFile()) { filter, image -> previews[filter] = image }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // The row keeps its blank sheets, and picking a filter still works through the full render.
        }
    }

    Column(Modifier.fillMaxWidth().padding(horizontal = Space.sm)) {
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceEvenly,
        ) {
            PageFilter.entries.forEach { filter ->
                FilterTile(
                    label = stringResource(filter.labelRes()),
                    image = previews[filter],
                    selected = page.edit.filter == filter,
                    onClick = { onPick(filter, previews[filter]) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                // With the column's own padding, this lines up with the Share button's edge.
                .padding(start = Space.sm, top = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (applyAllEnabled) {
                Pill(
                    text = stringResource(R.string.filter_apply_all),
                    selected = false,
                    onClick = onApplyAll,
                    icon = WaraqaIcons.Check,
                    role = Role.Button,
                )
            }
            Box(Modifier.weight(1f))
            RoundIconButton(WaraqaIcons.Close, stringResource(R.string.filter_close), onClose)
        }
    }
}

@Composable
private fun FilterTile(
    label: String,
    image: ImageBitmap?,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    Column(
        modifier
            .clickable(onClick = onClick)
            .semantics(mergeDescendants = true) {
                this.selected = selected
                role = Role.RadioButton
            }
            .padding(vertical = Space.xs),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Box(
            Modifier
                .size(width = 50.dp, height = 66.dp)
                .then(if (selected) Modifier.border(2.dp, colors.onBackground) else Modifier)
                .padding(3.dp),
        ) {
            PaperSheet(Modifier.fillMaxSize()) {
                if (image != null) {
                    Image(image, null, Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
                } else {
                    CircularProgressIndicator(
                        Modifier.align(Alignment.Center).size(14.dp),
                        color = Color(0x66000000),
                        strokeWidth = 1.5.dp,
                    )
                }
            }
        }
        Text(
            label,
            style = MaterialTheme.typography.labelSmall,
            color = if (selected) colors.onBackground else colors.onSurfaceVariant,
            maxLines = 1,
            modifier = Modifier.padding(top = Space.xs),
        )
    }
}
