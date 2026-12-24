package com.dhakaflix.tv.data

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * Favorites / Watched store, all local (SharedPreferences).
 * - favorites: movie folder urls (long-press OK on a grid card toggles)
 * - watched: video urls played to >=90% -> green ✓ badge on their folder card
 */
object Library {
    private const val PREFS = "dhakaflix_library"

    private lateinit var prefs: SharedPreferences

    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
    }

    // ------------------------------------------------------------ favorites

    @Synchronized
    fun isFavorite(folderUrl: String): Boolean = favSet().contains(folderUrl)

    @Synchronized
    fun toggleFavorite(folderUrl: String): Boolean {
        val s = favSet().toMutableSet()
        val now = if (s.contains(folderUrl)) { s.remove(folderUrl); false } else { s.add(folderUrl); true }
        prefs.edit().putStringSet("favorites", s).apply()
        return now
    }

    @Synchronized
    fun favorites(): List<String> = favSet().toList()

    private fun favSet(): Set<String> =
        try { prefs.getStringSet("favorites", emptySet()) ?: emptySet() } catch (_: Throwable) { emptySet() }

    // ------------------------------------------------------------ watched

    @Synchronized
    fun setWatched(url: String) {
        val s = try {
            (prefs.getStringSet("watched", emptySet()) ?: emptySet()).toMutableSet()
        } catch (_: Throwable) { mutableSetOf() }
        s.add(url)
        // cap: keep only the newest 500 entries (json array of urls)
        try {
            val arr = JSONArray(s)
            val kept = HashSet<String>()
            for (i in (arr.length() - 500).coerceAtLeast(0) until arr.length()) kept.add(arr.getString(i))
            prefs.edit().putStringSet("watched", kept).apply()
        } catch (_: Throwable) {
            prefs.edit().putStringSet("watched", s).apply()
        }
    }

    /** Any watched video that lives under folderUrl (prefix match). */
    @Synchronized
    fun watchedForFolder(folderUrl: String): Boolean {
        if (folderUrl.isEmpty()) return false
        val s = try { prefs.getStringSet("watched", emptySet()) ?: emptySet() } catch (_: Throwable) { emptySet() }
        // trailing-slash guard: a bare prefix would make "/Movies/X" also
        // match videos of a sibling folder "/Movies/X2"
        val pfx = if (folderUrl.endsWith("/")) folderUrl else "$folderUrl/"
        return s.any { it.startsWith(pfx) }
    }

    // ------------------------------------------------------- resume positions
    // Premium: remember where each video was interrupted so the player can
    // reopen at the same spot. Stored as a JSON map url->ms, capped at 300.

    private fun resumeMap(): HashMap<String, Long> {
        val out = HashMap<String, Long>()
        try {
            val o = JSONObject(prefs.getString("resumes", "{}") ?: "{}")
            val keys = o.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                out[k] = o.getLong(k)
            }
        } catch (_: Throwable) {
        }
        return out
    }

    @Synchronized
    fun setResume(url: String, ms: Long) {
        if (url.isEmpty() || ms < 30_000L) return   // never resume at the first seconds
        try {
            val m = resumeMap()
            m[url] = ms
            // cap: drop the oldest entries by insertion order of the JSON
            while (m.size > 300) {
                val first = m.keys.firstOrNull() ?: break
                m.remove(first)
            }
            val o = JSONObject()
            for ((k, v) in m) o.put(k, v)
            prefs.edit().putString("resumes", o.toString()).apply()
        } catch (_: Throwable) {
        }
    }

    /** Saved position in ms, or 0 when none. */
    @Synchronized
    fun getResume(url: String): Long = try {
        resumeMap()[url] ?: 0L
    } catch (_: Throwable) { 0L }

    /** Position fully consumed (video ended): forget it. */
    @Synchronized
    fun clearResume(url: String) {
        try {
            val m = resumeMap()
            if (m.remove(url) != null) {
                val o = JSONObject()
                for ((k, v) in m) o.put(k, v)
                prefs.edit().putString("resumes", o.toString()).apply()
            }
        } catch (_: Throwable) {
        }
    }

    @Synchronized
    fun clearAll() {
        try {
            prefs.edit().clear().apply()
        } catch (_: Throwable) {
        }
    }
}
