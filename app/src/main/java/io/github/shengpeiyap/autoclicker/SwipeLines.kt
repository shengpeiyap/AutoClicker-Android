package io.github.shengpeiyap.autoclicker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Full-screen, touch-through drawing of the arrows of every swipe and pinch. */
class SwipeLines(context: Context, private val points: List<ClickPoint>) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 179, 38, 30)
        strokeWidth = 4 * density
        strokeCap = Paint.Cap.ROUND
    }
    private val origin = IntArray(2)

    /** Screen coordinates. */
    private fun arrow(canvas: Canvas, startX: Float, startY: Float, endX: Float, endY: Float) {
        val fromX = startX - origin[0]
        val fromY = startY - origin[1]
        val toX = endX - origin[0]
        val toY = endY - origin[1]
        canvas.drawLine(fromX, fromY, toX, toY, paint)
        // Arrow head just short of the end, so a marker there does not hide it.
        val angle = atan2(toY - fromY, toX - fromX)
        val tipX = toX - 26 * density * cos(angle)
        val tipY = toY - 26 * density * sin(angle)
        for (side in listOf(-0.5f, 0.5f)) {
            canvas.drawLine(
                tipX, tipY,
                tipX - 14 * density * cos(angle + side), tipY - 14 * density * sin(angle + side),
                paint,
            )
        }
    }

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(origin)
        for (point in points) {
            if (point.isPinch) {
                val fingers = point.pinchFingers()
                for ((from, to) in fingers) arrow(canvas, from.x, from.y, to.x, to.y)
                // The second finger has no marker of its own: show where it is.
                val (from, to) = fingers[1]
                val outer = if (point.zoom < 0) from else to
                canvas.drawCircle(outer.x - origin[0], outer.y - origin[1], 8 * density, paint)
            } else if (point.isSwipe) {
                val route = point.route
                for (i in 0 until route.size - 2) {
                    canvas.drawLine(
                        (route[i].x - origin[0]).toFloat(), (route[i].y - origin[1]).toFloat(),
                        (route[i + 1].x - origin[0]).toFloat(), (route[i + 1].y - origin[1]).toFloat(), paint,
                    )
                }
                // The arrow sits on the last stretch.
                val from = route[route.size - 2]
                val to = route.last()
                arrow(canvas, from.x.toFloat(), from.y.toFloat(), to.x.toFloat(), to.y.toFloat())
            }
        }
    }
}
