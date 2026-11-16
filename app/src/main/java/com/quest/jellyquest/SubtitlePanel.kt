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
import androidx.compose.ui.platform.LocalDensity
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
    /**
     * Pixels per dp of the strip's texture. The strip is drawn in the scene without smoothing, so a
     * texture much finer than the screen's pixels shimmers: this is close to what the eye resolves.
     */
    const val RESOLUTION_SCALE = 1.25f
    /** Width of the dark edge around the letters, in dp. */
    const val OUTLINE_DP = 5f

    /**
     * How the strip is drawn. In the scene it always shows above the film but its text is resampled
     * (soft, a little unsteady); as a compositor layer it is crisp, but must be put above the film's own layer.
     */
    const val DRAW_IN_SCENE = false

    /** Compositor layer order of the strip: the film's layer is 0. */
    const val LAYER_Z_INDEX = 1

    /** Height above the floor of the strip's centre. */
    fun centreY(screenCentreY: Float, screenHeightM: Float): Float =
        screenCentreY - screenHeightM / 2f +
            screenHeightM * (BOTTOM_MARGIN_RATIO + HEIGHT_RATIO / 2f)
}

/** The strip's settings with its compositor layer put above the film's layer, which is at 0. */
class AboveFilm(private val inner: com.meta.spatial.toolkit.UIPanelSettings) :
    com.meta.spatial.toolkit.PanelSettings {
    override fun toPanelConfigOptions(): com.meta.spatial.runtime.PanelConfigOptions =
        inner.toPanelConfigOptions().also { options ->
            val layer = options.layerConfig ?: com.meta.spatial.runtime.LayerConfig()
            layer.zIndex = SubtitleLayout.LAYER_Z_INDEX
            options.layerConfig = layer
        }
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
            // Sizes in dp, not pixels: the strip's resolution can change without the outline
            // getting thinner (half of the stroke hides under the white letters)
            val density = LocalDensity.current
            val outline = with(density) { SubtitleLayout.OUTLINE_DP.dp.toPx() }
            Text(
                text = text,
                textAlign = TextAlign.Center,
                style = base.copy(
                    color = Color.Black,
                    drawStyle = Stroke(width = outline, join = StrokeJoin.Round),
                    shadow = Shadow(
                        color = Color.Black,
                        offset = with(density) { Offset(1.5.dp.toPx(), 2.dp.toPx()) },
                        blurRadius = with(density) { 4.dp.toPx() },
                    ),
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
