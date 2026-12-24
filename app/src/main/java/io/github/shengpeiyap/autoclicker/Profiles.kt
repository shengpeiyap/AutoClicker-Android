package io.github.shengpeiyap.autoclicker

import android.content.Context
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
        org.json.JSONArray(all(context).getJSONObject(name).getString("points")).length()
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
            .putString("current", name)
            .apply()
    }

    fun delete(context: Context, name: String) {
        if (current(context) == name) detach(context)
        write(context, all(context).apply { remove(name) })
    }
}
