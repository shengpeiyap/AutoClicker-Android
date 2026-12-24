package io.github.shengpeiyap.autoclicker

import android.view.MotionEvent
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A finger's touch turned into an action, with when it went down and up (uptime). */
data class Recorded(val point: ClickPoint, val downAt: Long, val upAt: Long)

/** Sorts one-finger touches into tap, long press, swipe or drag. Movements become straight lines. */
class TouchClassifier(private val slop: Int) {
    private var active = false
    private var startX = 0f
    private var startY = 0f
    private var downAt = 0L
    private var movedAt = 0L // when the finger first left the start, 0 while it has not

    /** Returns the action once the finger lifts. A second finger discards the touch. */
    fun onTouch(event: MotionEvent): Recorded? {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                active = true
                startX = event.rawX
                startY = event.rawY
                downAt = event.eventTime
                movedAt = 0
            }
            MotionEvent.ACTION_MOVE -> if (active && movedAt == 0L && left(event)) movedAt = event.eventTime
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> active = false
            MotionEvent.ACTION_UP -> if (active) {
                active = false
                return Recorded(action(event), downAt, event.eventTime)
            }
        }
        return null
    }

    private fun left(event: MotionEvent) = hypot(event.rawX - startX, event.rawY - startY) > slop

    private fun coordinate(value: Float) = value.roundToInt().coerceAtLeast(0)

    private fun duration(millis: Long) = millis.coerceIn(MIN_HOLD_MS, MAX_HOLD_MS)

    private fun action(up: MotionEvent): ClickPoint {
        val point = ClickPoint(coordinate(startX), coordinate(startY))
        if (movedAt == 0L && left(up)) movedAt = downAt
        if (movedAt == 0L) {
            // Some games miss a press shorter than the usual tap.
            point.holdMs = duration(maxOf(up.eventTime - downAt, TAP_MS))
            return point
        }
        point.endX = coordinate(up.rawX)
        point.endY = coordinate(up.rawY)
        // Resting on the start before moving is a drag, moving straight away a swipe.
        if (movedAt - downAt >= LONG_PRESS_FROM_MS) {
            point.holdBeforeMs = duration(movedAt - downAt)
            point.holdMs = duration(up.eventTime - movedAt)
        } else {
            point.holdMs = duration(up.eventTime - downAt)
        }
        return point
    }
}
