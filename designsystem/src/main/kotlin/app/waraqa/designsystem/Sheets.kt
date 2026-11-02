package app.waraqa.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** The app's bottom sheet: a raised sheet of paper with a short ink rule as its grip. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WaraqaSheet(
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    title: String? = null,
    skipPartiallyExpanded: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = modifier,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = skipPartiallyExpanded),
        shape = RoundedCornerShape(topStart = 18.dp, topEnd = 18.dp),
        containerColor = colors.surfaceContainer,
        contentColor = colors.onSurface,
        scrimColor = colors.scrim.copy(alpha = 0.42f),
        tonalElevation = 0.dp,
        dragHandle = {
            Box(
                Modifier
                    .padding(top = Space.md, bottom = Space.sm)
                    .size(width = 28.dp, height = 2.dp)
                    .background(colors.onSurface.copy(alpha = 0.55f)),
            )
        },
    ) {
        Column(
            Modifier
                .fillMaxWidth()
                .padding(horizontal = Space.edge)
                .windowInsetsPadding(WindowInsets.navigationBars)
                .padding(bottom = Space.lg),
        ) {
            if (title != null) {
                Text(
                    title,
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(top = Space.xs, bottom = Space.lg),
                )
            }
            content()
        }
    }
}

/** Snackbars read as a strip of ink laid over the paper, with the action underlined rather than coloured. */
@Composable
fun WaraqaSnackbarHost(state: SnackbarHostState, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    SnackbarHost(state, modifier) { data ->
        Snackbar(
            modifier = Modifier.padding(horizontal = Space.lg, vertical = Space.sm),
            shape = MaterialTheme.shapes.small,
            containerColor = colors.onBackground,
            contentColor = colors.background,
            action = data.visuals.actionLabel?.let { label ->
                {
                    QuietButton(
                        text = label,
                        onClick = data::performAction,
                        color = colors.background,
                    )
                }
            },
        ) {
            Text(data.visuals.message, style = MaterialTheme.typography.bodyMedium)
        }
    }
}
