package com.quest.jellyquest

import com.meta.spatial.core.Pose
import com.meta.spatial.core.Quaternion
import com.meta.spatial.core.Vector3
import org.junit.Assert.assertEquals
import org.junit.Test

class PanelPlacementTest {

    private fun anchorFacing(yawDeg: Float, at: Vector3 = Vector3(1f, 0f, -2f)): Anchor {
        val forward = Vector3(
            Math.sin(Math.toRadians(yawDeg.toDouble())).toFloat(), 0f,
            Math.cos(Math.toRadians(yawDeg.toDouble())).toFloat(),
        )
        return Anchor(at, forward, Quaternion.lookRotationAroundY(forward))
    }

    @Test
    fun `a placement gives back the pose it was taken from`() {
        val anchor = anchorFacing(35f)
        val pose = Pose(Vector3(1.8f, 1.9f, -1.1f), Quaternion(15f, 70f, 0f))
        val back = PanelPlacement.of(anchor, 0.5f, pose).poseFor(anchor, 0.5f)
        assertEquals(pose.t.x, back.t.x, 0.001f)
        assertEquals(pose.t.y, back.t.y, 0.001f)
        assertEquals(pose.t.z, back.t.z, 0.001f)
        // The same rotation, up to the sign of the quaternion
        assertEquals(1f, Math.abs(pose.q.dot(back.q)), 0.001f)
    }

    @Test
    fun `a panel follows the viewer when the viewer turns`() {
        val before = anchorFacing(0f)
        val placement = PanelPlacement.of(before, 0f, Pose(Vector3(1f + 0.4f, 1.2f, -2f + 0.8f), Quaternion(0f, 0f, 0f)))
        val after = anchorFacing(90f)
        val moved = placement.poseFor(after, 0f)
        // 0.8 m in front is now along +x, and 0.4 m to the side (anchor.right) has turned with it
        val inFront = (moved.t - after.position).dot(after.forward)
        val toTheSide = (moved.t - after.position).dot(after.right)
        assertEquals(0.8f, inFront, 0.001f)
        assertEquals(0.4f, toTheSide, 0.001f)
    }

    @Test
    fun `a remembered place that is out of reach comes back within it`() {
        val anchor = anchorFacing(0f)
        // Dragged far below the floor, to the side and behind the viewer
        val lost = PanelPlacement(right = 6f, up = -4f, forward = -3f, rotation = Quaternion(0f, 0f, 0f))
        val pose = lost.poseFor(anchor, 0f)
        val offset = pose.t - anchor.position
        assertEquals(PanelPlacement.MAX_SIDE_M, offset.dot(anchor.right), 0.001f)
        assertEquals(PanelPlacement.MIN_FORWARD_M, offset.dot(anchor.forward), 0.001f)
        assertEquals(ViewerLayout.SEATED_EYE_HEIGHT + PanelPlacement.MIN_UP_M, pose.t.y, 0.001f)
    }

    @Test
    fun `a place within reach is left alone`() {
        val placement = PanelPlacement(right = 0.5f, up = -0.2f, forward = 1.0f, rotation = Quaternion(0f, 0f, 0f))
        assertEquals(placement.right, placement.clamped().right, 0f)
        assertEquals(placement.up, placement.clamped().up, 0f)
        assertEquals(placement.forward, placement.clamped().forward, 0f)
    }

    @Test
    fun `a place that is not a number comes back in front of the viewer`() {
        val broken = PanelPlacement(Float.NaN, Float.POSITIVE_INFINITY, Float.NaN, Quaternion(0f, 0f, 0f))
        val fixed = broken.clamped()
        assertEquals(0f, fixed.right, 0f)
        assertEquals(0f, fixed.up, 0f)   // eye level
        assertEquals(PanelPlacement.MIN_FORWARD_M, fixed.forward, 0f)
    }

    @Test
    fun `height is kept above the eyes when the seat changes`() {
        val anchor = anchorFacing(0f)
        val placement = PanelPlacement.of(anchor, 1.0f, Pose(Vector3(1f, 1.1f + 1.0f - 0.3f, -2f), Quaternion(0f, 0f, 0f)))
        assertEquals(-0.3f, placement.up, 0.001f)
        assertEquals(1.1f + 2.0f - 0.3f, placement.poseFor(anchor, 2.0f).t.y, 0.001f)
    }
}

class PanelMoveWatcherTest {
    private fun at(x: Float) = Pose(Vector3(x, 1f, 0f), Quaternion(0f, 0f, 0f))

    @Test
    fun `a panel left where it was put is never reported`() {
        val watcher = PanelMoveWatcher(settleFrames = 5)
        watcher.reset(at(0f))
        repeat(50) { org.junit.Assert.assertNull(watcher.update(at(0f))) }
    }

