package com.quest.jellyquest

import android.util.Log
import com.meta.spatial.core.Query
import com.meta.spatial.core.SystemBase
import com.meta.spatial.runtime.ButtonBits
import com.meta.spatial.toolkit.AvatarBody
import com.meta.spatial.toolkit.Controller

/**
 * Maps controller buttons to app actions.
 *
 * Left controller:
 *   X — toggle settings panel
 *   Thumbstick left/right — seek backward/forward 10s
 *
 * Right controller:
 *   A — play/pause
 *   B — show / hide the player controls (Stop is a button on them)
 */
class ControllerInputSystem(
    private val onBrowseToggle: () -> Unit = {},
    private val onPlayPauseToggle: () -> Unit = {},
    private val onControlsToggle: () -> Unit = {},
    private val onSeekForward: () -> Unit = {},
    private val onSeekBackward: () -> Unit = {},
    private val onMoveCloser: () -> Unit = {},
    private val onMoveBack: () -> Unit = {},
) : SystemBase() {

  companion object {
    private const val TAG = "VirtualMonitor"
    private const val SEEK_COOLDOWN_MS = 400L
  }

  // Debounce flags: prevent double-fire if changedButtons persists across frames
  private var aButtonHandled = false
  private var bButtonHandled = false
  private var xButtonHandled = false

  // Seek cooldown: thumbstick is continuous, so we throttle seek events
  private var lastSeekTime = 0L
  private var lastMoveTime = 0L

  override fun execute() {
    val localPlayerAvatar =
        Query.where { has(AvatarBody.id) }
            .eval()
            .firstOrNull { it.isLocal() && it.getComponent<AvatarBody>().isPlayerControlled }
            ?: return

    val avatarBody = localPlayerAvatar.getComponent<AvatarBody>()
    val rightController = avatarBody.rightHand.tryGetComponent<Controller>() ?: return
    val leftController = avatarBody.leftHand.tryGetComponent<Controller>()

    // A button (right controller) → play/pause
    val aDown = (rightController.buttonState and ButtonBits.ButtonA) != 0
    val aChanged = (rightController.changedButtons and ButtonBits.ButtonA) != 0
    if (aDown && aChanged && !aButtonHandled) {
      aButtonHandled = true
      Log.d(TAG, "A button pressed → play/pause")
      onPlayPauseToggle()
    } else if (!aDown && aChanged) {
      aButtonHandled = false
    }

    // Right thumbstick up / down → one row closer / further (throttled)
    val moveNow = System.currentTimeMillis()
    if (moveNow - lastMoveTime >= SEEK_COOLDOWN_MS) {
      if ((rightController.buttonState and ButtonBits.ButtonThumbRU) != 0) {
        onMoveCloser()
        lastMoveTime = moveNow
      } else if ((rightController.buttonState and ButtonBits.ButtonThumbRD) != 0) {
        onMoveBack()
        lastMoveTime = moveNow
      }
    }

    // B button (right controller) → show / hide the player controls
    val bDown = (rightController.buttonState and ButtonBits.ButtonB) != 0
    val bChanged = (rightController.changedButtons and ButtonBits.ButtonB) != 0
    if (bDown && bChanged && !bButtonHandled) {
      bButtonHandled = true
      Log.d(TAG, "B button pressed → player controls")
      onControlsToggle()
    } else if (!bDown && bChanged) {
      bButtonHandled = false
    }

    // X button (left controller) → toggle browse panel
    leftController?.let { controller ->
      val xDown = (controller.buttonState and ButtonBits.ButtonX) != 0
      val xChanged = (controller.changedButtons and ButtonBits.ButtonX) != 0
      if (xDown && xChanged && !xButtonHandled) {
        xButtonHandled = true
        Log.d(TAG, "X button pressed → toggle browse")
        onBrowseToggle()
      } else if (!xDown && xChanged) {
        xButtonHandled = false
      }

      // Left thumbstick left/right → seek backward/forward (continuous with cooldown)
      val now = System.currentTimeMillis()
      if (now - lastSeekTime >= SEEK_COOLDOWN_MS) {
        val thumbLeft = (controller.buttonState and ButtonBits.ButtonThumbLL) != 0
        val thumbRight = (controller.buttonState and ButtonBits.ButtonThumbLR) != 0
        if (thumbLeft) {
          Log.d(TAG, "Left thumbstick left → seek backward")
          onSeekBackward()
          lastSeekTime = now
        } else if (thumbRight) {
          Log.d(TAG, "Left thumbstick right → seek forward")
          onSeekForward()
          lastSeekTime = now
        }
      }
    }
  }
}
