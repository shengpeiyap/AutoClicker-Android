package io.github.shengpeiyap.autoclicker

import android.content.Context
import android.graphics.Point
import android.graphics.PointF
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * One repeated action, in screen pixels: a tap or long press at (x, y),
 * a swipe from there to (endX, endY) (along [path] when drawn), or a pinch centred on (x, y) with one
 * finger at (endX, endY) and the other mirrored across the centre.
 */
data class ClickPoint(
    var x: Int,
    var y: Int,
    var intervalMs: Long = 1000,
    var holdMs: Long = TAP_MS, // how long the finger stays down, or how long a swipe takes
    var endX: Int? = null,
    var endY: Int? = null,
    var holdBeforeMs: Long = 0, // swipes only: press the start this long, then drag
    var zoom: Int = 0, // pinches only: -1 fingers move together, 1 apart
    var path: List<Point>? = null, // drawn movements only: from (x, y) to (endX, endY)
) {
    val hasEnd get() = endX != null && endY != null
    val isPinch get() = hasEnd && zoom != 0
    val isSwipe get() = hasEnd && zoom == 0
    val isDrawn get() = isSwipe && path != null

    /** Every point the finger of a swipe passes. */
    val route get() = path ?: listOf(Point(x, y), Point(endX!!, endY!!))

    /** Moves a drawn action as a whole, keeping it on the screen's positive side. */
    fun shift(dx: Int, dy: Int) {
        val route = path ?: return
        val moveX = maxOf(dx, -route.minOf { it.x })
        val moveY = maxOf(dy, -route.minOf { it.y })
        path = route.map { Point(it.x + moveX, it.y + moveY) }
        x += moveX
        y += moveY
        endX = endX!! + moveX
        endY = endY!! + moveY
    }

    /** Where each of the two fingers of a pinch starts and finishes. */
    fun pinchFingers(): List<Pair<PointF, PointF>> {
        val dx = endX!! - x
        val dy = endY!! - y
        return listOf(1, -1).map { side ->
            val outer = PointF((x + side * dx).toFloat(), (y + side * dy).toFloat())
            val inner = PointF(x + side * dx * PINCH_INNER, y + side * dy * PINCH_INNER)
            if (zoom < 0) outer to inner else inner to outer
        }
    }
}

const val PINCH_INNER = 0.2f // the fingers never meet: this far from the centre
const val PINCH_MS = 500L

// When to stop by itself.
const val STOP_NEVER = 0
const val STOP_AFTER_MINUTES = 1
const val STOP_AFTER_ROUNDS = 2

/** What the user picks; stored only through the fields of [ClickPoint]. */
enum class ActionType(val label: String, val icon: Int) {
    TAP("单击", R.drawable.ic_tap),
    LONG_PRESS("长按", R.drawable.ic_long_press),
    SWIPE("滑动", R.drawable.ic_swipe),
    DRAG("拖拽", R.drawable.ic_drag), // long press the start, then move
    DRAW("画线", R.drawable.ic_draw), // follow a hand-drawn line
    ZOOM_OUT("缩小", R.drawable.ic_zoom_out),
    ZOOM_IN("放大", R.drawable.ic_zoom_in);

    val moves get() = this == SWIPE || this == DRAG || this == DRAW
    val zoom get() = when (this) {
        ZOOM_OUT -> -1
        ZOOM_IN -> 1
        else -> 0
    }
    val defaultHoldMs get() = when (this) {
        TAP -> TAP_MS
        LONG_PRESS -> LONG_PRESS_MS
        SWIPE, DRAW -> SWIPE_MS
        DRAG -> DRAG_MOVE_MS
        ZOOM_OUT, ZOOM_IN -> PINCH_MS
    }
    val defaultHoldBeforeMs get() = if (this == DRAG) DRAG_HOLD_MS else 0L

    companion object {
        /** Dragging needs a finger that stays down between two gestures: Android 8. */
        val available get() = values().filter { it != DRAG || Build.VERSION.SDK_INT >= 26 }
    }
}

