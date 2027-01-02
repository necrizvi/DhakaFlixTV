package com.dhakaflix.tv

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.GestureDetector
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.widget.Button
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.TrackSelectionOverride
import androidx.media3.common.Tracks
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.trackselection.DefaultTrackSelector
import androidx.media3.ui.PlayerView
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import com.dhakaflix.tv.data.Library
import com.dhakaflix.tv.data.NetGuard
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Built-in hardware-accelerated player (Media3/ExoPlayer, HLS + progressive),
 * ported from MovieLinkTV (com.mlbd.tv) and adapted to DhakaFlixTV's direct
 * LAN h5ai streams (http://172.16.50.x/...).
 *
 * D-pad mapping:
 *   OK/ENTER  — toggle OSD controls (first press) / focused button (after)
 *   LEFT/RIGHT — silent seek ±10s when OSD hidden (arrow focus when OSD shown)
 *   UP/DOWN   — open the OSD when hidden
 *   BACK      — hide the OSD (first press) / exit the player (second press)
 *   Media REW/FF — silent seek ±10s, never opens the OSD
 *   Media NEXT/PREV — next / previous episode of the folder playlist
 *   MENU      — toggle the OSD (boxes whose OK key is flaky)
 *
 * Reliability behaviour (unchanged from MovieLinkTV):
 *  - A 12s buffering watchdog treats a stalled stream like a playback error.
 *  - Playback errors enter a bounded recovery ladder (max 3 attempts inside a
 *    20s budget): re-prepare the direct URL at (position − 2s) and resume.
 *  - If the budget expires or the network is down: a D-pad friendly overlay
 *    ("Stream timed out" / "No internet") with Retry Now / Exit Player
 *    buttons; the connectivity watcher AUTO-RECOVERS the moment the network
 *    returns. The activity itself is never force-closed.
 *
 * Progress bookkeeping (DhakaFlixTV Library):
 *  - opens at the saved resume position (if any);
 *  - >= 90% watched → marks the video watched (✓ badge) and clears resume;
 *  - otherwise saves the interrupted position for the next launch.
 *
 * 1GB-RAM safety: small load control buffers (limited in-memory media),
 * bounded HTTP data source, player released on destroy, decoders freed onStop.
 */
class PlayerActivity : AppCompatActivity() {

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_FOLDER = "folder"
        private const val EXTRA_TITLE = "title"
        private const val EXTRA_PLAYLIST_URLS = "playlistUrls"
        private const val EXTRA_PLAYLIST_TITLES = "playlistTitles"
        private const val EXTRA_PLAYLIST_INDEX = "playlistIndex"
        private const val SEEK_MS = 10_000L
        private const val OSD_AUTOHIDE_MS = 8_000L
        private const val BADGE_HOLD_MS = 800L   // silent-seek badge auto-fade
        private const val MAX_RECOVERY_ATTEMPTS = 3   // bounded ladder per session
        private const val STALL_TIMEOUT_MS = 12_000L  // buffering watchdog
        private const val RESUME_BACK_MS = NetGuard.RESUME_BACK_MS  // keyframe alignment (2s)
        private const val USER_AGENT =
            "Mozilla/5.0 (Linux; Android 5.1; TV Box) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/86.0.4240.198 Safari/537.36"
        private const val CONNECT_TIMEOUT_MS = 12_000L
        private const val READ_TIMEOUT_MS = 20_000L

        /** Single-video launch (playlist of one, index 0). */
        fun start(activity: android.app.Activity, videoUrl: String, folderUrl: String, title: String) {
            start(activity, videoUrl, folderUrl, title, listOf(videoUrl), listOf(title), 0)
        }

        /**
         * Multi-episode launch: the FULL playlist of the open folder in
         * natural episode order plus the index of the file the user actually
         * clicked. The clicked file plays immediately; when it ends the next
         * episode auto-starts (and MEDIA NEXT/PREV switch episodes anytime).
         */
        fun start(
            activity: android.app.Activity,
            videoUrl: String,
            folderUrl: String,
            title: String,
            playlistUrls: List<String>,
            playlistTitles: List<String>,
            index: Int
        ) {
            val i = android.content.Intent(activity, PlayerActivity::class.java)
            i.putExtra(EXTRA_URL, videoUrl)
            i.putExtra(EXTRA_FOLDER, folderUrl)
            i.putExtra(EXTRA_TITLE, title)
            // Full playlist + clicked index: episode switching must survive
            // the player being rebuilt (process death on 1GB boxes).
            if (playlistUrls.isNotEmpty()) {
                i.putStringArrayListExtra(EXTRA_PLAYLIST_URLS, ArrayList(playlistUrls))
                i.putStringArrayListExtra(EXTRA_PLAYLIST_TITLES,
                    ArrayList(if (playlistTitles.size == playlistUrls.size) playlistTitles
                              else playlistUrls.map { u -> u.substringAfterLast('/') }))
                i.putExtra(EXTRA_PLAYLIST_INDEX,
                    playlistUrls.indexOf(videoUrl).let { if (it >= 0) it else index.coerceIn(0, playlistUrls.size - 1) })
            }
            activity.startActivity(i)
        }
    }

    private lateinit var player: ExoPlayer
    private lateinit var playerView: PlayerView
    private lateinit var osd: View
    private lateinit var seekBar: android.widget.SeekBar
    private lateinit var timeNow: TextView
    private lateinit var timeTotal: TextView
    private lateinit var btnPlay: Button
    private lateinit var btnPrev: Button
    private lateinit var btnNext: Button
    private lateinit var btnAspect: Button
    private lateinit var btnTracks: Button
    private lateinit var osdHint: TextView
    private lateinit var seekBadge: TextView
    private lateinit var statusOverlay: TextView
    // Fatal / offline overlay (D-pad friendly: Retry Now / Exit Player)
    private lateinit var fatalOverlay: View
    private lateinit var fatalStatus: TextView
    private lateinit var btnRetryNow: Button
    private lateinit var btnExitPlayer: Button
    private lateinit var gestureDetector: GestureDetector
    private lateinit var httpFactory: DefaultHttpDataSource.Factory

    private var videoUrl: String = ""
    private var folderUrl: String = ""
    private var playlistUrls: List<String> = emptyList()
    private var playlistTitles: List<String> = emptyList()
    private var playlistIndex: Int = 0
    private var aspectMode = 0            // FIT, FILL, ZOOM
    private var inDoubleTap = false       // multi-tap gesture in progress

    // Stream-recovery state (direct LAN URLs: re-prepare the same URL)
    private var exactPositionMs: Long = 0L  // exact position at failure time
    private var resumeMs: Long = 0L         // exactPositionMs − 2s, for re-prepare
    private var recoverAttempt: Int = 0     // bounded ladder counter
    private var recoverInFlight = false     // recovery coroutine running
    private var progressSaved = false       // Library write-back done once

    private val watcher: NetGuard.Watcher by lazy {
        NetGuard.Watcher(this,
            onRestored = {
                // Network is back: auto-resume (works both while waiting on
                // the fatal overlay and while a first attempt is buffering).
                if (!isFinishing) runRecovery("network restored")
            },
            onLost = {
                if (!recoverInFlight && ::player.isInitialized &&
                    player.playbackState == Player.STATE_READY) {
                    saveProgress()
                    saveExactPosition()
                    player.pause()
                    showTransientOverlay("Reconnecting…")
                }
            })
    }

    private val handler = Handler(Looper.getMainLooper())
    private val autoHide = Runnable { if (!osdHasFocus()) hideOsd() }
    private val fadeBadge = Runnable {
        seekBadge.animate().setDuration(250).alpha(0f)
            .withEndAction { if (seekBadge.alpha < 0.05f) seekBadge.visibility = View.GONE }
            .start()
    }
    private val stallWatchdog = Runnable {
        // Buffering for > STALL_TIMEOUT_MS usually means the NAS dropped the
        // connection. Treat it exactly like a playback error.
        if (::player.isInitialized && !recoverInFlight &&
            player.playbackState == Player.STATE_BUFFERING) {
            runRecovery("buffering stalled >${STALL_TIMEOUT_MS / 1000}s")
        }
    }

    private val uiTick = object : Runnable {
        override fun run() {
            if (!this@PlayerActivity::player.isInitialized) return
            val dur = player.duration
            val pos = player.currentPosition
            if (dur > 0) {
                seekBar.max = dur.toInt()
                seekBar.progress = pos.toInt()
                timeTotal.text = fmt(dur)
            }
            timeNow.text = fmt(pos)
            handler.postDelayed(this, 500)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_player)

        videoUrl = intent.getStringExtra(EXTRA_URL) ?: ""
        folderUrl = intent.getStringExtra(EXTRA_FOLDER) ?: ""
        playlistUrls = intent.getStringArrayListExtra(EXTRA_PLAYLIST_URLS) ?: emptyList()
        playlistTitles = intent.getStringArrayListExtra(EXTRA_PLAYLIST_TITLES) ?: emptyList()
        playlistIndex = intent.getIntExtra(EXTRA_PLAYLIST_INDEX, 0)
        if (playlistUrls.isEmpty() && videoUrl.isNotEmpty()) {
            playlistUrls = listOf(videoUrl)
            playlistTitles = listOf(intent.getStringExtra(EXTRA_TITLE) ?: videoUrl.substringAfterLast('/'))
            playlistIndex = 0
        }
        if (videoUrl.isEmpty()) {
            Toast.makeText(this, "No playable video URL", Toast.LENGTH_LONG).show()
            finish(); return
        }

        playerView = findViewById(R.id.playerView)
        osd = findViewById(R.id.osd)
        seekBar = findViewById(R.id.seekBar)
        timeNow = findViewById(R.id.timeNow)
        timeTotal = findViewById(R.id.timeTotal)
        btnPlay = findViewById(R.id.btnPlay)
        btnPrev = findViewById(R.id.btnPrev)
        btnNext = findViewById(R.id.btnNext)
        btnAspect = findViewById(R.id.btnAspect)
        btnTracks = findViewById(R.id.btnTracks)
        osdHint = findViewById(R.id.osdHint)
        seekBadge = findViewById(R.id.seekBadge)
        statusOverlay = findViewById(R.id.statusOverlay)
        fatalOverlay = findViewById(R.id.fatalOverlay)
        fatalStatus = findViewById(R.id.fatalStatus)
        btnRetryNow = findViewById(R.id.btnRetryNow)
        btnExitPlayer = findViewById(R.id.btnExitPlayer)

        // D-pad friendly recovery overlay buttons: NEVER auto-close here.
        btnRetryNow.setOnClickListener {
            hideFatalOverlay()
            recoverAttempt = 0          // manual retry gets a fresh ladder
            runRecovery("manual retry")
        }
        btnExitPlayer.setOnClickListener { finish() }

        httpFactory = DefaultHttpDataSource.Factory()
            .setUserAgent(USER_AGENT)
            .setConnectTimeoutMs(CONNECT_TIMEOUT_MS.toInt())
            .setReadTimeoutMs(READ_TIMEOUT_MS.toInt())
            .setAllowCrossProtocolRedirects(true)

        // Small buffers keep memory bounded on 1GB boxes.
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 30_000, 1_500, 3_000)
            .setTargetBufferBytes(6 * 1024 * 1024)
            .setBackBuffer(5_000, false)
            .build()

        player = ExoPlayer.Builder(this, DefaultRenderersFactory(this))
            .setMediaSourceFactory(DefaultMediaSourceFactory(httpFactory))
            .setLoadControl(loadControl)
            .setTrackSelector(DefaultTrackSelector(this))
            .build()
        playerView.player = player
        playerView.isFocusable = true   // focus anchor when OSD is hidden

        // Touch / air-mouse gestures on the video area. The listener consumes
        // all events; taps toggle the OSD, double taps seek silently.
        playerView.isClickable = true
        gestureDetector = GestureDetector(this, object : GestureDetector.SimpleOnGestureListener() {
            override fun onSingleTapConfirmed(e: MotionEvent): Boolean {
                if (osd.visibility == View.VISIBLE) hideOsd() else showOsd()
                return true
            }

            // Fires on the 2nd tap's DOWN: start the multi-tap gesture. The
            // actual seeks happen in onDoubleTapEvent so that every completed
            // tap of a rapid sequence counts once (+10s → +20s → +30s).
            override fun onDoubleTap(e: MotionEvent): Boolean {
                inDoubleTap = true
                return true
            }

            override fun onDoubleTapEvent(e: MotionEvent): Boolean {
                if (inDoubleTap && e.actionMasked == MotionEvent.ACTION_UP) {
                    val half = playerView.width / 2f
                    seekBy(if (e.x >= half) SEEK_MS else -SEEK_MS)
                }
                return true
            }
        })
        playerView.setOnTouchListener { _, e ->
            gestureDetector.onTouchEvent(e)
            true
        }

        player.addListener(object : Player.Listener {
            override fun onPlayerError(error: PlaybackException) {
                handlePlaybackError(error)
            }

            override fun onPlaybackStateChanged(state: Int) {
                handler.removeCallbacks(stallWatchdog)
                when (state) {
                    Player.STATE_READY -> {
                        // The (recovered) stream is healthy: reset the ladder
                        // and clear every overlay.
                        recoverAttempt = 0
                        hideTransientOverlay()
                        hideFatalOverlay()
                    }
                    Player.STATE_ENDED -> {
                        // Fully watched: ✓ badge on the folder card, forget resume.
                        Library.setWatched(videoUrl)
                        Library.clearResume(videoUrl)
                        progressSaved = true
                        // Multi-episode folder: auto-start the NEXT episode.
                        if (!playNext()) {
                            player.seekTo(0)
                            player.pause()
                        }
                    }
                    Player.STATE_BUFFERING -> {
                        if (!recoverInFlight) showTransientOverlay("Buffering…")
                        handler.postDelayed(stallWatchdog, STALL_TIMEOUT_MS)
                    }
                    else -> if (state == Player.STATE_IDLE && !recoverInFlight) {
                        // Idle without an in-flight recovery = something tore
                        // the source down; treat as an implicit stall.
                        handler.postDelayed(stallWatchdog, STALL_TIMEOUT_MS)
                    }
                }
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                btnPlay.text = if (isPlaying) "Pause" else "Play"
                if (isPlaying && osd.visibility == View.VISIBLE) scheduleHide()
            }
        })

        btnPlay.setOnClickListener { togglePlay() }
        findViewById<Button>(R.id.btnRew).setOnClickListener { seekBy(-SEEK_MS) }
        findViewById<Button>(R.id.btnFwd).setOnClickListener { seekBy(SEEK_MS) }
        // visible, D-pad focusable episode switching: Prev/Next jump within
        // the folder playlist exactly like the remote's media chapter keys
        btnPrev.setOnClickListener { playPrevious() }
        btnNext.setOnClickListener { playNext() }
        updateEpisodeButtons()
        btnAspect.setOnClickListener { cycleAspect() }
        btnTracks.setOnClickListener { showTrackDialog() }
        seekBar.setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
            override fun onProgressChanged(sb: android.widget.SeekBar?, progress: Int, fromUser: Boolean) {
                if (fromUser) player.seekTo(progress.toLong())
            }
            override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
            override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
        })

        title = intent.getStringExtra(EXTRA_TITLE)
        watcher.start()   // connectivity watcher for the whole playback session

        // Resume where the last session stopped (Library), if any.
        val startMs = runCatching { Library.getResume(videoUrl) }.getOrDefault(0L)
        play(videoUrl, startMs)
    }

    // ---- position bookkeeping ----------------------------------------------

    /** Snapshot the EXACT position now; resume target keeps a 2s rewind. */
    private fun saveExactPosition() {
        if (::player.isInitialized && player.playbackState != Player.STATE_IDLE) {
            exactPositionMs = player.currentPosition
            resumeMs = (exactPositionMs - RESUME_BACK_MS).coerceAtLeast(0L)
        }
    }

    /**
     * Library write-back: >= 90% of the duration counts as fully watched
     * (✓ badge on the folder card) and clears the resume entry; anything
     * less stores the interrupted position for the next launch.
     */
    private fun saveProgress() {
        if (progressSaved || videoUrl.isEmpty()) return
        if (!::player.isInitialized) return
        val dur = player.duration
        val pos = player.currentPosition
        if (dur <= 0 || pos <= 0) return
        progressSaved = true
        if (pos >= dur * 9 / 10) {
            Library.setWatched(videoUrl)
            Library.clearResume(videoUrl)
        } else {
            runCatching { Library.setResume(videoUrl, pos) }
        }
    }

    // ---- playback-error handling -------------------------------------------

    private fun handlePlaybackError(error: PlaybackException) {
        if (!::player.isInitialized || recoverInFlight) return
        saveProgress()
        saveExactPosition()
        try { player.pause() } catch (_: Exception) {}

        // BehindLiveWindowException (live HLS gap): a plain default-position
        // re-prepare fixes it — no full recovery needed.
        if (error.errorCode == PlaybackException.ERROR_CODE_BEHIND_LIVE_WINDOW) {
            try {
                showTransientOverlay("Reconnecting…")
                player.seekToDefaultPosition()
                player.prepare()
                player.playWhenReady = true
                return
            } catch (_: Exception) { /* fall through to full recovery */ }
        }

        val httpCode = (error.cause as? HttpDataSource.InvalidResponseCodeException)?.responseCode
            ?: findResponseCode(error)
        runRecovery("playback error: ${error.errorCodeName}" +
            (if (httpCode != null) " (HTTP $httpCode)" else ""))
    }

    /** Walk nested causes to find an InvalidResponseCodeException code. */
    private fun findResponseCode(error: PlaybackException): Int? {
        var c: Throwable? = error.cause
        var hops = 0
        while (c != null && hops < 6) {
            if (c is HttpDataSource.InvalidResponseCodeException) return c.responseCode
            c = c.cause; hops++
        }
        return null
    }

    /**
     * Bounded recovery entry point. Everything below runs inside ONE strict
     * 20-second budget (withTimeoutOrNull) so the overlay can never hang:
     * connectivity check → re-prepare the direct URL at (position − 2s).
     * LAN streams cannot "re-scrape" — a fresh prepare is the whole ladder.
     * On timeout / still-offline: the D-pad fatal overlay appears (Retry Now
     * / Exit Player) and the watcher keeps auto-resuming on reconnect.
     */
    private fun runRecovery(reason: String) {
        if (!::player.isInitialized || isFinishing) return
        if (recoverInFlight) return
        if (recoverAttempt >= MAX_RECOVERY_ATTEMPTS && fatalOverlay.visibility != View.VISIBLE) {
            showFatalOverlay("Playback error: $reason — stream unavailable")
            return
        }
        recoverInFlight = true
        recoverAttempt++
        saveExactPosition()
        showTransientOverlay(if (NetGuard.isOnline(applicationContext))
            "Reconnecting to stream…" else "Reconnecting…")
        lifecycleScope.launch {
            val ok: Boolean = try {
                withTimeoutOrNull(NetGuard.LOADING_TIMEOUT_MS) { stepRecovery() } ?: false
            } catch (e: kotlinx.coroutines.CancellationException) {
                recoverInFlight = false
                return@launch          // lifecycle torn down: nothing left to heal
            } catch (_: Exception) { false }
            recoverInFlight = false
            if (isFinishing || !::player.isInitialized) return@launch

            if (ok && !NetGuard.isOnline(applicationContext)) {
                // Prepared but the net flapped again mid-way: wait.
                showFatalOverlay("No network connection — waiting to reconnect…")
            } else if (ok) {
                hideFatalOverlay()
                hideTransientOverlay()
                play(videoUrl, resumeMs)   // re-prepare, rewind 2s, auto-resume
            } else if (!NetGuard.isOnline(applicationContext)) {
                showFatalOverlay("No network connection — waiting to reconnect…")
            } else {
                showFatalOverlay("Stream timed out — recovery failed")
            }
        }
    }

    /**
     * One recovery step (network-light to fit the 20s budget): verify the
     * NAS is reachable, then let play() re-prepare the same direct URL.
     */
    private suspend fun stepRecovery(): Boolean {
        if (!NetGuard.isOnline(applicationContext)) return false
        return videoUrl.isNotEmpty()
    }

    // ---- overlays ----------------------------------------------------------

    /** Centered transient status ("Reconnecting…", "Buffering…"). */
    private fun showTransientOverlay(text: String) {
        if (fatalOverlay.visibility == View.VISIBLE) return
        statusOverlay.text = text
        statusOverlay.visibility = View.VISIBLE
    }

    private fun hideTransientOverlay() {
        statusOverlay.visibility = View.GONE
    }

    /**
     * Terminal-looking but NON-closing state: D-pad navigable Retry Now /
     * Exit Player. The connectivity watcher keeps auto-retrying, so if the
     * network simply returns this overlay heals itself without any input.
     */
    private fun showFatalOverlay(text: String) {
        hideTransientOverlay()
        fatalStatus.text = text
        fatalOverlay.visibility = View.VISIBLE
        osd.visibility = View.GONE
        btnRetryNow.requestFocus()
    }

    private fun hideFatalOverlay() {
        fatalOverlay.visibility = View.GONE
        playerView.requestFocus()
    }

    // ---- playback ----------------------------------------------------------

    private fun play(url: String, startMs: Long = 0L) {
        try {
            val item = MediaItem.Builder().setUri(url).build()
            if (startMs > 0) player.setMediaItem(item, startMs) else player.setMediaItem(item)
            player.prepare()
            player.playWhenReady = true
            if (startMs > 0) showTransientOverlay("Resuming…")
            osdHint.visibility = View.VISIBLE
            handler.postDelayed({ osdHint.visibility = View.GONE }, 6000)
            handler.removeCallbacks(uiTick)
            handler.post(uiTick)
        } catch (e: Exception) {
            // Malformed stream URL: stay open, offer Retry / Exit — never crash.
            showFatalOverlay("Bad stream URL: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    private fun togglePlay() {
        if (player.isPlaying) player.pause() else player.play()
    }

    // ---- multi-episode playlist ---------------------------------------------

    /** True when there is another episode after the current one. */
    private fun hasNextEpisode(): Boolean =
        playlistUrls.size > 1 && playlistIndex < playlistUrls.size - 1

    /** Switch to the next episode (returns false when this was the last). */
    private fun playNext(): Boolean {
        if (!hasNextEpisode()) return false
        switchTo(playlistIndex + 1)
        return true
    }

    /** Switch to the previous episode (no-op when already the first). */
    private fun playPrevious() {
        if (playlistUrls.size > 1 && playlistIndex > 0) switchTo(playlistIndex - 1)
    }

    /**
     * Jump to playlist[index]: fresh bookkeeping (title, per-file resume),
     * reset the recovery ladder and play. Only called with a valid index.
     */
    private fun switchTo(index: Int) {
        if (index < 0 || index >= playlistUrls.size) return
        saveProgress()               // persist the OUTGOING episode's position
        playlistIndex = index
        videoUrl = playlistUrls[index]
        val t = playlistTitles.getOrNull(index) ?: videoUrl.substringAfterLast('/')
        title = t
        progressSaved = false
        recoverAttempt = 0
        exactPositionMs = 0L
        resumeMs = 0L
        updateEpisodeButtons()
        showTransientOverlay("Episode ${index + 1}/${playlistUrls.size}")
        val startMs = runCatching { Library.getResume(videoUrl) }.getOrDefault(0L)
        play(videoUrl, startMs)
    }

    /**
     * Prev/Next OSD buttons: dim + focus-skip when the move is impossible
     * (first episode, last episode, single-file playlist) so D-pad focus is
     * never trapped on a dead control.
     */
    private fun updateEpisodeButtons() {
        val multi = playlistUrls.size > 1
        val hasPrev = multi && playlistIndex > 0
        val hasNext = multi && playlistIndex < playlistUrls.size - 1
        for (pair in listOf(btnPrev to hasPrev, btnNext to hasNext)) {
            val (b, enabled) = pair
            b.alpha = if (enabled) 1f else 0.35f
            b.isFocusable = enabled
            b.isEnabled = enabled
        }
    }

    /**
     * Silent 10s seek: clamps between 0 and media duration, shows only the
     * small auto-fading seek badge. NEVER touches the OSD footer taskbar —
     * if it is hidden it stays completely hidden (View.GONE), if it is
     * already visible it is left exactly as-is.
     */
    private fun seekBy(delta: Long) {
        if (!::player.isInitialized) return
        val dur = player.duration
        val target = (player.currentPosition + delta)
            .coerceIn(0L, if (dur > 0) dur else Long.MAX_VALUE)
        player.seekTo(target)
        showSeekBadge(delta, target)
    }

    private fun showSeekBadge(delta: Long, targetMs: Long) {
        val sign = if (delta >= 0) "+" else "-"
        seekBadge.text = "$sign${kotlin.math.abs(delta) / 1000}s · ${fmt(targetMs)}"
        seekBadge.visibility = View.VISIBLE
        seekBadge.animate().cancel()          // no flicker while accumulating
        seekBadge.alpha = 1f
        handler.removeCallbacks(fadeBadge)    // re-arm the 800ms fade timer
        handler.postDelayed(fadeBadge, BADGE_HOLD_MS)
    }

    private fun cycleAspect() {
        aspectMode = (aspectMode + 1) % 3
        playerView.resizeMode = when (aspectMode) {
            0 -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FIT
            1 -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_FILL
            else -> androidx.media3.ui.AspectRatioFrameLayout.RESIZE_MODE_ZOOM
        }
        Toast.makeText(this, "Aspect: " + when (aspectMode) {
            0 -> "Fit"
            1 -> "Fill"
            else -> "Zoom"
        }, Toast.LENGTH_SHORT).show()
    }

    private fun osdHasFocus(): Boolean =
        listOf<View>(btnPlay, btnPrev, btnNext, btnAspect, btnTracks,
            findViewById(R.id.btnRew), findViewById(R.id.btnFwd), seekBar)
            .any { it.hasFocus() }

    private fun showOsd() {
        osd.visibility = View.VISIBLE
        osdHint.visibility = View.GONE
        btnPlay.requestFocus()
        scheduleHide()
    }

    private fun hideOsd() {
        osd.visibility = View.GONE
        handler.removeCallbacks(autoHide)
        playerView.requestFocus()
    }

    private fun scheduleHide() {
        handler.removeCallbacks(autoHide)
        handler.postDelayed(autoHide, OSD_AUTOHIDE_MS)
    }

    private fun fmt(ms: Long): String {
        val s = (ms / 1000).coerceAtLeast(0)
        return "%d:%02d".format(s / 60, s % 60)
    }

    // ---- D-pad -------------------------------------------------------------

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        // While the fatal overlay is up, D-pad belongs to Retry / Exit.
        if (fatalOverlay.visibility == View.VISIBLE) return super.onKeyDown(keyCode, event)
        if (!::player.isInitialized) return super.onKeyDown(keyCode, event)
        val osdShown = osd.visibility == View.VISIBLE
        return when (keyCode) {
            KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_SPACE -> {
                if (osdShown) super.onKeyDown(keyCode, event)
                else { showOsd(); true }
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> {
                if (osdShown) super.onKeyDown(keyCode, event) else { seekBy(-SEEK_MS); true }
            }
            KeyEvent.KEYCODE_DPAD_RIGHT -> {
                if (osdShown) super.onKeyDown(keyCode, event) else { seekBy(SEEK_MS); true }
            }
            // Media keys have no focus role — always seek, never open the OSD.
            KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-SEEK_MS); true }
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(SEEK_MS); true }
            // Episode switching on remotes with chapter/track keys.
            KeyEvent.KEYCODE_MEDIA_NEXT -> { playNext(); true }
            KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { playPrevious(); true }
            // MENU toggles the OSD: some TV boxes have a flaky OK/ENTER key.
            KeyEvent.KEYCODE_MENU -> {
                if (osdShown) hideOsd() else showOsd(); true
            }
            KeyEvent.KEYCODE_DPAD_UP, KeyEvent.KEYCODE_DPAD_DOWN -> {
                if (osdShown) super.onKeyDown(keyCode, event) else { showOsd(); true }
            }
            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { togglePlay(); true }
            else -> super.onKeyDown(keyCode, event)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (fatalOverlay.visibility == View.VISIBLE) {
            // BACK on the fatal overlay exits the player deliberately.
            finish()
        } else if (osd.visibility == View.VISIBLE) hideOsd() else super.onBackPressed()
    }

    // ---- audio / subtitle track chooser ------------------------------------

    private fun showTrackDialog() {
        val tracks: Tracks = player.currentTracks
        val items = ArrayList<String>()
        val actions = ArrayList<() -> Unit>()

        // Video qualities
        val videoGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_VIDEO }
        if (videoGroups.isNotEmpty()) {
            items.add("Quality: Auto")
            actions.add { player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                .clearOverridesOfType(C.TRACK_TYPE_VIDEO).build() }
            for (g in videoGroups) {
                for (i in 0 until g.mediaTrackGroup.length) {
                    val f = g.getTrackFormat(i)
                    val h = f.height
                    if (h > 0 && g.isTrackSupported(i)) {
                        items.add("Quality: ${h}p")
                        actions.add { player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                            .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build() }
                    }
                }
            }
        }

        // Audio tracks
        val audioGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_AUDIO }
        for (g in audioGroups) {
            for (i in 0 until g.mediaTrackGroup.length) {
                val f = g.getTrackFormat(i)
                val label = f.label ?: f.language ?: "Audio ${items.count { it.startsWith("Audio") } + 1}"
                items.add("Audio: $label")
                actions.add { player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build() }
            }
        }

        // Subtitles: off / each text track
        items.add("Subtitles: Off")
        actions.add { player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, true)
            .clearOverridesOfType(C.TRACK_TYPE_TEXT).build() }
        val textGroups = tracks.groups.filter { it.type == C.TRACK_TYPE_TEXT }
        for (g in textGroups) {
            for (i in 0 until g.mediaTrackGroup.length) {
                val f = g.getTrackFormat(i)
                val label = f.label ?: f.language ?: "Subtitle ${i + 1}"
                items.add("Subtitles: $label")
                actions.add { player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, false)
                    .setOverrideForType(TrackSelectionOverride(g.mediaTrackGroup, i)).build() }
            }
        }

        if (items.isEmpty()) {
            Toast.makeText(this, "No alternate audio/subtitle tracks", Toast.LENGTH_SHORT).show()
            return
        }
        AlertDialog.Builder(this)
            .setTitle("Audio / Subtitles / Quality")
            .setItems(items.toTypedArray()) { d, which ->
                actions.getOrNull(which)?.invoke()
                d.dismiss()
                showOsd()
            }
            .setNegativeButton(android.R.string.cancel, null)
            .show()
    }

    // ---- lifecycle ---------------------------------------------------------

    override fun onStop() {
        super.onStop()
        if (::player.isInitialized) {
            saveProgress()               // persist before decoders are freed
            player.pause()               // don't hold decoders in background
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        saveProgress()
        watcher.stop()
        handler.removeCallbacksAndMessages(null)
        if (::player.isInitialized) {
            playerView.player = null
            player.release()
        }
    }
}
