package com.quest.jellyvrin

data class TheaterExperience(
    val name: String,
    val description: String,
    val screenWidthM: Float,
    val screenHeightM: Float,
    val screenBottomM: Float = STAGE_HEIGHT,
    val ceilingHeightM: Float,
    val seats: List<SeatPosition>,
    val environmentAsset: String? = null,
    /** The same room baked with the house lights down, shown while a film plays. */
    val movieEnvironmentAsset: String? = null,
    /** How far left of the viewer the model's centre line lies (see TheaterLayout.glbEnvironmentPose). */
    val glbLateralOffsetM: Float = TheaterLayout.GLB_LATERAL_OFFSET,
    /** Flying cars pass outside this room's window (see FlyingTraffic). */
    val flyingTraffic: Boolean = false,
    /** The room's model carries a wall panel that glows in the colours of the film (see ScreenGlow). */
    val glow: ScreenGlow.Spec? = null,
    /** Real seating rows of a modelled room; null for rooms without modelled seats. */
    val rows: RowLayout? = null,
) {
    val hasGlbEnvironment: Boolean get() = environmentAsset != null
}

data class SeatPosition(
    val label: String,
    val distanceM: Float,
    val riserHeightM: Float = 0f,
)

// Riser heights calculated from 12° stadium rake (tan(12°) ≈ 0.213m rise per meter).
// Front row is the baseline (0m rise); other seats rise relative to front row distance.
val THEATER_EXPERIENCES = listOf(
    TheaterExperience(
        name = "Screening Room",
        description = "Intimate indie cinema — 7m screen",
        screenWidthM = 7.0f,
        screenHeightM = 2.93f,
        ceilingHeightM = 6.5f,
        seats = listOf(
            SeatPosition("Front", 6.5f, riserHeightM = 0.0f),
            SeatPosition("Middle", 12.0f, riserHeightM = 1.17f),
            SeatPosition("Back", 18.0f, riserHeightM = 2.45f),
        ),
    ),
    TheaterExperience(
        name = "Multiplex",
        description = "Standard moviegoing — 14m screen",
        screenWidthM = 14.0f,
        screenHeightM = 5.86f,
        // The frame in the room model (scripts/build_theater.py) holds the picture from 1.00 m to 6.86 m,
        // with a 15 cm black border. The picture sits 15 cm higher: its top is flush with the frame's outer
        // edge, so no black band shows above it; the border shows below it instead.
        screenBottomM = 1.15f,
        ceilingHeightM = 10.0f,
        seats = listOf(
            SeatPosition("Front", 12.49f, riserHeightM = 1.5925f),
            SeatPosition("Middle", 14.63f, riserHeightM = 2.0475f),
            SeatPosition("Back", 18.91f, riserHeightM = 2.9575f),
        ),
        environmentAsset = "cinema_multiplex.glb",
        movieEnvironmentAsset = "cinema_multiplex_movie.glb",
        glow = ScreenGlow.MULTIPLEX,
        // Matches scripts/build_theater.py: 19 rows, 1.07 m apart, 0.2275 m rise each
        rows = RowLayout(firstRowDistanceM = 5.0f, pitchM = 1.07f, riseM = 0.2275f, count = 19),
    ),
    TheaterExperience(
        name = "Premium Large Format",
        description = "Dolby Cinema / premium — 16m screen",
        screenWidthM = 16.0f,
        screenHeightM = 6.69f,
        ceilingHeightM = 12.0f,
        seats = listOf(
            SeatPosition("Front", 14.0f, riserHeightM = 0.0f),
            SeatPosition("Middle", 22.0f, riserHeightM = 1.70f),
            SeatPosition("Back", 32.0f, riserHeightM = 3.83f),
        ),
    ),
    TheaterExperience(
        name = "IMAX",
        description = "Wall-to-wall immersion — 22m screen",
        screenWidthM = 22.0f,
        screenHeightM = 15.4f,
        screenBottomM = 0.9f,
        ceilingHeightM = 18.0f,
        seats = listOf(
            SeatPosition("Front", 19.5f, riserHeightM = 0.0f),
            SeatPosition("Middle", 28.0f, riserHeightM = 1.81f),
            SeatPosition("Back", 38.0f, riserHeightM = 3.94f),
        ),
    ),
    TheaterExperience(
        name = "Night City Capsule",
        description = "Bedroom above a neon city — 3.6m screen",
        // Matches scripts/build_capsule.py: a 16:9 picture on the wall facing the bed
        screenWidthM = 3.6f,
        screenHeightM = 2.025f,
        screenBottomM = 0.75f,
        ceilingHeightM = 3.1f,
        seats = listOf(
            SeatPosition("Rug", 3.2f),
            SeatPosition("Bed", 4.9f),
        ),
        environmentAsset = "night_city_capsule.glb",
        // The room is built around its own centre line: the bed faces the screen squarely
        glbLateralOffsetM = 0f,
        flyingTraffic = true,
        glow = ScreenGlow.NIGHT_CITY,
        movieEnvironmentAsset = "night_city_capsule_movie.glb",
        rows = RowLayout(firstRowDistanceM = 3.2f, pitchM = 0.85f, riseM = 0f, count = 3),
    ),
    // The Multiplex's screen and seats in a dark room whose side walls carry screens that continue the
    // picture (scripts/build_panorama.py)
    TheaterExperience(
        name = "Panorama",
        description = "Side screens carry the picture on — 14m screen",
        screenWidthM = 14.0f,
        screenHeightM = 5.86f,
        screenBottomM = 1.15f,
        ceilingHeightM = 10.0f,
        seats = listOf(
            SeatPosition("Front", 12.49f, riserHeightM = 1.5925f),
            SeatPosition("Middle", 14.63f, riserHeightM = 2.0475f),
            SeatPosition("Back", 18.91f, riserHeightM = 2.9575f),
        ),
        // Coloured and bright between films (menus, pauses); its dark twin while a film plays
        environmentAsset = "cinema_panorama.glb",
        movieEnvironmentAsset = "cinema_panorama_movie.glb",
        glow = ScreenGlow.PANORAMA,
        rows = RowLayout(firstRowDistanceM = 5.0f, pitchM = 1.07f, riseM = 0.2275f, count = 19),
    ),
)

