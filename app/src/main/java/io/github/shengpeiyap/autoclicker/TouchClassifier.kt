package io.github.shengpeiyap.autoclicker

import android.graphics.Point
import android.view.MotionEvent
import kotlin.math.hypot
import kotlin.math.roundToInt

/** A finger's touch turned into an action, with when it went down and up (uptime). */
data class Recorded(val point: ClickPoint, val downAt: Long, val upAt: Long)

private const val SPACING = 8f // pixels between the points kept of a line
private const val MOST_POINTS = 300

/**
 * Sorts one-finger touches into tap, long press, swipe, drag or drawn line. A movement that
 * bends (or any movement, with [keepLine]) keeps its whole line.
 */
class TouchClassifier(private val slop: Int, private val keepLine: Boolean = false) {
    private var active = false
    private var startX = 0f
    private var startY = 0f
    private var downAt = 0L
    private var movedAt = 0L // when the finger first left the start, 0 while it has not
    private val line = mutableListOf<Point>()

    /** Returns the action once the finger lifts. A second finger discards the touch. */
    fun onTouch(event: MotionEvent): Recorded? {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                active = true
                startX = event.rawX
                startY = event.rawY
                downAt = event.eventTime
                movedAt = 0
                line.clear()
                line.add(Point(coordinate(startX), coordinate(startY)))
            }
            MotionEvent.ACTION_MOVE -> if (active) {
                // Android batches fast movements: the in-between positions are in the history.
                val offsetX = event.rawX - event.x
                val offsetY = event.rawY - event.y
                for (i in 0 until event.historySize) {
                    follow(event.getHistoricalX(i) + offsetX, event.getHistoricalY(i) + offsetY,
                        event.getHistoricalEventTime(i))
                }
                follow(event.rawX, event.rawY, event.eventTime)
            }
            MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_CANCEL -> active = false
            MotionEvent.ACTION_UP -> if (active) {
                active = false
                return Recorded(action(event), downAt, event.eventTime)
            }
        }
        return null
    }

    private fun follow(x: Float, y: Float, time: Long) {
        if (movedAt == 0L) {
            if (hypot(x - startX, y - startY) <= slop) return
            movedAt = time
        }
        val last = line.last()
        if (hypot(x - last.x, y - last.y) >= SPACING) line.add(Point(coordinate(x), coordinate(y)))
    }

    private fun coordinate(value: Float) = value.roundToInt().coerceAtLeast(0)

    private fun duration(millis: Long) = millis.coerceIn(MIN_HOLD_MS, MAX_HOLD_MS)

    private fun action(up: MotionEvent): ClickPoint {
        val point = ClickPoint(coordinate(startX), coordinate(startY))
        if (movedAt == 0L && hypot(up.rawX - startX, up.rawY - startY) > slop) movedAt = downAt
        if (movedAt == 0L) {
            // Some games miss a press shorter than the usual tap.
            point.holdMs = duration(maxOf(up.eventTime - downAt, TAP_MS))
            return point
        }
        val end = Point(coordinate(up.rawX), coordinate(up.rawY))
        point.endX = end.x
        point.endY = end.y
        if (line.last() != end) line.add(end)
        if (keepLine || bends()) point.path = thinned()
        // Resting on the start before moving is a drag, moving straight away a swipe.
        if (movedAt - downAt >= LONG_PRESS_FROM_MS) {
            point.holdBeforeMs = duration(movedAt - downAt)
            point.holdMs = duration(up.eventTime - movedAt)
        } else {
            point.holdMs = duration(up.eventTime - downAt)
        }
        return point
    }

    /** Whether the line strays from the straight way between its two ends. */
    private fun bends(): Boolean {
        val from = line.first()
        val to = line.last()
        val dx = (to.x - from.x).toFloat()
        val dy = (to.y - from.y).toFloat()
        val length = hypot(dx, dy)
        return line.any {
            val px = (it.x - from.x).toFloat()
            val py = (it.y - from.y).toFloat()
            // Distance to the segment, so going out and back counts as bending too.
            val along = if (length == 0f) 0f else ((px * dx + py * dy) / (length * length)).coerceIn(0f, 1f)
            hypot(px - along * dx, py - along * dy) > 2 * slop
        }
    }

    private fun thinned(): List<Point> {
        if (line.size <= MOST_POINTS) return line.toList()
        val step = (line.size - 1).toFloat() / (MOST_POINTS - 1)
        return List(MOST_POINTS) { line[(it * step).roundToInt()] }
    }
}
