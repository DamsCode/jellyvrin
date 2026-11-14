package com.quest.jellyquest

/**
 * Compute the largest panel dimensions that fit within the screen bounds while
 * preserving the video's native aspect ratio — like motorized masking in a
 * premium theater that reshapes the screen for each film.
 *
 * @return Pair of (widthM, heightM) in world-space meters.
 */
fun fitVideoToScreen(
    screenWidthM: Float,
    screenHeightM: Float,
    videoWidth: Int,
    videoHeight: Int,
): Pair<Float, Float> {
    if (videoWidth <= 0 || videoHeight <= 0) {
        return screenWidthM to screenHeightM
    }

    val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
    val screenAspect = screenWidthM / screenHeightM

    return if (videoAspect >= screenAspect) {
        // Video is wider than screen — width-limited
        val w = screenWidthM
        val h = screenWidthM / videoAspect
        w to h
    } else {
        // Video is narrower than screen — height-limited
        val w = screenHeightM * videoAspect
        val h = screenHeightM
        w to h
    }
}

/** How much taller than the screen an enlarged picture may get. */
const val MAX_ENLARGED_HEIGHT_RATIO = 1.4f

/**
 * Like [fitVideoToScreen], but a video less wide than the screen is enlarged to the
 * screen's full width instead of leaving bars at the sides. Its height then exceeds
 * the screen's, up to [MAX_ENLARGED_HEIGHT_RATIO] times: beyond that (4:3, portrait
 * video) the picture is as tall as allowed and bars come back at the sides.
 *
 * @return Pair of (widthM, heightM) in world-space meters.
 */
fun enlargeVideoToScreen(
    screenWidthM: Float,
    screenHeightM: Float,
    videoWidth: Int,
    videoHeight: Int,
): Pair<Float, Float> {
    if (videoWidth <= 0 || videoHeight <= 0) return screenWidthM to screenHeightM
    val videoAspect = videoWidth.toFloat() / videoHeight.toFloat()
    val maxHeight = screenHeightM * MAX_ENLARGED_HEIGHT_RATIO
    val h = screenWidthM / videoAspect
    return if (h <= maxHeight) screenWidthM to h else maxHeight * videoAspect to maxHeight
}
