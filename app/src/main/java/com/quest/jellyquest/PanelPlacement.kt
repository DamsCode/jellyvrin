package com.quest.jellyquest

import android.content.SharedPreferences
import com.meta.spatial.core.Pose
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Vector3

/**
 * Where the user left a panel after grabbing it, relative to the viewer rather than the
 * world: so that it follows when the room is recentred or the seat changes.
 *
 * [right] and [forward] are metres along the viewer's frame (see [Anchor]), [up] is the
 * height above the eyes, and [rotation] turns the viewer's own orientation into the panel's.
 */
data class PanelPlacement(
    val right: Float,
    val up: Float,
    val forward: Float,
    val rotation: Quaternion,
) {
    companion object {
        // Where a panel can be put and still be reached: a panel dragged beyond these limits
        // (down through the floor, behind the viewer, far away) would be lost, and since its
        // place is remembered it would stay lost. Metres, in the viewer's frame.
        const val MAX_SIDE_M = 1.6f
        const val MIN_FORWARD_M = 0.45f
        const val MAX_FORWARD_M = 2.2f
        const val MIN_UP_M = -0.8f
        const val MAX_UP_M = 1.1f

        private fun finiteOr(value: Float, fallback: Float) = if (value.isFinite()) value else fallback

        /** The placement a panel at [pose] has for a viewer at [anchor] sitting [riserHeightM] up. */
        fun of(anchor: Anchor, riserHeightM: Float, pose: Pose): PanelPlacement {
            val offset = pose.t - anchor.position
            return PanelPlacement(
                right = offset.dot(anchor.right),
                up = pose.t.y - (ViewerLayout.SEATED_EYE_HEIGHT + riserHeightM),
                forward = offset.dot(anchor.forward),
                rotation = (anchor.rotation.inverse() * pose.q).normalize(),
            )
        }
    }

    /**
     * This placement brought back within reach. A remembered place that was out of bounds
     * (or not a number at all) comes back at the nearest place that is not.
     */
    fun clamped(): PanelPlacement = copy(
        right = finiteOr(right, 0f).coerceIn(-MAX_SIDE_M, MAX_SIDE_M),
        up = finiteOr(up, 0f).coerceIn(MIN_UP_M, MAX_UP_M),
        forward = finiteOr(forward, MIN_FORWARD_M).coerceIn(MIN_FORWARD_M, MAX_FORWARD_M),
        rotation = if (rotation.x.isFinite() && rotation.y.isFinite() && rotation.z.isFinite() && rotation.w.isFinite())
            rotation else Quaternion(1f, 0f, 0f, 0f),
    )

    /** The world pose of a panel with this placement for a viewer at [anchor], within reach. */
    fun poseFor(anchor: Anchor, riserHeightM: Float): Pose {
        val p = clamped()
        val xz = anchor.position + anchor.right * p.right + anchor.forward * p.forward
        val position = Vector3(xz.x, ViewerLayout.SEATED_EYE_HEIGHT + riserHeightM + p.up, xz.z)
        return Pose(position, (anchor.rotation * p.rotation).normalize())
    }
}

/** Remembers a placement per panel, across launches. */
class PanelPlacementStore(private val prefs: SharedPreferences) {

    fun get(panel: String): PanelPlacement? {
        if (!prefs.contains("${panel}_right")) return null
        return PanelPlacement(
            right = prefs.getFloat("${panel}_right", 0f),
            up = prefs.getFloat("${panel}_up", 0f),
            forward = prefs.getFloat("${panel}_forward", 0f),
            // The four-argument Quaternion constructor takes w first, then x, y, z
            rotation = Quaternion(
                prefs.getFloat("${panel}_qw", 1f),
                prefs.getFloat("${panel}_qx", 0f),
                prefs.getFloat("${panel}_qy", 0f),
                prefs.getFloat("${panel}_qz", 0f),
            ),
        )
    }

    fun set(panel: String, placement: PanelPlacement) {
        prefs.edit()
            .putFloat("${panel}_right", placement.right)
            .putFloat("${panel}_up", placement.up)
            .putFloat("${panel}_forward", placement.forward)
            .putFloat("${panel}_qx", placement.rotation.x)
            .putFloat("${panel}_qy", placement.rotation.y)
            .putFloat("${panel}_qz", placement.rotation.z)
            .putFloat("${panel}_qw", placement.rotation.w)
            .apply()
    }

    fun clear(panel: String) {
        prefs.edit()
            .remove("${panel}_right").remove("${panel}_up").remove("${panel}_forward")
            .remove("${panel}_qx").remove("${panel}_qy").remove("${panel}_qz").remove("${panel}_qw")
            .apply()
    }
}

/**
 * Notices when a panel has been moved away from where the app put it and has come to
 * rest, which is when its new place is worth remembering.
 */
class PanelMoveWatcher(private val settleFrames: Int = 20) {
    private var reference: Pose? = null
    private var lastSeen: Pose? = null
    private var still = 0

    /** The app has just put the panel at [pose]. */
    fun reset(pose: Pose) {
        reference = pose
        lastSeen = pose
        still = 0
    }

    /** Called every frame with the panel's current pose. Returns the pose to remember once, when it has settled somewhere new. */
    fun update(current: Pose): Pose? {
        val last = lastSeen
        if (last == null || moved(last, current)) {
            lastSeen = current
            still = 0
            return null
        }
        still++
        val placed = reference ?: return null
        if (still == settleFrames && moved(placed, current)) {
            reference = current
            return current
        }
        return null
    }

    /**
     * The panel is about to go away: if it was moved and has not been reported yet, report it
     * now rather than lose the move to the settling delay.
     */
    fun flush(current: Pose): Pose? {
        val placed = reference ?: return null
        if (!moved(placed, current)) return null
        reference = current
        lastSeen = current
        still = 0
        return current
    }

    private fun moved(a: Pose, b: Pose): Boolean =
        a.t.distanceTo(b.t) > 0.003f || Math.abs(a.q.dot(b.q)) < 0.99998f
}
