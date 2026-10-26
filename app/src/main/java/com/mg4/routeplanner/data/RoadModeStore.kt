package com.mg4.routeplanner.data

import android.content.Context
import android.content.SharedPreferences
import com.mg4.routeplanner.route.RoadMode

/**
 * Persists the selected road mode (R2). The UI writes on change and both the
 * phone and the background re-plan read the stored value, so the choice
 * survives restarts and process death. The codec and default are pure so the
 * JVM suite can pin them without an Android Context.
 */
class RoadModeStore(context: Context) {

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    var roadMode: RoadMode
        get() = parse(prefs.getString(KEY, null))
        set(value) {
            prefs.edit().putString(KEY, value.name).apply()
        }

    companion object {
        const val PREFS = "road_mode"
        const val KEY = "mode"
        val DEFAULT: RoadMode = RoadMode.BOTH

        /** user-facing labels, in selector order */
        val LABELS: Map<RoadMode, String> = mapOf(
            RoadMode.BOTH to "Both",
            RoadMode.HIGHWAY to "Highway",
            RoadMode.NORMAL to "Normal",
        )

        fun parse(raw: String?): RoadMode =
            runCatching { if (raw == null) DEFAULT else RoadMode.valueOf(raw) }
                .getOrDefault(DEFAULT)

        fun label(mode: RoadMode): String = LABELS.getValue(mode)

        /** fallback notice, null when the plan used the requested mode */
        fun notice(requested: RoadMode, used: RoadMode): String? =
            if (requested == used) {
                null
            } else {
                "${label(requested)} unavailable — fastest route instead"
            }
    }
}
