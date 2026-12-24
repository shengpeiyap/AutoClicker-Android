package io.github.shengpeiyap.autoclicker

import android.content.Context
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * One repeated action, in screen pixels: a tap or long press at (x, y),
 * or a swipe from there to (endX, endY).
 */
data class ClickPoint(
    var x: Int,
    var y: Int,
    var intervalMs: Long = 1000,
    var holdMs: Long = TAP_MS, // how long the finger stays down, or how long a swipe takes
    var endX: Int? = null,
    var endY: Int? = null,
    var holdBeforeMs: Long = 0, // swipes only: press the start this long, then drag
) {
    val isSwipe get() = endX != null && endY != null
}

/** What the user picks; stored only through the fields of [ClickPoint]. */
enum class ActionType(val label: String, val icon: Int) {
    TAP("单击", R.drawable.ic_tap),
    LONG_PRESS("长按", R.drawable.ic_long_press),
    SWIPE("滑动", R.drawable.ic_swipe),
    DRAG("拖拽", R.drawable.ic_drag); // long press the start, then move

    val moves get() = this == SWIPE || this == DRAG
    val defaultHoldMs get() = when (this) {
        TAP -> TAP_MS
        LONG_PRESS -> LONG_PRESS_MS
        SWIPE -> SWIPE_MS
        DRAG -> DRAG_MOVE_MS
    }
    val defaultHoldBeforeMs get() = if (this == DRAG) DRAG_HOLD_MS else 0L

    companion object {
        /** Dragging needs a finger that stays down between two gestures: Android 8. */
        val available get() = values().filter { it != DRAG || Build.VERSION.SDK_INT >= 26 }
    }
}

val ClickPoint.type
    get() = when {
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
    private fun preferences(context: Context) =
        context.getSharedPreferences("points", Context.MODE_PRIVATE)

    /** True: run the actions in order, round after round. False: each on its own timer. */
    fun loadSequence(context: Context) = preferences(context).getBoolean("sequence", false)

    fun saveSequence(context: Context, sequence: Boolean) {
        preferences(context).edit().putBoolean("sequence", sequence).apply()
    }

    fun load(context: Context): MutableList<ClickPoint> = try {
        val array = JSONArray(preferences(context).getString("points", "[]"))
        MutableList(array.length()) {
            val item = array.getJSONObject(it)
            val swipe = item.has("endX") && item.has("endY")
            ClickPoint(
                item.getInt("x"), item.getInt("y"),
                item.getLong("interval").coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS),
                // Points saved by 0.1.0 have no "hold".
                item.optLong("hold", TAP_MS).coerceIn(MIN_HOLD_MS, MAX_HOLD_MS),
                if (swipe) item.getInt("endX") else null,
                if (swipe) item.getInt("endY") else null,
                item.optLong("before", 0).coerceIn(0, MAX_HOLD_MS),
            )
        }
    } catch (error: org.json.JSONException) {
        mutableListOf()
    }

    fun save(context: Context, points: List<ClickPoint>) {
        val array = JSONArray()
        points.forEach {
            val item = JSONObject().put("x", it.x).put("y", it.y)
                .put("interval", it.intervalMs).put("hold", it.holdMs)
            if (it.isSwipe) item.put("endX", it.endX).put("endY", it.endY).put("before", it.holdBeforeMs)
            array.put(item)
        }
        preferences(context).edit().putString("points", array.toString()).apply()
    }
}
