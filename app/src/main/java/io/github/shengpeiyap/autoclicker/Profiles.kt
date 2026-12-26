package io.github.shengpeiyap.autoclicker

import android.content.Context
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Named sets of actions. The set being worked on stays where [PointStore] keeps it; while it
 * belongs to a profile, every change is copied into that profile.
 */
object ProfileStore {
    private fun all(context: Context) = try {
        JSONObject(PointStore.preferences(context).getString("profiles", "{}")!!)
    } catch (error: JSONException) {
        JSONObject()
    }

    fun names(context: Context): List<String> = all(context).keys().asSequence().sorted().toList()

    /** How many actions the profile holds. */
    fun size(context: Context, name: String) = try {
        JSONArray(all(context).getJSONObject(name).getString("points")).length()
    } catch (error: JSONException) {
        0
    }

    /** The profile the working set belongs to, or null while it has not been saved as one. */
    fun current(context: Context): String? = PointStore.preferences(context).getString("current", null)

    private fun setCurrent(context: Context, name: String?) {
        PointStore.preferences(context).edit().putString("current", name).apply()
    }

    private fun write(context: Context, profiles: JSONObject) {
        PointStore.preferences(context).edit().putString("profiles", profiles.toString()).apply()
    }

    /** Copies the working set into the current profile, if it has one. */
    fun update(context: Context) {
        current(context)?.let { put(context, it) }
    }

    private fun put(context: Context, name: String) {
        val working = PointStore.preferences(context)
        val profile = JSONObject()
            .put("points", working.getString("points", "[]"))
            .put("sequence", working.getBoolean("sequence", false))
            .put("stopType", PointStore.loadStopType(context))
            .put("stopValue", PointStore.loadStopValue(context).toDouble())
        write(context, all(context).put(name, profile))
    }

    /** Saves the working set under [name], which it belongs to from now on. */
    fun saveAs(context: Context, name: String) {
        setCurrent(context, name)
        put(context, name)
    }

    /** Leaves the working set as it is but stops copying changes into a profile. */
    fun detach(context: Context) = setCurrent(context, null)

    /** Makes the named profile the working set. */
    fun open(context: Context, name: String) {
        val profile = all(context).optJSONObject(name) ?: return
        PointStore.preferences(context).edit()
            .putString("points", profile.optString("points", "[]"))
            .putBoolean("sequence", profile.optBoolean("sequence", false))
            .putInt("stopType", profile.optInt("stopType", STOP_NEVER))
            .putFloat("stopValue", profile.optDouble("stopValue", 10.0).toFloat())
            .putString("current", name)
            .apply()
    }

    private const val UNSAVED = "未保存的动作"
    private const val MOST_ACTIONS = 500

    /** Every profile (and unsaved actions) as the text of a file, or null if there is nothing. */
    fun export(context: Context): String? {
        val profiles = JSONObject()
        fun add(name: String, points: String, sequence: Boolean, stopType: Int, stopValue: Double) {
            profiles.put(name, JSONObject().put("points", JSONArray(points)).put("sequence", sequence)
                .put("stopType", stopType).put("stopValue", stopValue))
        }
        val saved = all(context)
        for (name in names(context)) {
            val item = saved.getJSONObject(name)
            add(name, item.optString("points", "[]"), item.optBoolean("sequence"),
                item.optInt("stopType", STOP_NEVER), item.optDouble("stopValue", 10.0))
        }
        val working = PointStore.load(context)
        if (current(context) == null && working.isNotEmpty()) {
            add(free(profiles, UNSAVED), PointStore.preferences(context).getString("points", "[]")!!,
                PointStore.loadSequence(context), PointStore.loadStopType(context),
                PointStore.loadStopValue(context).toDouble())
        }
        if (profiles.length() == 0) return null
        return JSONObject().put("app", "AutoClicker").put("version", 1).put("profiles", profiles).toString(2)
    }

    private fun free(profiles: JSONObject, name: String): String {
        var candidate = name
        var number = 2
        while (profiles.has(candidate)) candidate = "$name (${number++})"
        return candidate
    }

    /**
     * Adds the profiles of an exported file, never over an existing one, and returns how many.
     * Throws [JSONException] on anything else, leaving the saved profiles as they were.
     */
    fun import(context: Context, text: String): Int {
        val file = JSONObject(text)
        if (file.optString("app") != "AutoClicker") throw JSONException("not an AutoClicker file")
        val incoming = file.getJSONObject("profiles")
        val profiles = all(context)
        var added = 0
        for (name in incoming.keys()) {
            val item = incoming.getJSONObject(name)
            val points = item.getJSONArray("points")
            if (points.length() > MOST_ACTIONS) throw JSONException("too many actions")
            // Through decode and back, so only well-formed actions are stored.
            val clean = PointStore.encode(PointStore.decode(points)).toString()
            val entry = JSONObject().put("points", clean).put("sequence", item.optBoolean("sequence"))
                .put("stopType", item.optInt("stopType", STOP_NEVER).coerceIn(STOP_NEVER, STOP_AFTER_ROUNDS))
                .put("stopValue", item.optDouble("stopValue", 10.0).coerceIn(0.1, 100_000.0))
            val wanted = name.trim().take(40).ifEmpty { "导入的方案" }
            val existing = profiles.optJSONObject(wanted)
            // The same file imported twice should not pile up copies.
            if (existing != null && existing.toString() == entry.toString()) continue
            profiles.put(free(profiles, wanted), entry)
            added++
        }
        write(context, profiles)
        return added
    }

    fun delete(context: Context, name: String) {
        if (current(context) == name) detach(context)
        write(context, all(context).apply { remove(name) })
    }
}
