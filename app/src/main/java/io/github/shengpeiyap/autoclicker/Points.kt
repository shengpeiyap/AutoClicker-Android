package io.github.shengpeiyap.autoclicker

import android.content.Context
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

const val MIN_INTERVAL_MS = 100L
const val MAX_INTERVAL_MS = 24 * 60 * 60 * 1000L
const val TAP_MS = 50L
const val SWIPE_MS = 300L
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
