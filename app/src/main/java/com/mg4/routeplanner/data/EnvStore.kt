package com.mg4.routeplanner.data

import android.content.Context
import android.content.SharedPreferences

/**
 * Environment variables / app configuration stored in SharedPreferences.
 * Injectable without rebuild; read live at plan time.
 */
object EnvStore {

    const val KEY_OCM_API_KEY = "OCM_API_KEY"
    const val KEY_OSRM_BASE_URL = "OSRM_BASE_URL"
    const val KEY_OCM_BASE_URL = "OCM_BASE_URL"

    const val DEFAULT_OSRM_BASE_URL = "https://router.project-osrm.org"
    const val DEFAULT_OCM_BASE_URL = "https://api.openchargemap.io"

    data class EnvVar(
        val key: String,
        val label: String,
        val hint: String,
        val default: String,
        val secret: Boolean = false,
    )

    val definitions: List<EnvVar> = listOf(
        EnvVar(
            key = KEY_OCM_API_KEY,
            label = "Open Charge Map API key",
            hint = "Free key: https://openchargemap.org/site/account — required for charger lookup",
            default = "",
            secret = true,
        ),
        EnvVar(
            key = KEY_OSRM_BASE_URL,
            label = "OSRM server",
            hint = "Routing engine base URL (no trailing slash)",
            default = DEFAULT_OSRM_BASE_URL,
        ),
        EnvVar(
            key = KEY_OCM_BASE_URL,
            label = "Open Charge Map server",
            hint = "OCM API base URL (no trailing slash)",
            default = DEFAULT_OCM_BASE_URL,
        ),
    )

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        if (::prefs.isInitialized) return
        prefs = context.getSharedPreferences("env", Context.MODE_PRIVATE)
    }

    fun get(key: String): String {
        val def = definitions.firstOrNull { it.key == key }?.default ?: ""
        val stored = prefs.getString(key, null)
        if (stored != null && stored.isNotBlank()) {
            // migrate legacy values (old openchargemap.org API host)
            if (key == KEY_OCM_BASE_URL && stored == "https://openchargemap.org") {
                return DEFAULT_OCM_BASE_URL
            }
            return stored
        }
        return def
    }

    fun set(key: String, value: String) {
        prefs.edit().putString(key, value.trim()).apply()
    }

    fun reset(key: String) {
        prefs.edit().remove(key).apply()
    }
}
