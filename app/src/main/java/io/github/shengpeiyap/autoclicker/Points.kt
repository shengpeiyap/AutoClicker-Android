package io.github.shengpeiyap.autoclicker

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** One tap target, in screen pixels. */
data class ClickPoint(var x: Int, var y: Int, var intervalMs: Long = 1000)

const val MIN_INTERVAL_MS = 100L
const val MAX_INTERVAL_MS = 24 * 60 * 60 * 1000L

/** Points are saved after every change and restored the next time. */
object PointStore {
    private fun preferences(context: Context) =
        context.getSharedPreferences("points", Context.MODE_PRIVATE)

    fun load(context: Context): MutableList<ClickPoint> = try {
        val array = JSONArray(preferences(context).getString("points", "[]"))
        MutableList(array.length()) {
            val item = array.getJSONObject(it)
            ClickPoint(
                item.getInt("x"), item.getInt("y"),
                item.getLong("interval").coerceIn(MIN_INTERVAL_MS, MAX_INTERVAL_MS),
            )
        }
    } catch (error: org.json.JSONException) {
        mutableListOf()
    }

    fun save(context: Context, points: List<ClickPoint>) {
        val array = JSONArray()
        points.forEach {
            array.put(JSONObject().put("x", it.x).put("y", it.y).put("interval", it.intervalMs))
        }
        preferences(context).edit().putString("points", array.toString()).apply()
    }
}