val ClickPoint.type
    get() = when {
        isPinch -> if (zoom < 0) ActionType.ZOOM_OUT else ActionType.ZOOM_IN
        isDrawn -> ActionType.DRAW
        isSwipe -> if (holdBeforeMs > 0) ActionType.DRAG else ActionType.SWIPE
        holdMs >= LONG_PRESS_FROM_MS -> ActionType.LONG_PRESS
        else -> ActionType.TAP
    }

const val MIN_INTERVAL_MS = 100L
const val MAX_INTERVAL_MS = 24 * 60 * 60 * 1000L
const val TAP_MS = 50L
const val SWIPE_MS = 300L
const val LONG_PRESS_MS = 1000L
const val LONG_PRESS_FROM_MS = 500L // Android calls a press this long a long press
const val DRAG_HOLD_MS = 800L
const val DRAG_MOVE_MS = 500L
const val MIN_HOLD_MS = 10L
const val MAX_HOLD_MS = 60_000L // the longest gesture Android accepts

/** Points are saved after every change and restored the next time. */
object PointStore {
    internal fun preferences(context: Context) =
        context.getSharedPreferences("points", Context.MODE_PRIVATE)

    /** True: run the actions in order, round after round. False: each on its own timer. */
    fun loadSequence(context: Context) = preferences(context).getBoolean("sequence", false)

    fun saveSequence(context: Context, sequence: Boolean) {
        preferences(context).edit().putBoolean("sequence", sequence).apply()
        ProfileStore.update(context)
    }

    fun loadStopType(context: Context) =
        preferences(context).getInt("stopType", STOP_NEVER).coerceIn(STOP_NEVER, STOP_AFTER_ROUNDS)

    fun loadStopValue(context: Context) = preferences(context).getFloat("stopValue", 10f)

    fun saveStop(context: Context, type: Int, value: Float) {
        preferences(context).edit().putInt("stopType", type).putFloat("stopValue", value).apply()
        ProfileStore.update(context)
    }

    fun load(context: Context): MutableList<ClickPoint> = try {
        decode(JSONArray(preferences(context).getString("points", "[]")))
    } catch (error: org.json.JSONException) {
        mutableListOf()
    }

    /** Throws [org.json.JSONException] when an entry is not an action. */
    fun decode(array: JSONArray): MutableList<ClickPoint> = MutableList(array.length()) {
        val item = array.getJSONObject(it)
        val hasEnd = item.has("endX") && item.has("endY")
        // Imported files may hold anything; a gesture cannot use negative positions.
        fun coordinate(value: Int) = value.coerceIn(0, 20_000)
        ClickPoint(
            coordinate(item.getInt("x")), coordinate(item.getInt("y")),
            item.getLong("interval").coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS),
            // Points saved by 0.1.0 have no "hold".
            item.optLong("hold", TAP_MS).coerceIn(MIN_HOLD_MS, MAX_HOLD_MS),
            if (hasEnd) coordinate(item.getInt("endX")) else null,
            if (hasEnd) coordinate(item.getInt("endY")) else null,
            item.optLong("before", 0).coerceIn(0, MAX_HOLD_MS),
            item.optInt("zoom", 0).coerceIn(-1, 1),
            item.optJSONArray("path")?.let { flat ->
                List(flat.length() / 2) { i ->
                    Point(coordinate(flat.getInt(2 * i)), coordinate(flat.getInt(2 * i + 1)))
                }
            }?.takeIf { route -> route.size >= 2 && hasEnd },
        )
    }

    fun save(context: Context, points: List<ClickPoint>) {
        val array = encode(points)
        preferences(context).edit().putString("points", array.toString()).apply()
        ProfileStore.update(context)
    }

    fun encode(points: List<ClickPoint>): JSONArray {
        val array = JSONArray()
        points.forEach {
            val item = JSONObject().put("x", it.x).put("y", it.y)
                .put("interval", it.intervalMs).put("hold", it.holdMs)
            if (it.hasEnd) {
                item.put("endX", it.endX).put("endY", it.endY)
                    .put("before", it.holdBeforeMs).put("zoom", it.zoom)
            }
            it.path?.let { route ->
                val flat = JSONArray()
                route.forEach { point -> flat.put(point.x).put(point.y) }
                item.put("path", flat)
            }
            array.put(item)
        }
        return array
    }
}
