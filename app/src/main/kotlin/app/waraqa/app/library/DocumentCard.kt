package app.waraqa.app.library

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.selected as selectedSemantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import app.waraqa.R
import app.waraqa.app.common.PageThumbnail
import app.waraqa.app.common.outputAspect
import app.waraqa.app.common.rememberRelativeDate
import app.waraqa.app.documentBounds
import app.waraqa.core.Document
import app.waraqa.data.DocumentRepository
import app.waraqa.designsystem.PaperStack
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaIcon
import app.waraqa.designsystem.WaraqaIcons
import app.waraqa.designsystem.springPress

/** No card container: the pile of paper is the card, with a caption beneath it. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun DocumentCard(
    document: Document,
    repository: DocumentRepository,
    selected: Boolean,
    onClick: () -> Unit,
    onLongClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val haptics = LocalHapticFeedback.current
    val interaction = remember { MutableInteractionSource() }
    val pageCount = document.pages.size
    val pagesText = pluralStringResource(R.plurals.page_count, pageCount, pageCount)
    val dateText = rememberRelativeDate(document.updatedAtMillis)
    val description = stringResource(R.string.card_description, document.title, pagesText, dateText)
    val selectedText = stringResource(R.string.card_selected)
    val settle by animateFloatAsState(
        targetValue = if (selected) 0.92f else 1f,
        animationSpec = spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow),
        label = "card-select",
    )
    val aspect = document.pages.firstOrNull()?.outputAspect()?.coerceIn(0.6f, 1.25f) ?: 0.75f

    Column(
        modifier
            .fillMaxWidth()
            .springPress(interaction, pressedScale = 0.97f)
            .combinedClickable(
                interactionSource = interaction,
                indication = null,
                onClick = onClick,
                onLongClick = {
                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                    onLongClick()
                },
            )
            .clearAndSetSemantics {
                contentDescription = if (selected) "$description, $selectedText" else description
                selectedSemantics = selected
                role = Role.Button
            },
    ) {
        Box {
            PaperStack(
                pageCount = pageCount.coerceAtLeast(1),
                aspectRatio = aspect,
                seed = document.id.hashCode(),
                modifier = Modifier.graphicsLayer {
                    scaleX = settle
                    scaleY = settle
                },
                topSheetModifier = Modifier.documentBounds(document.id),
            ) { index ->
                document.pages.getOrNull(index)?.let { page ->
                    PageThumbnail(repository, document.id, page, document.updatedAtMillis)
                }
            }
            if (selected) {
                // Ink rather than vermilion: selection is a state, not the next thing to do.
                Box(
                    Modifier
                        .align(Alignment.TopEnd)
                        .padding(Space.xs)
                        .size(28.dp)
                        .background(colors.onBackground, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    WaraqaIcon(WaraqaIcons.Check, null, size = 18.dp, tint = colors.background)
                }
            }
        }
        Text(
            document.title,
            style = MaterialTheme.typography.titleMedium.copy(textDirection = TextDirection.Content),
            color = colors.onBackground,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = Space.xs, end = Space.xs, top = Space.xs),
        )
        Text(
            pagesText + stringResource(R.string.dateline_separator) + dateText,
            style = MaterialTheme.typography.labelSmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(start = Space.xs, end = Space.xs, top = 2.dp),
        )
    }
}
