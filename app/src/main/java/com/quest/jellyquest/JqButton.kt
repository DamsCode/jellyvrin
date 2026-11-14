package com.quest.jellyquest

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsHoveredAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Background and label colours of a [JqButton] in a given state. */
data class JqButtonColors(val background: Color, val label: Color)

/**
 * Colours for every state of a button. Kept apart from the composable so the one
 * rule that matters can be tested: the label never ends up the colour of its background.
 */
fun jqButtonColors(
    primary: Boolean,
    enabled: Boolean,
    hovered: Boolean,
    pressed: Boolean,
    danger: Boolean = false,
): JqButtonColors =
    when {
        !enabled -> JqButtonColors(Color(0xFF181C3A), Neon.TextDim.copy(alpha = 0.55f))
        primary -> JqButtonColors(
            background = when {
                pressed -> Neon.Magenta
                hovered -> Color(0xFF8AF0FF)
                else -> Neon.Cyan
            },
            label = Neon.Ink,
        )
        danger -> JqButtonColors(
            background = when {
                pressed -> Color(0xFF5A1830)
                hovered -> Color(0xFF3A1528)
                else -> Color(0xFF1B1230)
            },
            label = Neon.Bad,
        )
        else -> JqButtonColors(
            background = when {
                pressed -> Color(0xFF244A78)
                hovered -> Color(0xFF1B2A55)
                else -> Color(0xFF151A3C)
            },
            label = Neon.Text,
        )
    }

/**
 * The app's button: a pill in the menus' neon palette. The Spatial UI kit's buttons lose
 * their label under the pointer with this app's colours, so every state is drawn here.
 */
@Composable
fun JqButton(
    label: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    danger: Boolean = false,
    expanded: Boolean = false,
    enabled: Boolean = true,
) {
    val interaction = remember { MutableInteractionSource() }
    val hovered by interaction.collectIsHoveredAsState()
    val pressed by interaction.collectIsPressedAsState()
    val colors = jqButtonColors(primary, enabled, hovered, pressed, danger)
    val outline = when {
        !enabled -> Color.Transparent
        primary -> Color.Transparent
        danger -> Neon.Bad.copy(alpha = 0.6f)
        else -> Neon.Cyan.copy(alpha = if (hovered || pressed) 0.8f else 0.4f)
    }

    Box(
        modifier = modifier
            .then(if (expanded) Modifier.fillMaxWidth() else Modifier)
            .clip(CircleShape)
            .background(colors.background)
            .border(1.dp, outline, CircleShape)
            .clickable(
                interactionSource = interaction,
                indication = null,
                enabled = enabled,
                onClick = onClick,
            )
            .padding(horizontal = 22.dp, vertical = 12.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(color = colors.label, fontSize = 16.sp, fontWeight = FontWeight.SemiBold),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
