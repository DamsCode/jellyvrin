package com.quest.jellyquest

import com.meta.spatial.core.SystemBase
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * One hover vehicle outside the Night City Capsule's window.
 *
 * Positions are in the room's own frame, in metres: [outM] sideways from the room's
 * centre line toward the glass, [heightM] above the floor, and a position "along"
 * the street that runs from the screen wall (0) toward the back of the room.
 */
data class TrafficCar(
    val outM: Float,
    val heightM: Float,
    val lengthM: Float,
    /** Metres per second along the street; negative drives toward the screen wall. */
    val speedMps: Float,
    /** Where along the street the car is at time zero. */
    val startAlongM: Float,
    /** Which model it is: an index into [FlyingTraffic.MODELS]. */
    val kind: Int = 0,
)

/** A box, relative to the car's centre: x sideways, y up, z along the street. */
data class TrafficPart(
    val minX: Float, val minY: Float, val minZ: Float,
    val maxX: Float, val maxY: Float, val maxZ: Float,
    val r: Float, val g: Float, val b: Float,
)

/**
 * The moving traffic behind the glass. The city itself is a panorama painted on a
 * dome [DOME_RADIUS_M] around the bed, so the vehicles fly inside that dome: small and
 * slow in proportion, which reads as full-size vehicles much further away.
 */
object FlyingTraffic {
    /** Must match DOME_RADIUS and EYE in scripts/build_capsule.py. */
    const val DOME_RADIUS_M = 28f
    const val DOME_CENTRE_ALONG_M = 5.1f
    private const val DOME_MARGIN_M = 1.2f

    /** The hover vehicles in the app's assets (scripts/build_ships.py): nose along +z, 1 m long. */
    val MODELS = listOf("ship_coupe.glb", "ship_police.glb", "ship_hauler.glb", "ship_shuttle.glb")

    /** How long each model is, relative to its lane's base length. */
    private val LENGTH_FACTOR = floatArrayOf(1.0f, 1.0f, 1.15f, 1.8f)

    private class Lane(
        val outM: Float, val heightM: Float, val lengthM: Float, val speedMps: Float, val cars: Int,
        val kinds: IntArray,
    )

    private val lanes = listOf(
        Lane(10.5f, 2.7f, 1.15f, 4.2f, 3, intArrayOf(0, 1, 0)),
        Lane(11.5f, 0.3f, 1.05f, -3.6f, 3, intArrayOf(2, 0, 2)),
        Lane(13.0f, 4.7f, 0.8f, 2.8f, 4, intArrayOf(0, 3, 1, 0)),
        Lane(14.0f, 1.5f, 0.65f, -2.2f, 3, intArrayOf(3, 2, 3)),
        Lane(14.5f, -1.1f, 0.6f, 1.9f, 3, intArrayOf(0, 2, 1)),
    )

    /** How far either side of the dome's centre a lane at [outM] runs before reaching the dome. */
    fun halfSpan(outM: Float): Float =
        sqrt((DOME_RADIUS_M * DOME_RADIUS_M - outM * outM).coerceAtLeast(1f)) - DOME_MARGIN_M

    /** The vehicles, spread along their lanes with uneven gaps so the traffic does not look drilled. */
    fun cars(): List<TrafficCar> = lanes.flatMap { lane ->
        val span = 2 * halfSpan(lane.outM)
        (0 until lane.cars).map { i ->
            // Golden-ratio spacing: evenly filled without ever looking evenly spaced
            val fraction = ((i + 1) * 0.618034f + lane.outM * 0.37f) % 1f
            val kind = lane.kinds[i % lane.kinds.size]
            TrafficCar(
                outM = lane.outM,
                heightM = lane.heightM + (i % 2) * 0.25f,
                lengthM = lane.lengthM * LENGTH_FACTOR[kind],
                speedMps = lane.speedMps,
                startAlongM = DOME_CENTRE_ALONG_M - span / 2 + span * fraction,
                kind = kind,
            )
        }
    }

    /** Position along the street at [seconds]: the vehicle loops from one end of its lane to the other. */
    fun alongAt(car: TrafficCar, seconds: Float): Float {
        val half = halfSpan(car.outM)
        val span = 2 * half
        val start = DOME_CENTRE_ALONG_M - half
        val travelled = car.startAlongM - start + car.speedMps * seconds
        return start + ((travelled % span) + span) % span
    }

    /**
     * The red light streak left behind a vehicle, as a box. [entityForwardSign] is +1 when
     * the nose points toward +z, -1 toward -z.
     */
    fun parts(car: TrafficCar, entityForwardSign: Float): List<TrafficPart> {
        val l = car.lengthM
        val w = l * 0.4f
        val h = l * 0.22f
        val s = entityForwardSign
        val a = s * (-l / 2 - l * 3.2f)
        val b = s * (-l / 2 - l * 0.05f)
        return listOf(
            TrafficPart(-w * 0.05f, h * 0.45f, minOf(a, b), w * 0.05f, h * 0.58f, maxOf(a, b), 0.55f, 0.04f, 0.03f),
        )
    }

    /** Which way the vehicle's nose points along the entity's z axis: -1 when it drives away from the screen. */
    fun noseSign(car: TrafficCar): Float = if (car.speedMps > 0f) -1f else 1f

    /** True when [alongM] is inside the lane, i.e. the vehicle is not about to wrap around. */
    fun inLane(car: TrafficCar, alongM: Float): Boolean =
        abs(alongM - DOME_CENTRE_ALONG_M) <= halfSpan(car.outM) + 0.001f
}

/** Calls [onFrame] once per rendered frame. */
class FlyingTrafficSystem(private val onFrame: () -> Unit) : SystemBase() {
    override fun execute() = onFrame()
}
