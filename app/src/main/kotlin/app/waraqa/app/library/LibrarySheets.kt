package app.waraqa.app.library

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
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
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import app.waraqa.R
import app.waraqa.app.ImportProgress
import app.waraqa.designsystem.QuietButton
import app.waraqa.designsystem.SealPillButton
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaSheet

@Composable
fun RenameSheet(
    initialTitle: String,
    onConfirm: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    var title by rememberSaveable { mutableStateOf(initialTitle) }
    val focus = remember { FocusRequester() }
    val colors = MaterialTheme.colorScheme
    WaraqaSheet(onDismiss = onDismiss, title = stringResource(R.string.rename_title)) {
        // Inside the sheet: its content is a separate composition, and the field must exist first.
        LaunchedEffect(Unit) { focus.requestFocus() }
        BasicTextField(
            value = title,
            onValueChange = { title = it },
            singleLine = true,
            textStyle = MaterialTheme.typography.titleLarge.copy(
                color = colors.onSurface,
                textDirection = TextDirection.Content,
            ),
            cursorBrush = SolidColor(colors.onSurface),
            keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onConfirm(title) }),
            modifier = Modifier
                .fillMaxWidth()
                .focusRequester(focus)
                .padding(vertical = Space.sm),
        )
        HorizontalDivider(color = colors.onSurface)
        Spacer(Modifier.height(Space.lg))
        Row(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Space.sm, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            QuietButton(stringResource(R.string.action_cancel), onDismiss, Modifier.height(Space.touch))
            SealPillButton(stringResource(R.string.action_save), { onConfirm(title) }, enabled = title.isNotBlank())
        }
    }
}

@Composable
fun ImportBanner(progress: ImportProgress, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier
            .background(colors.onBackground, MaterialTheme.shapes.small)
            .padding(horizontal = Space.md, vertical = Space.sm),
    ) {
        Row(horizontalArrangement = Arrangement.spacedBy(Space.sm), verticalAlignment = Alignment.CenterVertically) {
            CircularProgressIndicator(Modifier.size(14.dp), color = colors.background, strokeWidth = 1.5.dp)
            Text(
                stringResource(R.string.importing, progress.done, progress.total),
                style = MaterialTheme.typography.labelMedium,
                color = colors.background,
            )
        }
    }
}
