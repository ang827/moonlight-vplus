package com.limelight.binding.input.touch

import android.view.InputDevice
import android.view.MotionEvent
import com.limelight.containsStylusTool
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

/**
 * Opt-in, trackpad-only PC gestures. Claims a gesture at the second touch and
 * drains the complete sequence so the existing two-finger scroll/right-click
 * recognizers cannot also send input to the host.
 *
 * Two fingers: pan -> middle-button drag; pinch -> high-resolution wheel.
 * Three fingers: pan -> Shift + middle-button drag.
 */
internal class PcTouchGesture(
    private val slop: Float,
    private val sendMiddleButton: (Boolean) -> Unit,
    private val sendShift: (Boolean) -> Unit,
    private val moveMouse: (Int, Int) -> Unit,
    private val scrollWheel: (Int) -> Unit,
    private val cancelHostTouches: () -> Unit
) {
    private enum class State { IDLE, PENDING, MIDDLE_DRAG, SHIFT_MIDDLE_DRAG, PINCH }
    private var state = State.IDLE
    private var downTime = 0L
    private var deviceId = 0
    private var anchorX = 0f
    private var anchorY = 0f
    private var anchorSpan = 0f
    private var wheelRemainder = 0f
    private var shiftHeld = false
    private var draining = false
    private var startX = 0f
    private var startY = 0f
    private var startSpan = 0f
    private var middleHeld = false

    /** Return true when the gesture belongs to this recognizer. */
    fun handle(event: MotionEvent, enabled: Boolean): Boolean {
        if (state != State.IDLE) {
            if (event.deviceId != deviceId || event.downTime != downTime) return false
            if (!enabled || containsStylusTool(event.pointerCount, event::getToolType)) {
                release()
                draining = true
                // Consume the rest of the canceled gesture to avoid stray clicks.
                if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) reset()
                return true
            }
            return continueGesture(event)
        }
        if (!enabled || !event.isFromSource(InputDevice.SOURCE_TOUCHSCREEN) ||
            event.actionMasked != MotionEvent.ACTION_POINTER_DOWN || event.pointerCount != 2 ||
            containsStylusTool(event.pointerCount, event::getToolType)) return false

        state = State.PENDING
        downTime = event.downTime
        deviceId = event.deviceId
        anchorX = centerX(event)
        anchorY = centerY(event)
        anchorSpan = span(event)
        wheelRemainder = 0f
        startX = anchorX
        startY = anchorY
        startSpan = anchorSpan
        draining = false
        cancelHostTouches()
        return true
    }

    private fun continueGesture(event: MotionEvent): Boolean {
        if (draining) {
            if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) reset()
            return true
        }
        when (event.actionMasked) {
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                release()
                reset()
            }
            MotionEvent.ACTION_POINTER_UP -> {
                // Do not return to normal one-finger routing until the last finger lifts.
                release()
                draining = true
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (event.pointerCount == 3 && state == State.PENDING) {
                    anchorX = centerX(event)
                    anchorY = centerY(event)
                    anchorSpan = span(event)
                    startX = anchorX
                    startY = anchorY
                    startSpan = anchorSpan
                } else {
                    release()
                    draining = true
                }
            }
            MotionEvent.ACTION_MOVE -> {
                if (event.pointerCount !in 2..3 || (state == State.MIDDLE_DRAG && event.pointerCount == 3) ||
                    (state == State.PINCH && event.pointerCount == 3)) {
                    release()
                    draining = true
                    return true
                }
                val x = centerX(event)
                val y = centerY(event)
                val dx = x - anchorX
                val dy = y - anchorY
                val newSpan = span(event)
                val deltaSpan = newSpan - anchorSpan

                if (state == State.PENDING) {
                    val translation = hypot(x - startX, y - startY)
                    val pinchMovement = abs(newSpan - startSpan)
                    if (translation < slop && pinchMovement < slop) {
                        anchorX = x
                        anchorY = y
                        anchorSpan = newSpan
                        return true
                    }
                    state = when {
                        event.pointerCount == 3 -> State.SHIFT_MIDDLE_DRAG
                        pinchMovement > translation * 1.25f -> State.PINCH
                        else -> State.MIDDLE_DRAG
                    }
                    when (state) {
                        State.MIDDLE_DRAG -> pressMiddle()
                        State.SHIFT_MIDDLE_DRAG -> {
                            sendShift(true)
                            shiftHeld = true
                            pressMiddle()
                        }
                        else -> Unit
                    }
                }
                when (state) {
                    State.PINCH -> {
                        wheelRemainder += deltaSpan * 2f
                        val whole = wheelRemainder.toInt()
                        if (whole != 0) {
                            scrollWheel(whole)
                            wheelRemainder -= whole
                        }
                    }
                    State.MIDDLE_DRAG, State.SHIFT_MIDDLE_DRAG -> {
                        val mx = dx.roundToInt()
                        val my = dy.roundToInt()
                        if (mx != 0 || my != 0) moveMouse(mx, my)
                    }
                    else -> Unit
                }
                anchorX = x
                anchorY = y
                anchorSpan = newSpan
            }
        }
        return true
    }

    private fun pressMiddle() {
        if (!middleHeld) {
            sendMiddleButton(true)
            middleHeld = true
        }
    }

    private fun release() {
        if (middleHeld) {
            sendMiddleButton(false)
            middleHeld = false
        }
        if (shiftHeld) {
            sendShift(false)
            shiftHeld = false
        }
        // PENDING is deliberately retained so the tail cannot cause a click.
        if (state != State.IDLE) state = State.PENDING
    }

    fun cancel() {
        release()
        reset()
    }

    private fun reset() {
        state = State.IDLE
        wheelRemainder = 0f
        draining = false
    }

    private fun centerX(e: MotionEvent): Float =
        (0 until e.pointerCount).sumOf { e.getX(it).toDouble() }.toFloat() / e.pointerCount

    private fun centerY(e: MotionEvent): Float =
        (0 until e.pointerCount).sumOf { e.getY(it).toDouble() }.toFloat() / e.pointerCount

    private fun span(e: MotionEvent): Float {
        if (e.pointerCount < 2) return 0f
        return hypot(e.getX(0) - e.getX(1), e.getY(0) - e.getY(1))
    }
}
