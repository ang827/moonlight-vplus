package com.limelight.binding.input.touch

import android.view.InputDevice
import android.view.MotionEvent
import com.limelight.containsStylusTool
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Optional two-finger middle-mouse drag for games.
 *
 * Single-finger aiming/tap-to-fire is handled by the existing absolute touch context.
 * Two-finger movement sends middle-button DOWN, relative mouse movement, then UP.
 * The complete two-finger sequence is consumed so a second recognizer cannot scroll,
 * right-click or leave the middle button held.
 */
internal class PcTouchGesture(
    private val movementThreshold: Float,
    private val sendMiddleButton: (Boolean) -> Unit,
    private val moveMouse: (Int, Int) -> Unit,
    private val cancelHostTouches: () -> Unit
) {
    private enum class State { IDLE, PENDING, DRAGGING, DRAINING }
    private var state = State.IDLE
    private var deviceId = 0
    private var downTime = 0L
    private var startX = 0f
    private var startY = 0f
    private var startSpan = 0f
    private var lastX = 0f
    private var lastY = 0f
    private var middleHeld = false

    fun handle(event: MotionEvent, enabled: Boolean): Boolean {
        if (state != State.IDLE) {
            if (event.deviceId != deviceId || event.downTime != downTime) return false
            if (!enabled || containsStylusTool(event.pointerCount, event::getToolType)) {
                release()
                state = State.DRAINING
            }
            return continueOwnedGesture(event)
        }

        if (!enabled || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) ||
            event.actionMasked != MotionEvent.ACTION_POINTER_DOWN || event.pointerCount != 2 ||
            containsStylusTool(event.pointerCount, event::getToolType)
        ) return false

        state = State.PENDING
        deviceId = event.deviceId
        downTime = event.downTime
        startX = (event.getX(0) + event.getX(1)) / 2f
        startY = (event.getY(0) + event.getY(1)) / 2f
        startSpan = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
        lastX = startX
        lastY = startY
        // A first finger can already have pressed left mouse. Release it before MMB.
        cancelHostTouches()
        return true
    }

    private fun continueOwnedGesture(event: MotionEvent): Boolean {
        when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                release()
                state = State.IDLE
            }
            MotionEvent.ACTION_POINTER_UP -> {
                release()
                state = State.DRAINING
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                release()
                state = State.DRAINING
            }
            MotionEvent.ACTION_MOVE -> {
                if (state == State.DRAINING) return true
                if (event.pointerCount != 2) {
                    release()
                    state = State.DRAINING
                    return true
                }
                val x = (event.getX(0) + event.getX(1)) / 2f
                val y = (event.getY(0) + event.getY(1)) / 2f
                if (state == State.PENDING) {
                    val translation = hypot(x - startX, y - startY)
                    val span = hypot(event.getX(0) - event.getX(1), event.getY(0) - event.getY(1))
                    // A pinch is not a drag and must not accidentally press the middle button.
                    if (abs(span - startSpan) > movementThreshold &&
                        abs(span - startSpan) > translation * 1.25f
                    ) {
                        state = State.DRAINING
                        return true
                    }
                    if (translation < movementThreshold) return true
                    sendMiddleButton(true)
                    middleHeld = true
                    state = State.DRAGGING
                    // Avoid a sudden cursor jump from the detection threshold.
                    lastX = x
                    lastY = y
                    return true
                }
                val dx = (x - lastX).roundToInt()
                val dy = (y - lastY).roundToInt()
                if (dx != 0 || dy != 0) {
                    moveMouse(dx, dy)
                    lastX = x
                    lastY = y
                }
            }
        }
        return true
    }

    private fun release() {
        if (middleHeld) {
            sendMiddleButton(false)
            middleHeld = false
        }
    }

    fun cancel() {
        release()
        state = State.IDLE
    }
}