    @Test
    fun `a moved panel is reported once it has come to rest`() {
        val watcher = PanelMoveWatcher(settleFrames = 5)
        watcher.reset(at(0f))
        // Dragged along, frame by frame: nothing yet
        for (i in 1..10) org.junit.Assert.assertNull(watcher.update(at(i * 0.1f)))
        // Held still at x = 1: reported on the fifth still frame, and only then
        val results = (1..12).map { watcher.update(at(1f)) }
        assertEquals(1f, results[4]!!.t.x, 0.0001f)
        assertEquals(1, results.count { it != null })
    }

    @Test
    fun `moving it back to where the app put it is not worth remembering`() {
        val watcher = PanelMoveWatcher(settleFrames = 3)
        watcher.reset(at(0f))
        watcher.update(at(0.5f))
        repeat(10) { org.junit.Assert.assertNull(watcher.update(at(0f))) }
    }
}

/** A SharedPreferences held in memory, for the tests. */
private class MemoryPrefs : android.content.SharedPreferences {
    private val values = HashMap<String, Any>()
    override fun getAll(): MutableMap<String, *> = values
    override fun getString(key: String, defValue: String?) = values[key] as? String ?: defValue
    override fun getStringSet(key: String, defValues: MutableSet<String>?) = defValues
    override fun getInt(key: String, defValue: Int) = values[key] as? Int ?: defValue
    override fun getLong(key: String, defValue: Long) = values[key] as? Long ?: defValue
    override fun getFloat(key: String, defValue: Float) = values[key] as? Float ?: defValue
    override fun getBoolean(key: String, defValue: Boolean) = values[key] as? Boolean ?: defValue
    override fun contains(key: String) = values.containsKey(key)
    override fun registerOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun unregisterOnSharedPreferenceChangeListener(l: android.content.SharedPreferences.OnSharedPreferenceChangeListener?) {}
    override fun edit(): android.content.SharedPreferences.Editor = object : android.content.SharedPreferences.Editor {
        override fun putString(key: String, value: String?) = also { values[key] = value ?: "" }
        override fun putStringSet(key: String, value: MutableSet<String>?) = this
        override fun putInt(key: String, value: Int) = also { values[key] = value }
        override fun putLong(key: String, value: Long) = also { values[key] = value }
        override fun putFloat(key: String, value: Float) = also { values[key] = value }
        override fun putBoolean(key: String, value: Boolean) = also { values[key] = value }
        override fun remove(key: String) = also { values.remove(key) }
        override fun clear() = also { values.clear() }
        override fun commit() = true
        override fun apply() {}
    }
}

class PanelPlacementStoreTest {
    @Test
    fun `a placement comes back from storage exactly as it was saved`() {
        val store = PanelPlacementStore(MemoryPrefs())
        val placement = PanelPlacement(0.4f, -0.3f, 0.8f, Quaternion(15f, 140f, 0f))
        store.set("browse", placement)
        val back = store.get("browse")!!
        assertEquals(placement.right, back.right, 0.0001f)
        assertEquals(placement.up, back.up, 0.0001f)
        assertEquals(placement.forward, back.forward, 0.0001f)
        // The very rotation, not one turned over: the quaternions agree up to their sign
        assertEquals(1f, Math.abs(placement.rotation.dot(back.rotation)), 0.0001f)
    }

    @Test
    fun `an unknown panel has no stored placement and a cleared one is forgotten`() {
        val store = PanelPlacementStore(MemoryPrefs())
        org.junit.Assert.assertNull(store.get("player"))
        store.set("player", PanelPlacement(0f, 0f, 0.4f, Quaternion(0f, 0f, 0f)))
        store.clear("player")
        org.junit.Assert.assertNull(store.get("player"))
    }
}

class PanelFlushTest {
    private fun at(x: Float) = Pose(Vector3(x, 1f, 0f), Quaternion(0f, 0f, 0f))

    @Test
    fun `a move made just before the panel goes away is not lost`() {
        val watcher = PanelMoveWatcher(settleFrames = 20)
        watcher.reset(at(0f))
        watcher.update(at(0.5f))                       // moved, not yet settled
        assertEquals(0.5f, watcher.flush(at(0.5f))!!.t.x, 0.0001f)
        org.junit.Assert.assertNull(watcher.flush(at(0.5f)))   // and reported only once
    }

    @Test
    fun `a panel that did not move has nothing to flush`() {
        val watcher = PanelMoveWatcher()
        watcher.reset(at(0f))
        org.junit.Assert.assertNull(watcher.flush(at(0f)))
    }
}
