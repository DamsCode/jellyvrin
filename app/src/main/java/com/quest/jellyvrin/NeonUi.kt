package com.quest.jellyvrin

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * The look of the app's own menus: a night-city palette (deep indigo glass, cyan and
 * magenta neon), thin glowing outlines, generous rounding and quiet small-caps labels.
 */
/** How much the menus and the player are darkened (0 = not at all): they are bright against a dark room. */
object MenuDim {
    var alpha by mutableFloatStateOf(0f)
}

object Neon {
    val Ink = Color(0xFF070914)
    val PanelFill = Color(0xF50A0C1C)
    val Card = Color(0xFF10132B)
    val CardRaised = Color(0xFF15193A)
    val CardLine = Color(0xFF272D58)
    val Cyan = Color(0xFF29E3FF)
    val Magenta = Color(0xFFFF2D95)
    val Violet = Color(0xFF8E5BFF)
    val Text = Color(0xFFEAF0FF)
    val TextDim = Color(0xFF8E98C4)
    val Good = Color(0xFF3DF2A5)
    val Bad = Color(0xFFFF4B6B)

    /** Page title: large, letter-spaced capitals. */
    val Title = TextStyle(color = Text, fontSize = 26.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 4.sp)

    /** Section label on a card: small, spaced capitals in neon. */
    val Label = TextStyle(color = Cyan, fontSize = 13.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 2.6.sp)
    val Body = TextStyle(color = Text, fontSize = 16.sp, fontWeight = FontWeight.Medium)
    val Hint = TextStyle(color = TextDim, fontSize = 13.sp)
    val CardTitle = TextStyle(color = Text, fontSize = 19.sp, fontWeight = FontWeight.SemiBold)
}

/**
 * A soft neon outline following the panel's rounded corners: a few wide, faint strokes
 * under a thin bright one, drawn inside the edge so that it survives the panel's own clipping.
 */
fun Modifier.neonBorder(radius: Dp, from: Color = Neon.Cyan, to: Color = Neon.Magenta): Modifier =
    drawWithContent {
        drawContent()
        val r = radius.toPx()
        val brush = Brush.linearGradient(
            colors = listOf(from, to),
            start = Offset.Zero,
            end = Offset(size.width, size.height),
        )
        for ((width, alpha) in listOf(14f to 0.06f, 8f to 0.10f, 4f to 0.20f)) {
            inset(width / 2f) {
                drawRoundRect(brush, cornerRadius = CornerRadius(r - width / 2f), style = Stroke(width), alpha = alpha)
            }
        }
        inset(1.5f) {
            drawRoundRect(brush, cornerRadius = CornerRadius(r - 1.5f), style = Stroke(3f), alpha = 0.95f)
        }
    }

/**
 * The panel everything sits on. [backdrop] is drawn behind the content (an image, say) and
 * [overlay] over it (a menu that covers the panel); both fill the panel.
 */
@Composable
fun NeonPanel(
    backdrop: (@Composable BoxScope.() -> Unit)? = null,
    overlay: (@Composable BoxScope.() -> Unit)? = null,
    onDragBy: ((dxFraction: Float, dyFraction: Float) -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(30.dp)
    Box(
        modifier = Modifier
            .fillMaxSize()
            .clip(shape)
            .background(Neon.PanelFill)
            .neonBorder(30.dp),
    ) {
        backdrop?.invoke(this)
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(28.dp),
            content = content,
        )
        overlay?.invoke(this)
        if (MenuDim.alpha > 0f) {
            Box(modifier = Modifier.fillMaxSize().background(Color.Black.copy(alpha = MenuDim.alpha)))
        }
        // In the top margin, so it takes nothing from the content
        onDragBy?.let { DragHandle(it, Modifier.align(Alignment.TopCenter)) }
    }
}

/** A titled block inside a panel. */
@Composable
fun SectionCard(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val shape = RoundedCornerShape(22.dp)
    Column(
        modifier = modifier
            .fillMaxWidth()
            .clip(shape)
            .background(Neon.Card)
            .border(1.dp, Neon.CardLine, shape)
            .padding(20.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Box(modifier = Modifier
                .size(8.dp)
                .background(Neon.Cyan, CircleShape))
            Spacer(modifier = Modifier.width(10.dp))
            Text(text = title.uppercase(), style = Neon.Label, modifier = Modifier.weight(1f))
            trailing?.invoke()
        }
        Spacer(modifier = Modifier.height(16.dp))
        content()
    }
}

