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

    // ------------------------------------------------ premium player settings
    // Persisted so the player comes back exactly as the user left it.

    /** Index into PlayerActivity's EQ preset table; -1 = equalizer off. */
    var eqPreset: Int
        get() = prefs.getInt("eq_preset", -1)
        set(v) = prefs.edit().putInt("eq_preset", v).apply()

    /** Software volume boost in percent: 100 (normal), 150 or 200. */
    var volBoost: Int
        get() = prefs.getInt("vol_boost", 100)
        set(v) = prefs.edit().putInt("vol_boost", v).apply()

    /** Repeat mode: 0 off, 1 repeat current video, 2 loop the folder. */
    var repeatMode: Int
        get() = prefs.getInt("repeat_mode", 0)
        set(v) = prefs.edit().putInt("repeat_mode", v).apply()

    /** Auto-play the next video in the folder when one ends. */
    var autoNext: Boolean
        get() = prefs.getBoolean("auto_next", true)
        set(v) = prefs.edit().putBoolean("auto_next", v).apply()

    /** Remember the playback position per video and resume on reopen. */
    var resumeEnabled: Boolean
        get() = prefs.getBoolean("resume_enabled", true)
        set(v) = prefs.edit().putBoolean("resume_enabled", v).apply()

    /** Subtitle text size index: 0 Small, 1 Normal, 2 Large, 3 Huge. */
    var subSizeIdx: Int
        get() = prefs.getInt("sub_size_idx", 1)
        set(v) = prefs.edit().putInt("sub_size_idx", v).apply()
}