/** Evenly spaced seating rows on a stepped floor, nearest row first. */
data class RowLayout(
    val firstRowDistanceM: Float,
    val pitchM: Float,
    val riseM: Float,
    val count: Int,
)

/**
 * Every place the viewer can sit, nearest first. Modelled rooms return their real
 * rows; other rooms return positions every 1.5 m between half the closest preset
 * and the furthest one, with the floor height interpolated between presets.
 */
fun TheaterExperience.rowPositions(): List<SeatPosition> {
    rows?.let { r ->
        return (0 until r.count).map { k ->
            SeatPosition("Row ${k + 1}", r.firstRowDistanceM + r.pitchM * k, r.riseM * k)
        }
    }
    val presets = seats.sortedBy { it.distanceM }
    val nearest = presets.first().distanceM * 0.5f
    val furthest = presets.last().distanceM
    val out = mutableListOf<SeatPosition>()
    var d = nearest
    while (d <= furthest + 0.01f) {
        val hi = presets.firstOrNull { it.distanceM >= d } ?: presets.last()
        val lo = presets.lastOrNull { it.distanceM <= d } ?: presets.first()
        val riser = if (hi.distanceM == lo.distanceM) lo.riserHeightM
        else lo.riserHeightM + (hi.riserHeightM - lo.riserHeightM) * (d - lo.distanceM) / (hi.distanceM - lo.distanceM)
        out.add(SeatPosition("${"%.1f".format(d)} m", d, riser.coerceAtLeast(0f)))
        d += 1.5f
    }
    return out
}

/**
 * The position one step toward the screen ([towardScreen] > 0) or away from it,
 * starting from the one nearest [currentDistanceM]. Null at either end.
 */
fun stepRow(positions: List<SeatPosition>, currentDistanceM: Float, towardScreen: Int): SeatPosition? {
    if (positions.isEmpty()) return null
    val current = positions.indices.minByOrNull { kotlin.math.abs(positions[it].distanceM - currentDistanceM) }!!
    return positions.getOrNull(if (towardScreen > 0) current - 1 else current + 1)
}

/**
 * The rooms offered in the settings panel: those with a modelled environment. The
 * plain box rooms stay defined (the acoustics model is calibrated on them) but are
 * no longer shown.
 */
val MENU_EXPERIENCES: List<TheaterExperience> = THEATER_EXPERIENCES.filter { it.hasGlbEnvironment }

/**
 * Which room of the menu is the one showing, for [screen]. The room's name is what tells them apart: two rooms
 * can have the same screen (Panorama has the Multiplex's), so the size is only the fallback.
 */
fun menuIndexOf(screen: ScreenConfig): Int {
    val byName = MENU_EXPERIENCES.indexOfFirst { it.name == screen.label }
    if (byName >= 0) return byName
    return MENU_EXPERIENCES.indexOfFirst {
        it.screenWidthM == screen.widthM && it.screenHeightM == screen.heightM
    }.coerceAtLeast(0)
}

/**
 * The place in [theater] closest to [distanceM] from the screen, among its seat
 * presets and its rows. Falls back to the room's usual seat when nothing is known.
 */
fun seatAt(theater: TheaterExperience, distanceM: Float): SeatPosition {
    val usual = theater.seats.getOrElse(1) { theater.seats.first() }
    if (distanceM <= 0f) return usual
    return (theater.seats + theater.rowPositions())
        .minByOrNull { kotlin.math.abs(it.distanceM - distanceM) } ?: usual
}
