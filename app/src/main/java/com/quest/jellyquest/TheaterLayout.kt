package com.quest.jellyquest

import com.meta.spatial.core.Pose
import com.meta.spatial.core.Vector3

/**
 * Pure positioning logic for world-anchored objects (theater geometry).
 * All functions are pure — take inputs, return Pose/Vector3, no side effects.
 * These objects are placed once in world space and stay fixed unless the anchor resets.
 */
object TheaterLayout {

    /**
     * Compute the screen panel's world-space pose from anchor and screen config.
     *
     * [lateralOffsetM] shifts the screen sideways, toward the viewer's left. A GLB
     * room is shifted that way so the viewer lands in a seat instead of the centre
     * aisle (see [glbEnvironmentPose]); the screen must follow the room, otherwise
     * it sits off-centre in its frame. Pass [GLB_LATERAL_OFFSET] for GLB rooms and
     * 0 for procedural rooms, which are built around the viewer.
     */
    fun screenPose(anchor: Anchor, screen: ScreenConfig, lateralOffsetM: Float = 0f): Pose {
        val xz = anchor.position + anchor.forward * screen.distanceM -
            anchor.right * lateralOffsetM
        val position = Vector3(xz.x, screen.screenCenterY, xz.z)
        return Pose(position, anchor.rotation)
    }

    /** Compute the environment origin (skybox, floor) from anchor XZ at floor level. */
    fun environmentPosition(anchor: Anchor): Vector3 {
        return Vector3(anchor.position.x, 0f, anchor.position.z)
    }

    /** Screen wall — behind the screen, spanning the full front width. Y=0 (floor level). */
    fun screenWallPose(anchor: Anchor, screen: ScreenConfig, room: RoomGeometry): Pose {
        val xz = anchor.position + anchor.forward * (screen.distanceM + TheaterEnvironment.WALL_THICKNESS / 2f)
        val position = Vector3(xz.x, 0f, xz.z)
        return Pose(position, anchor.rotation)
    }

    /** Back wall — behind the viewer at backDistance. Y=0 (floor level). */
    fun backWallPose(anchor: Anchor, room: RoomGeometry): Pose {
        val xz = anchor.position - anchor.forward * room.backDistance
        val position = Vector3(xz.x, 0f, xz.z)
        return Pose(position, anchor.rotation)
    }

    /** Left side wall — runs from back wall to screen wall. Y=0 (floor level). */
    fun leftWallPose(anchor: Anchor, screen: ScreenConfig, room: RoomGeometry): Pose {
        val centerForward = (screen.distanceM - room.backDistance) / 2f
        val avgHalfWidth = (room.widthFront + room.widthBack) / 4f
        val xz = anchor.position +
            anchor.forward * centerForward +
            anchor.left * avgHalfWidth
        val position = Vector3(xz.x, 0f, xz.z)
        return Pose(position, anchor.rotation)
    }

    /** Right side wall — mirror of left. Y=0 (floor level). */
    fun rightWallPose(anchor: Anchor, screen: ScreenConfig, room: RoomGeometry): Pose {
        val centerForward = (screen.distanceM - room.backDistance) / 2f
        val avgHalfWidth = (room.widthFront + room.widthBack) / 4f
        val xz = anchor.position +
            anchor.forward * centerForward -
            anchor.left * avgHalfWidth
        val position = Vector3(xz.x, 0f, xz.z)
        return Pose(position, anchor.rotation)
    }

    /** Ceiling — centered over the room. */
    fun ceilingPose(anchor: Anchor, screen: ScreenConfig, room: RoomGeometry): Pose {
        val centerForward = (screen.distanceM - room.backDistance) / 2f
        val xz = anchor.position + anchor.forward * centerForward
        val position = Vector3(xz.x, room.ceilingHeight, xz.z)
        return Pose(position, anchor.rotation)
    }

    /**
     * GLB environment model origin — at the screen wall surface, floor level.
     * Offset behind the video panel so mesh geometry doesn't z-fight
     * with the compositor layer. Lateral offset centers the viewer in a seat
     * rather than the aisle.
     */
    private const val GLB_SCREEN_WALL_OFFSET = 0.2f
    // The Multiplex seats are one central block: the middle seat is on the screen axis
    const val GLB_LATERAL_OFFSET = 0f

    fun glbEnvironmentPose(
        anchor: Anchor,
        screen: ScreenConfig,
        lateralOffsetM: Float = GLB_LATERAL_OFFSET,
    ): Pose {
        val xz = anchor.position +
            anchor.forward * (screen.distanceM + GLB_SCREEN_WALL_OFFSET) -
            anchor.right * lateralOffsetM
        return Pose(Vector3(xz.x, 0f, xz.z), anchor.rotation)
    }

    /** Wall length from screen wall to back wall. */
    fun wallLength(screen: ScreenConfig, room: RoomGeometry): Float {
        return screen.distanceM + room.backDistance
    }
}
