package com.quest.jellyvrin

import com.meta.spatial.core.SystemBase

class AnchorCaptureSystem(private val activity: JellyVRinActivity) : SystemBase() {

  override fun execute() {
    if (activity.captureAnchor()) {
      // Anchor captured — spawn the screen and remove this system
      activity.spawnScreenFromSystem()
      systemManager.unregisterSystem<AnchorCaptureSystem>()
    }
  }
}
