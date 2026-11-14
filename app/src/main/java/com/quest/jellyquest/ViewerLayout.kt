package com.quest.jellyquest

import com.meta.spatial.core.Pose
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Vector3

/**
 * Pure positioning logic for viewer-relative objects (control panels).
 * These objects follow the user as they move or change elevation.
 *
 * Uses anchor for XZ direction (panel is always left of screen, not left of gaze)
 * but riser height for Y (follows seat elevation).
 * When free movement is added, XZ will use viewer position instead.
 */
object ViewerLayout {

    const val SEATED_EYE_HEIGHT = 1.1f

    // Browse panel placement relative to viewer
    // Kept inside 0.5 m: the seat-back of the row in front stands about there and
    // would hide anything placed beyond it.
    const val BROWSE_FORWARD = 0.8f
    const val BROWSE_LEFT = 0.5f
    const val BROWSE_BELOW_EYE = 0.2f
    const val BROWSE_TILT_DEG = 15f

    // Armrest dimensions and placement
    const val ARMREST_LENGTH = 0.45f       // front to back
    const val ARMREST_WIDTH = 0.06f        // side to side
    const val ARMREST_HEIGHT = 0.04f       // thickness of the padded top
    const val ARMREST_SIDE_OFFSET = 0.30f  // distance to each side of center
    const val ARMREST_FORWARD_OFFSET = 0.10f // slightly forward of body center
    const val ARMREST_BELOW_EYE = 0.45f    // below seated eye height (elbow level)

    // Player controls: a low bar over the lap, well under the sight line to the screen
    // and nearer than the seat-back of the row in front.
    const val PLAYER_WIDTH = 0.44f
    const val PLAYER_HEIGHT = 0.30f
    const val PLAYER_DP_PER_METER = 1400f
    const val PLAYER_FORWARD = 0.42f
    const val PLAYER_BELOW_EYE = 0.34f
    const val PLAYER_TILT_DEG = 40f

    /** Position the player controls in front of the viewer, tilted up toward the eyes. */
    fun playerControlsPose(anchor: Anchor, riserHeightM: Float): Pose {
        val xz = anchor.position + anchor.forward * PLAYER_FORWARD
        val position = Vector3(xz.x, SEATED_EYE_HEIGHT + riserHeightM - PLAYER_BELOW_EYE, xz.z)
        val yawDeg = Math.toDegrees(
            Math.atan2(anchor.forward.x.toDouble(), anchor.forward.z.toDouble())
        ).toFloat()
        return Pose(position, Quaternion(PLAYER_TILT_DEG, yawDeg, 0f))
    }

    /** Position an armrest at the viewer's side. */
    fun armrestPose(anchor: Anchor, riserHeightM: Float, isLeft: Boolean): Pose {
        val lateral = if (isLeft) anchor.left else anchor.right
        val xz = anchor.position +
            anchor.forward * ARMREST_FORWARD_OFFSET +
            lateral * ARMREST_SIDE_OFFSET
        val y = SEATED_EYE_HEIGHT + riserHeightM - ARMREST_BELOW_EYE
        return Pose(Vector3(xz.x, y, xz.z), anchor.rotation)
    }

    /**
     * Position the browse panel to the left of the screen direction,
     * at the viewer's current seated eye height (including riser).
     */
    fun browsePanelPose(anchor: Anchor, riserHeightM: Float): Pose {
        val xz = anchor.position +
            anchor.forward * BROWSE_FORWARD +
            anchor.left * BROWSE_LEFT
        val position = Vector3(xz.x, SEATED_EYE_HEIGHT + riserHeightM - BROWSE_BELOW_EYE, xz.z)

        // Face toward anchor position (not current gaze) with tablet tilt
        val dx = position.x - anchor.position.x
        val dz = position.z - anchor.position.z
        val yawDeg = Math.toDegrees(Math.atan2(dx.toDouble(), dz.toDouble())).toFloat()
        return Pose(position, Quaternion(BROWSE_TILT_DEG, yawDeg, 0f))
    }
}
