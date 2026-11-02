package app.waraqa.designsystem

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** A 48 dp icon-only button. [contentDescription] is required: nothing else names it. */
@Composable
fun RoundIconButton(
    @DrawableRes icon: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    outlined: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val edge = MaterialTheme.colorScheme.outlineVariant
    Box(
        modifier = modifier
            .size(Space.touch)
            .springPress(interaction, pressedScale = 0.88f)
            .clip(CircleShape)
            .then(if (outlined) Modifier.border(1.dp, edge, CircleShape) else Modifier)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = onClick,
            )
            .alpha(if (enabled) 1f else 0.38f),
        contentAlignment = Alignment.Center,
    ) {
        WaraqaIcon(icon, contentDescription)
    }
}

/** Icon over label: the main tool control. Labels stay readable where an icon alone would be a guess. */
@Composable
fun ActionTile(
    @DrawableRes icon: Int,
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    selected: Boolean = false,
) {
    val interaction = remember { MutableInteractionSource() }
    val tint = LocalContentColor.current
    Column(
        modifier = modifier
            .defaultMinSize(minWidth = 56.dp, minHeight = 60.dp)
            .springPress(interaction)
            .clip(MaterialTheme.shapes.medium)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .then(if (selected) Modifier.background(MaterialTheme.colorScheme.surfaceVariant) else Modifier)
            .padding(horizontal = Space.xs, vertical = 6.dp)
            .alpha(if (enabled) 1f else 0.38f),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(3.dp, Alignment.CenterVertically),
    ) {
        WaraqaIcon(icon, null, tint = tint)
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = tint,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
        )
    }
}

/**
 * The filled vermilion action. There should be at most one on a screen: the colour means
 * "this is the next thing to do".
 */
@Composable
fun SealPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    loading: Boolean = false,
    enabled: Boolean = true,
    shape: Shape = RoundedCornerShape(14.dp),
) {
    val interaction = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = 56.dp)
            .springPress(interaction, pressedScale = 0.97f)
            .clip(shape)
            .background(if (enabled) colors.primary else colors.surfaceVariant)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = colors.onPrimary),
                enabled = enabled && !loading,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = Space.xl),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CompositionLocalProvider(LocalContentColor provides if (enabled) colors.onPrimary else colors.onSurfaceVariant) {
            if (loading) {
                CircularProgressIndicator(Modifier.size(22.dp), color = LocalContentColor.current, strokeWidth = 2.dp)
            } else if (icon != null) {
                WaraqaIcon(icon, null)
            }
            if (icon != null || loading) Box(Modifier.size(Space.sm + 2.dp))
            Text(text, style = MaterialTheme.typography.labelLarge.copy(fontSize = 15.sp), maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** The narrow half of a split primary button, sharing the vermilion and opening related options. */
@Composable
fun SealSplitEnd(
    @DrawableRes icon: Int,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(14.dp),
) {
    val interaction = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .size(width = 56.dp, height = 56.dp)
            .springPress(interaction, pressedScale = 0.92f)
            .clip(shape)
            .background(colors.primary)
            .clickable(
                interactionSource = interaction,
                indication = ripple(color = colors.onPrimary),
                role = Role.Button,
                onClickLabel = contentDescription,
                onClick = onClick,
            )
            .semantics { this.contentDescription = contentDescription },
        contentAlignment = Alignment.Center,
    ) {
        WaraqaIcon(icon, null, tint = colors.onPrimary)
    }
}

/** A hairline-bordered choice. Selected fills with ink, not vermilion, which stays for the primary action. */
@Composable
fun Pill(
    text: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    secondaryText: String? = null,
    role: Role = Role.RadioButton,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val shape = MaterialTheme.shapes.small
    val content = if (selected) colors.background else colors.onBackground
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = Space.touch)
            .springPress(interaction, pressedScale = 0.96f)
            .clip(shape)
            .then(
                if (selected) Modifier.background(colors.onBackground)
                else Modifier.border(BorderStroke(1.dp, colors.outlineVariant), shape),
            )
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                role = role,
                onClick = onClick,
            )
            .then(if (role == Role.RadioButton) Modifier.semantics { this.selected = selected } else Modifier)
            .padding(horizontal = Space.md, vertical = Space.xs + 2.dp),
        horizontalArrangement = Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) {
            WaraqaIcon(icon, null, size = 18.dp, tint = content)
            Box(Modifier.size(6.dp))
        }
        Column(horizontalAlignment = Alignment.CenterHorizontally) {
            Text(text, style = MaterialTheme.typography.labelLarge, color = content, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (secondaryText != null) {
                Text(
                    secondaryText,
                    style = MaterialTheme.typography.labelSmall,
                    color = if (selected) content.copy(alpha = 0.75f) else colors.onSurfaceVariant,
                    maxLines = 1,
                )
            }
        }
    }
}

/** A low-emphasis text action with an optional icon. */
@Composable
fun QuietButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    @DrawableRes icon: Int? = null,
    color: Color = LocalContentColor.current,
) {
    val interaction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier
            .defaultMinSize(minHeight = Space.touch)
            .springPress(interaction, pressedScale = 0.96f)
            .clip(MaterialTheme.shapes.small)
            .clickable(
                interactionSource = interaction,
                indication = ripple(bounded = true),
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = Space.md),
        horizontalArrangement = Arrangement.spacedBy(Space.sm),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (icon != null) WaraqaIcon(icon, null, size = 20.dp, tint = color)
        Text(text, style = MaterialTheme.typography.labelLarge, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}
