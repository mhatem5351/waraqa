package app.waraqa.app.review

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import android.text.format.Formatter
import androidx.annotation.DrawableRes
import app.waraqa.R
import app.waraqa.app.common.labelRes
import app.waraqa.data.PdfQuality
import app.waraqa.designsystem.Pill
import app.waraqa.designsystem.RoundIconButton
import app.waraqa.designsystem.SealPillButton
import app.waraqa.designsystem.SealSplitEnd
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaIcon
import app.waraqa.designsystem.WaraqaIcons
import app.waraqa.designsystem.WaraqaSheet

/** One-tap Share PDF with its options adjacent. After sharing, the same spot offers a new scan. */
@Composable
fun ExportBar(
    shared: Boolean,
    exporting: Boolean,
    onShare: () -> Unit,
    onOptions: () -> Unit,
    onNewScan: () -> Unit,
) {
    AnimatedContent(
        targetState = shared,
        transitionSpec = { fadeIn() togetherWith fadeOut() },
        label = "export-bar",
        modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm),
    ) { afterShare ->
        if (afterShare) {
            Column {
                Text(
                    stringResource(R.string.post_share_title),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = Space.xs),
                )
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(Space.sm),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    SealPillButton(
                        text = stringResource(R.string.new_scan),
                        onClick = onNewScan,
                        icon = WaraqaIcons.Scan,
                        modifier = Modifier.weight(1f),
                    )
                    RoundIconButton(WaraqaIcons.Share, stringResource(R.string.share_again), onShare, outlined = true)
                    RoundIconButton(WaraqaIcons.ChevronDown, stringResource(R.string.export_options), onOptions, outlined = true)
                }
            }
        } else {
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                val corner = 14.dp
                val tight = 4.dp
                SealPillButton(
                    text = stringResource(if (exporting) R.string.share_preparing else R.string.share_pdf),
                    onClick = onShare,
                    icon = WaraqaIcons.Share,
                    loading = exporting,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(topStart = corner, bottomStart = corner, topEnd = tight, bottomEnd = tight),
                )
                SealSplitEnd(
                    icon = WaraqaIcons.ChevronDown,
                    contentDescription = stringResource(R.string.export_options),
                    onClick = onOptions,
                    shape = RoundedCornerShape(topStart = tight, bottomStart = tight, topEnd = corner, bottomEnd = corner),
                )
            }
        }
    }
}

@Composable
fun ExportSheet(
    estimate: suspend (PdfQuality) -> Long?,
    selected: PdfQuality,
    onSelect: (PdfQuality) -> Unit,
    onSaveDownloads: () -> Unit,
    onSaveAs: () -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    WaraqaSheet(onDismiss = onDismiss, title = stringResource(R.string.export_title)) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Text(
                stringResource(R.string.export_quality),
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(bottom = Space.sm)
                    .semantics { heading() },
            )
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.sm)) {
                PdfQuality.entries.forEach { quality ->
                    val bytes by produceState<Long?>(null, quality) { value = estimate(quality) }
                    Pill(
                        text = stringResource(quality.labelRes()),
                        secondaryText = bytes?.let { stringResource(R.string.size_estimate, Formatter.formatShortFileSize(context, it)) } ?: " ",
                        selected = selected == quality,
                        onClick = { onSelect(quality) },
                        modifier = Modifier.weight(1f),
                    )
                }
            }
            Spacer(Modifier.height(Space.md))
            SheetRow(WaraqaIcons.Download, stringResource(R.string.save_downloads), onSaveDownloads)
            SheetRow(WaraqaIcons.SaveAs, stringResource(R.string.save_as), onSaveAs)
        }
    }
}

@Composable
fun AddPagesSheet(onCamera: () -> Unit, onGallery: () -> Unit, onDismiss: () -> Unit) {
    WaraqaSheet(onDismiss = onDismiss, title = stringResource(R.string.add_title)) {
        SheetRow(WaraqaIcons.Camera, stringResource(R.string.add_camera), onCamera)
        SheetRow(WaraqaIcons.Gallery, stringResource(R.string.add_gallery), onGallery)
    }
}

@Composable
private fun SheetRow(@DrawableRes icon: Int, label: String, onClick: () -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button, onClick = onClick)
            .padding(vertical = Space.md),
        horizontalArrangement = Arrangement.spacedBy(Space.lg),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        WaraqaIcon(icon, null)
        Text(label, style = MaterialTheme.typography.bodyLarge)
    }
}
