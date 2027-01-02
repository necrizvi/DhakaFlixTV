package com.dhakaflix.tv.data

import android.content.Context
import android.content.SharedPreferences

/** Small settings store, all local. */
object Settings {
    private const val PREFS = "dhakaflix"
    const val DEFAULT_HOME_URL = "http://172.16.50.4/"

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        // obsolete resume-position store from removed Continue Watching: wipe it
        try { context.getSharedPreferences("dhakaflix_resume", Context.MODE_PRIVATE).edit().clear().commit() } catch (_: Throwable) {}
    }

    var homeUrl: String
        get() = prefs.getString("home_url", DEFAULT_HOME_URL) ?: DEFAULT_HOME_URL
        set(v) = prefs.edit().putString("home_url", v).apply()

    fun resetHomeUrl() {
        prefs.edit().putString("home_url", DEFAULT_HOME_URL).apply()
    }

    var showNonVideo: Boolean
        get() = prefs.getBoolean("show_non_video", false)
        set(v) = prefs.edit().putBoolean("show_non_video", v).apply()
}
