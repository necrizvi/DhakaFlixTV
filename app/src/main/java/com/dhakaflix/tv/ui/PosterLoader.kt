package com.dhakaflix.tv.ui

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.view.View
import android.widget.ImageView
import coil.load
import com.dhakaflix.tv.data.Entry
import com.dhakaflix.tv.data.EntryKind
import com.dhakaflix.tv.data.Listing
import com.dhakaflix.tv.data.Parsers
import com.dhakaflix.tv.data.Repo
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import java.lang.ref.WeakReference
import java.util.concurrent.ConcurrentHashMap

/**
 * Resolves the poster (first image file) of a movie folder by loading its
 * listing straight from the server, then displays it with Coil.
 *
 * ZERO-CACHE build: nothing is retained between binds — no poster map, no
 * prefs persistence, no TTL table. Every bind (re-)fetches the folder listing
 * from the server and every image is streamed directly from the server
 * (Coil memory/disk policies are DISABLED app-wide in FlixApp). What remains
 * is coordination, not storage:
 *
 * - bind-time: tags the ImageView and clears it first, so a recycled view
 *   never shows the previous card's artwork;
 * - resolve-time: the still-bound view is updated in place; a card that was
 *   recycled away triggers a rebind via [onResolved];
 * - concurrency: a bounded pool of 4 parallel listing fetches and an
 *   in-flight set that only prevents DUPLICATE concurrent fetches of the
 *   same folder — once a fetch finishes it is forgotten entirely;
 * - direct-only rule: only a DIRECT image inside that exact folder qualifies.
 */
class PosterLoader(context: Context) {
    companion object {
        private const val POOL = 4
    }

    private var scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val pool = Semaphore(POOL)
    private val handler = Handler(Looper.getMainLooper())
    private val inFlight = ConcurrentHashMap<String, Boolean>()
    // latest bound view per folder, for direct display on resolve
    private class BoundView(val view: WeakReference<ImageView>, val placeholder: WeakReference<View>?)
    private val boundViews = ConcurrentHashMap<String, BoundView>()

    /** Main-thread callback when a folder's poster is newly resolved. */
    var onResolved: ((folderUrl: String) -> Unit)? = null

    /**
     * Bind-time entry: tag + clear first (recycling safety), then fetch.
     * The poster is INVISIBLE (never GONE) while it has no image: an INVISIBLE
     * view still takes part in measure, so the fixed 2:3 poster frame keeps
     * its exact height on every card — no short/collapsed rows for folders
     * without a thumbnail.
     */
    fun load(folderUrl: String, imageView: ImageView, placeholder: View? = null) {
        try {
            imageView.tag = folderUrl
            // RecyclerView recycling: this view may still hold the PREVIOUS
            // item's poster. Clear it unconditionally FIRST — this build has
            // no cached mapping, so a fetch decides what shows next.
            imageView.setImageDrawable(null)
            imageView.visibility = View.INVISIBLE
            // placeholder (folder icon) stays visible until a DIRECT image resolves
            if (placeholder != null) placeholder.visibility = View.VISIBLE
            boundViews[folderUrl] = BoundView(WeakReference(imageView), placeholder?.let { WeakReference(it) })
            prefetch(folderUrl)
        } catch (_: Throwable) {
        }
    }

    /** Called when a directory page opens: resolve posters for all its subfolders. */
    fun prefetchAll(folderUrls: List<String>) {
        for (u in folderUrls) prefetch(u)
    }

    private fun prefetch(folderUrl: String) {
        try {
            // dedup only CONCURRENT fetches; the entry is removed when done,
            // so the next bind always goes back to the server (zero-cache)
            if (inFlight.putIfAbsent(folderUrl, true) != null) return
            scope.launch {
                var listing: Listing? = null
                try {
                    // bounded pool: at most POOL parallel listing fetches
                    listing = pool.withPermit { Repo.loadListing(folderUrl) }
                } catch (_: Exception) {
                }
                try {
                    if (listing == null) {
                        // transient (network/server) failure: allow a retry on next bind
                        return@launch
                    }
                    val poster = resolvePoster(listing.entries) ?: return@launch
                    handler.post { deliverResolved(folderUrl, poster) }
                } catch (_: Throwable) {
                } finally {
                    inFlight.remove(folderUrl)
                }
            }
        } catch (_: Throwable) {
            inFlight.remove(folderUrl)
        }
    }

    /**
     * Strict DIRECT-ONLY thumbnail rule: inspect only the files inside this
     * exact folder, in directory order — first `.jpg`/`.jpeg` wins, else the
     * first `.png`. NO recursive scanning into subfolders: a folder without a
     * direct image (root categories, year folders) gets no thumbnail at all
     * and stays a placeholder card.
     */
    private fun resolvePoster(entries: List<Entry>): String? {
        val images = entries.filter { it.kind == EntryKind.FILE && Parsers.isImage(it.name) }
        images.firstOrNull { val e = Parsers.extOf(it.name); e == "jpg" || e == "jpeg" }?.let { return it.url }
        images.firstOrNull { Parsers.extOf(it.name) == "png" }?.let { return it.url }
        return null
    }

    /** Main thread: poster for folderUrl is known — update the bound view or notify a rebind. */
    private fun deliverResolved(folderUrl: String, posterUrl: String) {
        try {
            val b = boundViews[folderUrl]
            val v = b?.view?.get()
            // STRICT TAG VERIFICATION: only the view still bound to this exact
            // folder may receive the poster (a recycled view can never show
            // another folder's artwork)
            if (v != null && v.tag == folderUrl) {
                b.placeholder?.get()?.visibility = View.GONE
                // the poster was INVISIBLE during resolution (fixed 2:3 frame
                // height): make it visible only now, with a real image coming
                v.visibility = View.VISIBLE
                requestImage(folderUrl, posterUrl, v)
            } else {
                // card scrolled away or recycled: let the screen rebind that position
                onResolved?.invoke(folderUrl)
            }
        } catch (_: Throwable) {
        }
    }

    private fun requestImage(folderUrl: String, posterUrl: String, imageView: ImageView) {
        try {
            imageView.tag = folderUrl
            // zero-cache: Coil memory/disk policies are DISABLED app-wide
            // (FlixApp), so this request always streams from the server;
            // coil.load cancels the previous request for this view.
            // Downsampled decode (240x360 ≈ the 2:3 card frame) + RGB_565
            // halves bitmap RAM — no OutOfMemoryError on older TV boxes.
            imageView.load(posterUrl) {
                crossfade(120)
                size(240, 360)
                allowRgb565(true)
            }
        } catch (_: Throwable) {
        }
    }

    /**
     * Folder switch: cancel every pending request and forget the in-flight
     * flags, then start a fresh scope — the loader stays fully usable for the
     * new folder's posters.
     */
    fun cancelPending() {
        runCatching { scope.cancel() }
        scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        inFlight.clear()
        boundViews.clear()
    }

    /** Stop background work; call when the screen is torn down. */
    fun destroy() {
        scope.cancel()
    }
}