/** Track and thumb colours between off (0) and on (1). */
fun switchTrackColor(progress: Float): Color = lerp(Color(0xFF1B2042), Neon.Cyan, progress)

@Composable
fun NeonSwitch(checked: Boolean) {
    val progress by animateFloatAsState(if (checked) 1f else 0f, tween(160), label = "switch")
    Box(
        modifier = Modifier
            .width(56.dp)
            .height(32.dp)
            .clip(CircleShape)
            .background(switchTrackColor(progress))
            .border(1.dp, lerp(Neon.CardLine, Neon.Cyan, progress), CircleShape),
    ) {
        Box(
            modifier = Modifier
                .padding(4.dp)
                .offset(x = 24.dp * progress)
                .size(24.dp)
                .background(lerp(Neon.TextDim, Color.White, progress), CircleShape),
        )
    }
}

/** A setting you turn on or off: its name, a line of explanation, and the switch. */
@Composable
fun NeonSwitchRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit, hint: String? = null) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .clickable { onChange(!checked) }
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(text = label, style = Neon.Body)
            if (hint != null) Text(text = hint, style = Neon.Hint)
        }
        Spacer(modifier = Modifier.width(14.dp))
        NeonSwitch(checked)
    }
}

/** One choice among a few, as a pill. */
@Composable
fun SegChip(label: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Box(
        modifier = modifier
            .clip(CircleShape)
            .background(if (selected) Neon.Cyan else Color.Transparent)
            .border(1.dp, if (selected) Neon.Cyan else Neon.CardLine, CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = TextStyle(
                color = if (selected) Neon.Ink else Neon.Text,
                fontSize = 15.sp,
                fontWeight = FontWeight.Medium,
            ),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

/** A room to sit in, with the places to choose from. */
@Composable
fun RoomCard(
    name: String,
    description: String,
    active: Boolean,
    seats: List<String>,
    activeSeat: Int,
    onPick: (seatIndex: Int) -> Unit,
) {
    val shape = RoundedCornerShape(18.dp)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (active) Color(0xFF12274A) else Color(0xFF0C0F25))
            .border(if (active) 2.dp else 1.dp, if (active) Neon.Cyan else Neon.CardLine, shape)
            .padding(18.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(modifier = Modifier.weight(1f)) {
                Text(text = name, style = Neon.CardTitle)
                Text(text = description, style = Neon.Hint)
            }
            if (active) {
                Text(
                    text = "IN THIS ROOM",
                    style = TextStyle(color = Neon.Cyan, fontSize = 11.sp, fontWeight = FontWeight.SemiBold, letterSpacing = 1.6.sp),
                )
            }
        }
        Spacer(modifier = Modifier.height(14.dp))
        Row(horizontalArrangement = androidx.compose.foundation.layout.Arrangement.spacedBy(8.dp)) {
            seats.forEachIndexed { index, label ->
                SegChip(
                    label = label,
                    selected = active && index == activeSeat,
                    onClick = { onPick(index) },
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

/** Play or pause drawn as a symbol. */
@Composable
fun PlayPauseIcon(playing: Boolean, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        if (playing) {
            val bar = size.width * 0.22f
            val top = size.height * 0.2f
            val bottom = size.height * 0.8f
            drawRoundRect(tint, Offset(size.width * 0.24f, top), androidx.compose.ui.geometry.Size(bar, bottom - top),
                CornerRadius(bar * 0.25f))
            drawRoundRect(tint, Offset(size.width * 0.54f, top), androidx.compose.ui.geometry.Size(bar, bottom - top),
                CornerRadius(bar * 0.25f))
        } else {
            val path = Path().apply {
                moveTo(size.width * 0.3f, size.height * 0.18f)
                lineTo(size.width * 0.3f, size.height * 0.82f)
                lineTo(size.width * 0.82f, size.height * 0.5f)
                close()
            }
            drawPath(path, tint)
        }
    }
}

/** The icon of a skip to the previous or the next video: a bar and a triangle pointing toward where it goes. */
@Composable
fun EpisodeSkipIcon(next: Boolean, tint: Color, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val bar = w * 0.14f
        val top = h * 0.2f
        val bottom = h * 0.8f
        val path = Path().apply {
            if (next) {
                moveTo(w * 0.18f, top)
                lineTo(w * 0.18f, bottom)
                lineTo(w * 0.70f, h * 0.5f)
            } else {
                moveTo(w * 0.82f, top)
                lineTo(w * 0.82f, bottom)
                lineTo(w * 0.30f, h * 0.5f)
            }
            close()
        }
        drawPath(path, tint)
        val barLeft = if (next) w * 0.76f else w * 0.10f
        drawRoundRect(tint, Offset(barLeft, top), androidx.compose.ui.geometry.Size(bar, bottom - top), CornerRadius(bar * 0.3f))
    }
}

/** Fraction of the bar [x] falls on, kept to 0..1. */
fun seekFraction(x: Float, width: Float): Float = if (width <= 0f) 0f else (x / width).coerceIn(0f, 1f)

/**
 * The film's progress, as a thin gradient bar with a glowing knob. Tapping or dragging
 * reports where; [onScrubEnd] fires once the finger lifts.
 */
@Composable
fun NeonSeekBar(
    fraction: Float,
    enabled: Boolean,
    onScrub: (Float) -> Unit,
    onScrubEnd: () -> Unit,
    modifier: Modifier = Modifier,
) {
    var widthPx by remember { mutableStateOf(0f) }
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectTapGestures { offset ->
                    onScrub(seekFraction(offset.x, widthPx))
                    onScrubEnd()
                }
            }
            .pointerInput(enabled) {
                if (!enabled) return@pointerInput
                detectDragGestures(
                    onDragStart = { offset -> onScrub(seekFraction(offset.x, widthPx)) },
                    onDragEnd = onScrubEnd,
                    onDragCancel = onScrubEnd,
                ) { change, _ ->
                    change.consume()
                    onScrub(seekFraction(change.position.x, widthPx))
                }
            },
        contentAlignment = Alignment.CenterStart,
    ) {
        Canvas(modifier = Modifier
            .fillMaxWidth()
            .height(34.dp)) {
            widthPx = size.width
            val centreY = size.height / 2f
            val trackH = 6.dp.toPx()
            val f = fraction.coerceIn(0f, 1f)
            drawRoundRect(Color(0xFF1B2042), Offset(0f, centreY - trackH / 2), androidx.compose.ui.geometry.Size(size.width, trackH),
                CornerRadius(trackH / 2))
            val reach = size.width * f
            if (reach > 0f) {
                drawRoundRect(
                    Brush.horizontalGradient(listOf(Neon.Cyan, Neon.Violet, Neon.Magenta), endX = size.width),
                    Offset(0f, centreY - trackH / 2),
                    androidx.compose.ui.geometry.Size(reach, trackH),
                    CornerRadius(trackH / 2),
                )
            }
            if (enabled) {
                drawCircle(Neon.Magenta.copy(alpha = 0.18f), radius = 15.dp.toPx(), center = Offset(reach, centreY))
                drawCircle(Neon.Magenta.copy(alpha = 0.35f), radius = 11.dp.toPx(), center = Offset(reach, centreY))
                drawCircle(Color.White, radius = 7.dp.toPx(), center = Offset(reach, centreY))
            }
        }
    }
}

/**
 * A strip along the top of a panel to drag it by. Dragging reports how far the pointer has
 * moved from where it took hold, as a fraction of the panel's width: the owner moves the
 * panel by that much, which brings the pointer back to the grabbed point, so the panel
 * follows the hand.
 */
@Composable
fun DragHandle(onDragBy: (dxFraction: Float, dyFraction: Float) -> Unit, modifier: Modifier = Modifier) {
    val view = androidx.compose.ui.platform.LocalView.current
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(34.dp)
            .pointerInput(Unit) {
                var start = Offset.Zero
                detectDragGestures(onDragStart = { start = it }) { change, _ ->
                    change.consume()
                    val width = view.width.toFloat().coerceAtLeast(1f)
                    onDragBy((change.position.x - start.x) / width, (change.position.y - start.y) / width)
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .width(64.dp)
                .height(7.dp)
                .clip(CircleShape)
                .background(Neon.TextDim.copy(alpha = 0.55f)),
        )
    }
}
