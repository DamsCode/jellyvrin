package com.quest.jellyquest

import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shadow
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/** Geometry of the subtitle strip, relative to the cinema screen it sits on. */
object SubtitleLayout {
    /** Strip width and height as fractions of the screen's. */
    const val WIDTH_RATIO = 0.8f
    const val HEIGHT_RATIO = 0.26f
    /** Gap between the bottom of the screen and the bottom of the strip, as a fraction of screen height. */
    const val BOTTOM_MARGIN_RATIO = 0.03f
    /** How far the strip floats in front of the picture, metres. */
    const val GAP_M = 0.12f
    /** Logical width of the strip: fixes the text size relative to the screen in every theater. */
    const val WIDTH_DP = 1500f

    /** Height above the floor of the strip's centre. */
    fun centreY(screenCentreY: Float, screenHeightM: Float): Float =
        screenCentreY - screenHeightM / 2f +
            screenHeightM * (BOTTOM_MARGIN_RATIO + HEIGHT_RATIO / 2f)
}

/**
 * The subtitle currently on screen, drawn on a transparent strip over the bottom of
 * the picture. The film itself is rendered straight to a video surface, which cannot
 * carry subtitles, so they are composited here instead.
 */
@Composable
fun SubtitleOverlay(text: String, picture: Bitmap?) {
    Box(
        modifier = Modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        if (picture != null) {
            // Image-based subtitles (Blu-ray PGS, DVD): the disc's own rendering
            Image(
                bitmap = picture.asImageBitmap(),
                contentDescription = null,
                contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize(),
                alignment = Alignment.BottomCenter,
            )
        } else if (text.isNotEmpty()) {
            // No box behind the text: a black outline and a soft shadow keep white
            // letters readable on a bright picture, as on a cinema print.
            val base = TextStyle(
                fontSize = 42.sp,
                lineHeight = 52.sp,
                fontWeight = FontWeight.SemiBold,
            )
            val padding = Modifier.padding(horizontal = 18.dp, vertical = 4.dp)
            Text(
                text = text,
                textAlign = TextAlign.Center,
                style = base.copy(
                    color = Color.Black,
                    drawStyle = Stroke(width = 7f, join = StrokeJoin.Round),
                    shadow = Shadow(color = Color.Black, offset = Offset(2f, 3f), blurRadius = 8f),
                ),
                modifier = padding,
            )
            Text(
                text = text,
                textAlign = TextAlign.Center,
                style = base.copy(color = Color.White),
                modifier = padding,
            )
        }
    }
}
