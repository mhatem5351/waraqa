package app.waraqa.app.review

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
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
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import app.waraqa.R
import app.waraqa.core.Document
import app.waraqa.designsystem.ActionTile
import app.waraqa.designsystem.RoundIconButton
import app.waraqa.designsystem.Space
import app.waraqa.designsystem.WaraqaIcon
import app.waraqa.designsystem.WaraqaIcons

@Composable
fun ReviewTopBar(
    document: Document,
    pageNumber: Int,
    pageTotal: Int,
    onBack: () -> Unit,
    onRename: (String) -> Unit,
    onShowText: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val colors = MaterialTheme.colorScheme
    val focusManager = LocalFocusManager.current
    var editing by remember { mutableStateOf(false) }
    var text by rememberSaveable(document.id) { mutableStateOf(document.title) }
    // Picks up renames from Undo, but never overwrites what's being typed.
    LaunchedEffect(document.title) { if (!editing) text = document.title }
    val titleDescription = stringResource(R.string.review_title_description)

    Row(
        modifier
            .fillMaxWidth()
            .padding(horizontal = Space.xs, vertical = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RoundIconButton(WaraqaIcons.Back, stringResource(R.string.action_back), onBack)
        Column(Modifier.weight(1f).padding(horizontal = Space.xs)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                BasicTextField(
                    value = text,
                    onValueChange = { text = it },
                    singleLine = true,
                    textStyle = MaterialTheme.typography.titleLarge.copy(
                        color = colors.onBackground,
                        textDirection = TextDirection.Content,
                    ),
                    cursorBrush = SolidColor(colors.onBackground),
                    keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences, imeAction = ImeAction.Done),
                    keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                    modifier = Modifier
                        // Sized to the text, so the pencil sits right after the title, not at the far end.
                        .weight(1f, fill = false)
                        .width(IntrinsicSize.Min)
                        .semantics { contentDescription = titleDescription }
                        .onFocusChanged { focus ->
                            if (editing && !focus.isFocused) {
                                if (text.isBlank()) text = document.title else onRename(text)
                            }
                            editing = focus.isFocused
                        },
                )
                if (!editing) {
                    WaraqaIcon(
                        WaraqaIcons.Pencil,
                        null,
                        size = 14.dp,
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.padding(start = Space.xs),
                    )
                }
            }
            if (editing) {
                HorizontalDivider(color = colors.onBackground)
            }
            Text(
                stringResource(R.string.review_page_of, pageNumber, pageTotal),
                style = MaterialTheme.typography.labelSmall,
                color = colors.onSurfaceVariant,
            )
        }
        ActionTile(
            WaraqaIcons.Text,
            stringResource(R.string.tool_text),
            onShowText,
            Modifier.width(60.dp),
        )
    }
}
