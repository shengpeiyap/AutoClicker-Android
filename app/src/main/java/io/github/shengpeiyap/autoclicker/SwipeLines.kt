package io.github.shengpeiyap.autoclicker

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.view.View
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.sin

/** Full-screen, touch-through drawing of an arrow for every swipe. */
class SwipeLines(context: Context, private val points: List<ClickPoint>) : View(context) {
    private val density = resources.displayMetrics.density
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Color.argb(200, 179, 38, 30)
        strokeWidth = 4 * density
        strokeCap = Paint.Cap.ROUND
    }
    private val origin = IntArray(2)

    override fun onDraw(canvas: Canvas) {
        getLocationOnScreen(origin)
        for (point in points) {
            val endX = point.endX ?: continue
            val endY = point.endY ?: continue
            val fromX = (point.x - origin[0]).toFloat()
            val fromY = (point.y - origin[1]).toFloat()
            val toX = (endX - origin[0]).toFloat()
            val toY = (endY - origin[1]).toFloat()
            canvas.drawLine(fromX, fromY, toX, toY, paint)
            // Arrow head just outside the end marker, pointing in the swipe direction.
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
    }
}
