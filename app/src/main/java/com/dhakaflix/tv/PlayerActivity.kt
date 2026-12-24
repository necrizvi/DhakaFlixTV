package com.dhakaflix.tv

import android.app.Activity
import android.app.AlertDialog
import android.content.pm.ActivityInfo
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.text.InputType
import android.view.Gravity
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.SurfaceView
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.SeekBar
import android.widget.TextView
import com.dhakaflix.tv.data.Entry
import com.dhakaflix.tv.data.Library
import com.dhakaflix.tv.data.Parsers
import com.dhakaflix.tv.data.Repo
import com.dhakaflix.tv.data.Settings
import com.dhakaflix.tv.util.Ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.videolan.libvlc.LibVLC
import org.videolan.libvlc.Media
import org.videolan.libvlc.MediaPlayer
import org.videolan.libvlc.interfaces.IMedia
import org.videolan.libvlc.interfaces.IVLCVout
import java.util.Locale

/**
 * VLC-for-Android-TV style player, fully remote- AND mouse-driven.
 *
 * Top bar:    ◀ Back + title ......... 🔄 orientation toggle, ⋮ overflow menu
 * Bottom:     interactive play bar (mouse click-to-seek / drag-scrub / D-pad),
 *             then 🔒 💬 ⏪ ▶ ⏩ ⛶ ⋮ action row, auto-hiding after 4 s.
 * Center:     VLC rounded-pill OSD badges (volume, seek preview, scrub tooltip).
 * Hidden OSD: OK = play/pause, Left/Right = ±10 s, Up/Down = volume, Back exits.
 * Premium:    equalizer, audio boost, sleep timer (incl. end-of-video),
 *             repeat/loop, auto-play next, per-video resume, frame step.
 * Kept fixes: SW-decode fallback, zero-cache listing, subtitle auto-attach,
 *             SAR-aware no-crop geometry, resume-from-background, watched marks.
 */
class PlayerActivity : Activity(), IVLCVout.OnNewVideoLayoutListener {

    companion object {
        private const val EXTRA_URL = "url"
        private const val EXTRA_FOLDER = "folder"
        private const val EXTRA_TITLE = "title"

        fun start(activity: Activity, videoUrl: String, folderUrl: String, title: String) {
            val i = android.content.Intent(activity, PlayerActivity::class.java)
            i.putExtra(EXTRA_URL, videoUrl)
            i.putExtra(EXTRA_FOLDER, folderUrl)
            i.putExtra(EXTRA_TITLE, title)
            activity.startActivity(i)
        }
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())

    private lateinit var libVlc: LibVLC
    private lateinit var mediaPlayer: MediaPlayer
    private lateinit var surface: SurfaceView
    private lateinit var root: FrameLayout

    // top bar
    private lateinit var topBar: LinearLayout
    private lateinit var backBtn: TextView
    private lateinit var topTitle: TextView
    private lateinit var rotateBtn: TextView
    private lateinit var moreBtnTop: TextView

    // bottom bar
    private lateinit var bottomBar: LinearLayout
    private lateinit var timeCur: TextView
    private lateinit var timeTot: TextView
    private lateinit var seekbar: SeekBar
    private lateinit var btnRowScroll: HorizontalScrollView
    private lateinit var btnRow: LinearLayout
    private lateinit var lockBtn: TextView
    private lateinit var tracksBtn: TextView
    private lateinit var rwBtn: TextView
    private lateinit var playPauseBtn: TextView
    private lateinit var ffBtn: TextView
    private lateinit var aspectBtn: TextView
    private lateinit var moreBtn: TextView

    // center OSD pill + lock corner badge
    private lateinit var osdPill: TextView
    private lateinit var unlockBadge: TextView

    // panels
    private lateinit var infoPanel: LinearLayout
    private lateinit var infoText: TextView
    private lateinit var menuPanel: LinearLayout
    private lateinit var menuTitle: TextView
    private lateinit var menuList: LinearLayout
    private lateinit var trackPanel: LinearLayout
    private lateinit var trackTitle: TextView
    private lateinit var audioCol: LinearLayout
    private lateinit var subCol: LinearLayout
    private lateinit var bufferView: ProgressBar
    private lateinit var errorView: TextView

    private var videoUrl = ""
    private var folderUrl = ""
    private var titleText = ""
    private var prettyTitle = ""
    private var badgeLine = ""
    private var videos: List<Entry> = emptyList()
    private var subUrls: List<String> = emptyList()
    private var mediaCodecInfo = ""

    // video geometry + aspect handling (SAR-aware, no-crop fix kept)
    private var videoWidth = 0
    private var videoHeight = 0
    private var videoSarNum = 1
    private var videoSarDen = 1
    // VLC order: Best Fit, Fit Screen, Fill, 16:9, 4:3, Original
    private val aspectNames = arrayOf(
        "Best Fit", "Fit Screen", "Fill", "16:9", "4:3", "Original (Center)")
    private var aspectMode = 0
    // (okDownTime long-press path removed in v1.15.4: OK = instant play/pause)

    private var swMode = false
    private var swRetryDone = false
    private var pendingSeekMs = -1L
    private var playing = false
    private var lengthMs = 0L
    private var timeMs = 0L
    private var overlayShown = false
    private var showRemaining = false
    private var locked = false

    // volume (software, 0-200; >100 = boost for quiet movie audio)
    private var curVolume = 100

    // rotation: Landscape (default), Reverse landscape, Portrait, Auto/Sensor
    private val rotNames = arrayOf("Landscape", "Reverse Landscape", "Portrait", "Auto (Sensor)")
    private val rotOrientations = intArrayOf(
        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
        ActivityInfo.SCREEN_ORIENTATION_PORTRAIT,
        ActivityInfo.SCREEN_ORIENTATION_FULL_SENSOR)
    private var rotMode = 0

    // premium state
    private val eqNames = arrayOf("Flat", "Bass Boost", "Dialogue", "Rock", "Pop", "Dance", "Treble", "Night Mode")
    private val eqGains = arrayOf(
        floatArrayOf(0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f),
        floatArrayOf(7f, 6f, 4f, 2f, 0f, 0f, 0f, 0f, 0f, 0f),
        floatArrayOf(0f, 0f, 0f, 2f, 4f, 4f, 3f, 1f, 0f, -1f),
        floatArrayOf(5f, 4f, 2f, 0f, -1f, -1f, 0f, 2f, 3f, 3f),
        floatArrayOf(2f, 3f, 2f, 0f, -1f, -1f, 0f, 1f, 2f, 3f),
        floatArrayOf(6f, 4f, 2f, 0f, 0f, 2f, 3f, 4f, 4f, 3f),
        floatArrayOf(0f, 0f, 0f, 0f, 0f, 1f, 2f, 4f, 5f, 6f),
        floatArrayOf(-4f, -3f, -2f, 0f, 2f, 3f, 2f, 1f, 0f, -2f))
    private val subRelSizes = intArrayOf(20, 16, 12, 6)   // Small, Normal, Large, Huge
    private var currentSubRel = 16
    private var sleepMinutes = 0
    private var sleepEndAt = 0L
    private var sleepEndOfVideo = false
    private val repeatNames = arrayOf("Off", "Repeat one", "Loop folder")
    private val boostLevels = intArrayOf(100, 150, 200)

    // overflow menu (VLC-style list with sub-pages)
    private var menuOpen = false
    private val menuStack = ArrayList<Pair<String, List<MenuEntry>>>()
    private var menuSelection = 0
    private var menuItems: List<MenuEntry> = emptyList()

    // unified track picker: two navigable columns (audio | subtitles)
    private var trackOpen = false
    private var trackCol = 0
    private val trackSel = intArrayOf(0, 0)
    private var trackLists: List<List<MenuEntry>> = emptyList()

    private var resumeToastPending = false
    private var watchedMarked = false
    private var resumeAtMs = -1L
    private var hoveringControls = false
    private var scrubbing = false
    private var lastScrubSeekTs = 0L
    // seek race guard: LibVLC delivers TimeChanged asynchronously; for ~400 ms
    // after a seek the events still carry PRE-seek timestamps that would snap
    // the SeekBar and the timer text back to the old position
    private var lastSeekTimestamp = 0L
    // rapid-tap burst tracking: cumulative +00:10 / +00:20 / +00:30 badge
    private var seekBurstStartTs = 0L
    private var seekBurstDeltaMs = 0L

    private class MenuEntry(val label: String, val isOff: Boolean = false, val action: () -> Unit)

    private val overlayHideRunnable = Runnable {
        if (!scrubbing && !hoveringControls) hideOverlay() else scheduleHide()
    }
    private val pillHideRunnable = Runnable { osdPill.visibility = View.GONE }

    // ------------------------------------------------------------ lifecycle

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        enterImmersiveFullscreen()
        requestedOrientation = rotOrientations[rotMode]

        videoUrl = intent.getStringExtra(EXTRA_URL) ?: ""
        if (videoUrl.isEmpty()) {   // guard: never construct a Media from an empty Uri
            finish()
            return
        }
        folderUrl = intent.getStringExtra(EXTRA_FOLDER) ?: ""
        titleText = intent.getStringExtra(EXTRA_TITLE) ?: "Video"
        buildPrettyTitle()

        buildUi()

        // persisted audio boost + subtitle size (engine option, set before start)
        curVolume = Settings.volBoost
        currentSubRel = subRelSizes[Settings.subSizeIdx.coerceIn(0, subRelSizes.size - 1)]
        libVlc = LibVLC(this, arrayListOf(
            "--no-drop-late-frames",
            "--avcodec-hw=any",           // hardware decoding, automatic fallback
            "--audio-time-stretch",
            "--no-osd",
            // lift subtitles off the very bottom so controls don't cover them
            "--sub-margin=80",
            "--freetype-rel-fontsize=$currentSubRel"
        ))
        mediaPlayer = MediaPlayer(libVlc)
        mediaPlayer.setEventListener(::onVlcEvent)
        mediaPlayer.setVideoScale(MediaPlayer.ScaleType.SURFACE_BEST_FIT)

        mediaPlayer.vlcVout.setVideoView(surface)
        if (!mediaPlayer.vlcVout.areViewsAttached()) {
            mediaPlayer.vlcVout.attachViews(this)
        }

        loadFolderContext()
        startPlayback(0L, allowResume = true)
    }

    /** Real display metrics for VLC's window bookkeeping (TV overscan safe). */
    private fun detectScreenSize() {
        try {
            val metrics = android.util.DisplayMetrics()
            @Suppress("DEPRECATION")
            windowManager.defaultDisplay.getRealMetrics(metrics)
            runCatching { mediaPlayer.vlcVout.setWindowSize(metrics.widthPixels, metrics.heightPixels) }
        } catch (_: Throwable) {
        }
    }

    private fun enterImmersiveFullscreen() {
        try {
            @Suppress("DEPRECATION")
            window.decorView.systemUiVisibility =
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
                View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN or
                View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
                View.SYSTEM_UI_FLAG_FULLSCREEN or
                View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------- video layout

    override fun onNewVideoLayout(
        vout: IVLCVout, width: Int, height: Int,
        visibleWidth: Int, visibleHeight: Int, sarNum: Int, sarDen: Int
    ) {
        try {
            videoWidth = width
            videoHeight = height
            videoSarNum = if (sarNum > 0) sarNum else 1
            videoSarDen = if (sarDen > 0) sarDen else 1
            if (videoWidth > 0 && videoHeight > 0) resizeSurface()
        } catch (_: Throwable) {
        }
    }

    /**
     * Size the SurfaceView to the video's aspect ratio inside the root's real
     * bounds (the audit's no-crop fix). Aspect modes (VLC order):
     * 0 Best Fit (whole picture, letterbox) · 1 Fit Screen (cover, even crop)
     * 2 Fill (stretch) · 3 forced 16:9 · 4 forced 4:3 · 5 Original pixels.
     */
    private fun resizeSurface() {
        val rw = root.width
        val rh = root.height
        if (rw <= 0 || rh <= 0) return
        runCatching { mediaPlayer.vlcVout.setWindowSize(rw, rh) }

        var vw = videoWidth
        var vh = videoHeight
        if (vw <= 0 || vh <= 0) { vw = 16; vh = 9 }
        if (videoSarNum > 0 && videoSarDen > 0 && videoSarNum != videoSarDen) {
            vw = (videoWidth.toLong() * videoSarNum / videoSarDen).toInt()
        }
        if (vw <= 0 || vh <= 0) return

        val videoAR = vw.toDouble() / vh
        val screenAR = rw.toDouble() / rh
        runCatching {
            mediaPlayer.setVideoScale(
                if (aspectMode == 2) MediaPlayer.ScaleType.SURFACE_FILL
                else MediaPlayer.ScaleType.SURFACE_BEST_FIT)
        }

        var w: Int
        var h: Int
        when (aspectMode) {
            1 -> {  // Fit Screen: cover the screen, overflow cropped evenly
                if (videoAR > screenAR) { h = rh; w = (rh * videoAR).toInt() }
                else { w = rw; h = (rw / videoAR).toInt() }
            }
            2 -> { w = rw; h = rh }             // Fill: stretch to screen
            3 -> {  // 16:9
                if (screenAR < 16.0 / 9.0) { w = rw; h = (rw * 9L / 16L).toInt() }
                else { h = rh; w = (rh * 16L / 9L).toInt() }
            }
            4 -> {  // 4:3
                if (screenAR < 4.0 / 3.0) { w = rw; h = (rw * 3L / 4L).toInt() }
                else { h = rh; w = (rh * 4L / 3L).toInt() }
            }
            5 -> { w = vw; h = videoHeight }    // Original pixels, centered
            else -> {  // Best Fit (default): largest size showing the WHOLE picture
                if (videoAR > screenAR) { w = rw; h = (rw / videoAR).toInt() }
                else { h = rh; w = (rh * videoAR).toInt() }
            }
        }
        if (w <= 0 || h <= 0) return
        if (aspectMode == 0 || aspectMode == 3 || aspectMode == 4) {
            w = w.coerceAtMost(rw); h = h.coerceAtMost(rh)
        }
        if (w > 4096 || h > 4096) {
            val s = minOf(4096f / w, 4096f / h)
            w = (w * s).toInt(); h = (h * s).toInt()
        }
        runCatching { surface.holder.setFixedSize(w, h) }
        surface.layoutParams = FrameLayout.LayoutParams(w, h, Gravity.CENTER)
        surface.requestLayout()
    }

    // ---------------------------------------------------------------- UI

    /** VLC pill button: dark idle pill, amber focus pill, D-pad + mouse. */
    private fun pillBtn(label: String, onClick: () -> Unit): TextView = TextView(this).apply {
        text = label
        textSize = 15f
        setTextColor(Ui.pillTextColors())
        background = Ui.pillBackground(this@PlayerActivity)
        isFocusable = true
        isClickable = true
        val p = Ui.dpI(this@PlayerActivity, 12)
        setPadding(p, p / 2, p, p / 2)
        setOnClickListener { onClick(); showOverlay() }
        Ui.scaleOnFocus(this, 1.05f)
        setOnHoverListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE ->
                    { hoveringControls = true; v.isHovered = true }
                MotionEvent.ACTION_HOVER_EXIT -> v.isHovered = false
            }
            false
        }
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { rightMargin = Ui.dpI(this@PlayerActivity, 8) }
    }

    /** Large center Play/Pause button (VLC's most prominent control). */
    private fun bigPillBtn(label: String, onClick: () -> Unit): TextView {
        val b = pillBtn(label, onClick)
        b.textSize = 24f
        val p = Ui.dpI(this@PlayerActivity, 16)
        b.setPadding(p, p / 2, p, p / 2)
        return b
    }

    private fun buildUi() {
        root = FrameLayout(this)
        root.setBackgroundColor(Color.BLACK)
        root.clipChildren = true

        surface = SurfaceView(this)
        root.addView(surface, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER))
        // mouse / air-mouse click on the video canvas (VLC): wakes the OSD when
        // it is hidden, toggles Play/Pause when the controls are already up;
        // ignored while controls are locked
        surface.isClickable = true
        surface.setOnClickListener {
            if (locked) return@setOnClickListener
            if (overlayShown) okTogglePlay() else showOverlay()
        }

        bufferView = ProgressBar(this)
        val bp = Ui.dpI(this, 56)
        root.addView(bufferView, FrameLayout.LayoutParams(bp, bp, Gravity.CENTER))

        errorView = TextView(this).apply {
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(Ui.dpI(this@PlayerActivity, 48), 0, Ui.dpI(this@PlayerActivity, 48), 0)
        }
        root.addView(errorView, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // center VLC-style pill OSD (volume, seek preview, scrub tooltip)
        osdPill = TextView(this).apply {
            textSize = 22f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = Ui.dpI(this@PlayerActivity, 28).toFloat()
                setColor(0xD9000000.toInt())
            }
            val p = Ui.dpI(this@PlayerActivity, 20)
            setPadding(p * 2, p, p * 2, p)
            visibility = View.GONE
        }
        root.addView(osdPill, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.CENTER))

        // corner unlock badge shown while controls are locked
        unlockBadge = TextView(this).apply {
            text = "🔓"
            textSize = 22f
            gravity = Gravity.CENTER
            background = GradientDrawable().apply {
                cornerRadius = Ui.dpI(this@PlayerActivity, 24).toFloat()
                setColor(0xD9000000.toInt())
            }
            val p = Ui.dpI(this@PlayerActivity, 14)
            setPadding(p, p, p, p)
            isFocusable = true
            isClickable = true
            visibility = View.GONE
            setOnClickListener { setLocked(false) }
            Ui.scaleOnFocus(this, 1.1f)
        }
        root.addView(unlockBadge, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END).apply {
            topMargin = Ui.dpI(this@PlayerActivity, 16); rightMargin = Ui.dpI(this@PlayerActivity, 16)
        })

        // ---- top bar: ◀ Back | title ......... 🔄 orientation, ⋮ more
        topBar = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            val g = GradientDrawable(GradientDrawable.Orientation.BOTTOM_TOP,
                intArrayOf(0x00141414, 0xA6141414.toInt(), 0xF2141414.toInt()))
            background = g
            val p = Ui.dpI(this@PlayerActivity, 14)
            setPadding(p, p, p, p * 2)
        }
        backBtn = pillBtn("◀ Back") { exitPlayer() }
        topBar.addView(backBtn)
        topTitle = TextView(this).apply {
            textSize = 18f
            setTextColor(Color.WHITE)
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0,
                LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                leftMargin = Ui.dpI(this@PlayerActivity, 12)
                rightMargin = Ui.dpI(this@PlayerActivity, 12)
            }
        }
        topBar.addView(topTitle)
        rotateBtn = pillBtn("🔄") { cycleRotation() }
        topBar.addView(rotateBtn)
        moreBtnTop = pillBtn("⋮") { openOverflowMenu() }
        topBar.addView(moreBtnTop)
        attachHoverPause(topBar)
        topBar.visibility = View.GONE
        root.addView(topBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP))

        // ---- bottom bar: play bar row + action button row
        bottomBar = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val g = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(0x00141414, 0xB3141414.toInt(), 0xF2141414.toInt()))
            background = g
            val p = Ui.dpI(this@PlayerActivity, 14)
            setPadding(p, p * 2, p, p)
        }

        val seekRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL
        }
        timeCur = TextView(this).apply { textSize = 16f; setTextColor(Color.WHITE) }
        seekRow.addView(timeCur)
        seekbar = SeekBar(this).apply {
            max = 1000
            thumbTintList = ColorStateList.valueOf(0xFFFF8A00.toInt())
            progressTintList = ColorStateList.valueOf(0xFFFF8A00.toInt())
            progressBackgroundTintList = ColorStateList.valueOf(0x66FFFFFF)
            isFocusable = true
            isClickable = true
            // API 21+ sizing ONLY: Kotlin's `minHeight =` on a SeekBar compiles
            // to ProgressBar.setMinHeight(int) which exists since API 29 and
            // crashes Android 5.0-9.0 TV boxes with NoSuchMethodError.
            // View.setMinimumHeight (API 1) + vertical padding + a fixed-height
            // LayoutParams give the same comfortable mouse touch target safely.
            minimumHeight = Ui.dpI(this@PlayerActivity, 36)
            setPadding(0, Ui.dpI(this@PlayerActivity, 10), 0, Ui.dpI(this@PlayerActivity, 10))
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: SeekBar, progress: Int, fromUser: Boolean) {
                    if (!fromUser || lengthMs <= 0) return
                    val target = progress.toLong() * lengthMs / 1000
                    timeMs = target
                    timeCur.text = fmt(target)
                    showPill("→ " + fmt(target))          // live timestamp tooltip
                    val now = System.currentTimeMillis()
                    if (now - lastScrubSeekTs > 400) {    // throttled live seek
                        lastScrubSeekTs = now
                        lastSeekTimestamp = SystemClock.elapsedRealtime()
                        applySeekTarget(target, lengthMs)
                    }
                }
                override fun onStartTrackingTouch(sb: SeekBar) {
                    scrubbing = true
                    showOverlay()
                }
                override fun onStopTrackingTouch(sb: SeekBar) {
                    scrubbing = false
                    if (lengthMs > 0) {
                        val target = sb.progress.toLong() * lengthMs / 1000
                        timeMs = target
                        lastSeekTimestamp = SystemClock.elapsedRealtime()
                        applySeekTarget(target, lengthMs)
                        updateOverlay()
                    }
                    scheduleHide()
                }
            })
            layoutParams = LinearLayout.LayoutParams(0,
                Ui.dpI(this@PlayerActivity, 36), 1f).apply {
                leftMargin = Ui.dpI(this@PlayerActivity, 10)
                rightMargin = Ui.dpI(this@PlayerActivity, 10)
            }
        }
        seekRow.addView(seekbar)
        timeTot = TextView(this).apply {
            textSize = 16f
            setTextColor(Color.WHITE)
            isClickable = true
            isFocusable = true
            background = Ui.pillBackground(this@PlayerActivity)
            val p = Ui.dpI(this@PlayerActivity, 8)
            setPadding(p, p / 2, p, p / 2)
            setOnClickListener { showRemaining = !showRemaining; updateOverlay() }
        }
        seekRow.addView(timeTot)
        bottomBar.addView(seekRow)

        btnRowScroll = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false }
        btnRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btnRowScroll.addView(btnRow)
        lockBtn = pillBtn("🔒") { setLocked(true) }
        tracksBtn = pillBtn("💬") { openTrackDialog() }
        rwBtn = pillBtn("⏪ -10s") { seekBy(-10_000) }
        playPauseBtn = bigPillBtn("⏸") { togglePlay(); showOverlay() }
        ffBtn = pillBtn("⏩ +10s") { seekBy(10_000) }
        aspectBtn = pillBtn("⛶") { cycleAspect() }
        moreBtn = pillBtn("⋮") { openOverflowMenu() }
        btnRow.addView(lockBtn)
        btnRow.addView(tracksBtn)
        btnRow.addView(rwBtn)
        btnRow.addView(playPauseBtn)
        btnRow.addView(ffBtn)
        btnRow.addView(aspectBtn)
        btnRow.addView(moreBtn)
        bottomBar.addView(btnRowScroll, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = Ui.dpI(this@PlayerActivity, 6) })
        attachHoverPause(bottomBar)
        bottomBar.visibility = View.GONE
        root.addView(bottomBar, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))

        // ---- media info card (VLC "Media information", top-left)
        infoPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EE1A1F27"))
            val p = Ui.dpI(this@PlayerActivity, 16)
            setPadding(p, p, p, p)
        }
        infoText = TextView(this).apply {
            textSize = 15f
            setTextColor(Color.WHITE)
            setLineSpacing(0f, 1.15f)
        }
        infoPanel.addView(infoText)
        infoPanel.visibility = View.GONE
        root.addView(infoPanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.START).apply {
            topMargin = Ui.dpI(this@PlayerActivity, 60); leftMargin = Ui.dpI(this@PlayerActivity, 24)
        })

        // ---- VLC-style overflow menu panel (top-right, D-pad + mouse list)
        menuPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EE1A1F27"))
            val p = Ui.dpI(this@PlayerActivity, 16)
            setPadding(p, p, p, p)
        }
        menuTitle = TextView(this).apply {
            textSize = 18f; setTextColor(Color.parseColor("#FFD166"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = Ui.dpI(this@PlayerActivity, 10) }
        }
        menuPanel.addView(menuTitle)
        menuList = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        menuPanel.addView(menuList, LinearLayout.LayoutParams(
            Ui.dpI(this@PlayerActivity, 400), LinearLayout.LayoutParams.WRAP_CONTENT))
        menuPanel.visibility = View.GONE
        root.addView(menuPanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.TOP or Gravity.END).apply {
            topMargin = Ui.dpI(this@PlayerActivity, 60); rightMargin = Ui.dpI(this@PlayerActivity, 24)
        })

        // ---- unified two-column track picker dialog (VLC "Audio & Subtitles")
        trackPanel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.parseColor("#EE1A1F27"))
            val p = Ui.dpI(this@PlayerActivity, 16)
            setPadding(p, p, p, p)
        }
        trackTitle = TextView(this).apply {
            textSize = 18f; setTextColor(Color.parseColor("#FFD166"))
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT).apply { bottomMargin = Ui.dpI(this@PlayerActivity, 10) }
        }
        trackPanel.addView(trackTitle)
        val cols = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        audioCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        subCol = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
        }
        cols.addView(audioCol)
        cols.addView(subCol)
        trackPanel.addView(cols)
        trackPanel.visibility = View.GONE
        root.addView(trackPanel, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT,
            Gravity.BOTTOM).apply { bottomMargin = Ui.dpI(this@PlayerActivity, 130) })

        root.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
            handler.post { runCatching { resizeSurface() } }
        }

        setContentView(root)
    }

    /** While the pointer hovers a control bar, the auto-hide timer pauses. */
    private fun attachHoverPause(bar: LinearLayout) {
        bar.setOnHoverListener { _, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_HOVER_ENTER, MotionEvent.ACTION_HOVER_MOVE -> hoveringControls = true
                MotionEvent.ACTION_HOVER_EXIT -> { hoveringControls = false; scheduleHide() }
            }
            false
        }
    }

    // ------------------------------------------------------------ playback

    private fun loadFolderContext() {
        scope.launch {
            try {
                // zero-cache build: always fetched straight from the server
                val listing = folderUrl.takeIf { it.isNotEmpty() }?.let { Repo.loadListing(it) }
                if (listing != null) {
                    videos = Parsers.videosIn(listing.entries)
                    subUrls = Parsers.subtitlesIn(listing.entries).map { it.url }
                    // External subtitles arrive AFTER playback already started
                    // (the listing fetch loses the race with startPlayback), so
                    // attach them here the moment they are known.
                    if (subUrls.isNotEmpty() && mediaPlayer.media != null) {
                        for (s in subUrls) {
                            runCatching {
                                mediaPlayer.addSlave(IMedia.Slave.Type.Subtitle, Uri.parse(s), true)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
        }
    }

    private fun startPlayback(seekMs: Long, allowResume: Boolean = false) {
        pendingSeekMs = seekMs
        if (allowResume && Settings.resumeEnabled) {
            val saved = runCatching { Library.getResume(videoUrl) }.getOrDefault(0L)
            if (saved > 0) {
                pendingSeekMs = saved
                resumeToastPending = true
            }
        }
        swRetryDone = swMode
        watchedMarked = false
        mediaCodecInfo = ""
        errorView.visibility = View.GONE
        bufferView.visibility = View.VISIBLE
        runCatching { mediaPlayer.stop() }
        val media = Media(libVlc, Uri.parse(videoUrl))
        media.setHWDecoderEnabled(!swMode, false)
        media.addOption(":network-caching=1500")
        mediaPlayer.media = media
        // NOTE: no synchronous media.parse(ParseLocal) here — it probes the
        // network stream's headers on the UI thread and freezes old TV boxes
        // for seconds. The codec info is read inside MediaPlayer.Event.Playing
        // instead (VLC has parsed the stream by then).
        media.release()
        mediaPlayer.play()
        applyVolume()
        applyEqualizer()
        // v1.15.6: start clean — no forced OSD on playback start (the video
        // picture stays unblocked; OK still toggles Play/Pause and reveals
        // the controls via okTogglePlay())
    }

    private fun onVlcEvent(event: MediaPlayer.Event) {
        handler.post {
            when (event.type) {
                MediaPlayer.Event.Playing -> {
                    playing = true
                    bufferView.visibility = View.GONE
                    // codec info from the now-parsed stream (no UI-thread parse)
                    runCatching {
                        for (t in mediaPlayer.getVideoTracks()) {
                            if (t is IMedia.VideoTrack) {
                                mediaCodecInfo = runCatching { t.codec }.getOrNull()
                                    ?.takeIf { it.isNotEmpty() } ?: ""
                                break
                            }
                        }
                    }
                    if (pendingSeekMs > 0) {
                        mediaPlayer.time = pendingSeekMs
                        pendingSeekMs = -1L
                    }
                    if (resumeToastPending) {
                        resumeToastPending = false
                        toast("Resumed at " + fmt(timeMs))
                    }
                    enterImmersiveFullscreen()
                    runCatching { resizeSurface() }
                    updateOverlay()
                }
                MediaPlayer.Event.Paused -> {
                    playing = false
                    markWatched()
                    updateOverlay()
                }
                MediaPlayer.Event.TimeChanged -> {
                    // seek race guard: within 450 ms of a seekBy the events
                    // still carry stale PRE-seek timestamps — keep our target
                    // instead of snapping the OSD back to the old position
                    if (SystemClock.elapsedRealtime() - lastSeekTimestamp > 450) {
                        timeMs = event.timeChanged
                    }
                    if (resumeToastPending) {
                        resumeToastPending = false
                        toast("Resumed at " + fmt(timeMs))
                    }
                    markWatched()
                    checkEndOfVideoSleep()
                    updateOverlay()
                }
                MediaPlayer.Event.LengthChanged -> {
                    lengthMs = event.lengthChanged
                    updateOverlay()
                }
                MediaPlayer.Event.EndReached -> {
                    onPlaybackEnded()
                }
                MediaPlayer.Event.EncounteredError -> {
                    if (!swRetryDone) {
                        swMode = true           // fall back to software decoding
                        startPlayback(timeMs)
                    } else {
                        bufferView.visibility = View.GONE
                        errorView.text = "Can't play this file.\nThe server may be busy or the file unsupported.\nPress Back to return."
                        errorView.visibility = View.VISIBLE
                    }
                }
                MediaPlayer.Event.Buffering -> {
                    if (event.buffering < 100f && playing) bufferView.visibility = View.VISIBLE
                    else if (event.buffering >= 100f) bufferView.visibility = View.GONE
                }
            }
        }
    }

    /** Green ✓ badge once the movie is ~fully watched. */
    private fun markWatched() {
        if (watchedMarked) return
        if (lengthMs > 0 && timeMs >= lengthMs * 90 / 100) {
            watchedMarked = true
            Library.setWatched(videoUrl)   // ✓ badge on the folder card
        }
    }

    // ------------------------------------------------------- premium engine

    private fun toast(msg: String) {
        try {
            android.widget.Toast.makeText(applicationContext, msg, android.widget.Toast.LENGTH_SHORT).show()
        } catch (_: Throwable) {
        }
    }

    private fun applyVolume() {
        runCatching { mediaPlayer.setVolume(curVolume) }
        Settings.volBoost = curVolume
    }

    /** D-pad volume: ±10%, 0-200, VLC pill feedback. */
    private fun adjustVolume(delta: Int) {
        curVolume = (curVolume + delta).coerceIn(0, 200)
        applyVolume()
        showPill("🔊 Volume " + curVolume + "%")
    }

    private fun applyEqualizer() {
        val idx = Settings.eqPreset
        if (idx < 0 || idx >= eqGains.size) {
            runCatching { mediaPlayer.setEqualizer(null) }
            return
        }
        runCatching {
            val eq = MediaPlayer.Equalizer.create()
            eq.setPreAmp(12f)
            val gains = eqGains[idx]
            val bands = runCatching { MediaPlayer.Equalizer.getBandCount() }.getOrDefault(gains.size)
            for (b in 0 until minOf(bands, gains.size)) eq.setAmp(b, gains[b])
            mediaPlayer.setEqualizer(eq)
        }
    }

    /** End of stream: clear resume, mark watched, then honour repeat/auto-next. */
    private fun onPlaybackEnded() {
        runCatching { Library.clearResume(videoUrl) }
        Library.setWatched(videoUrl)
        when (Settings.repeatMode) {
            1 -> startPlayback(0L)                       // repeat the same video
            2 -> if (!playNeighbor(1, wrap = true)) exitPlayer()   // loop the folder
            else -> if (!(Settings.autoNext && playNeighbor(1))) exitPlayer()
        }
    }

    /** Save the interrupted position (Back / Stop / backgrounding). */
    private fun saveResume() {
        if (!Settings.resumeEnabled) return
        if (lengthMs <= 0 || timeMs < 30_000L) return
        if (timeMs >= lengthMs * 95 / 100) return
        runCatching { Library.setResume(videoUrl, timeMs) }
    }

    /** Sleep timer: pause playback when the countdown fires. */
    private val sleepRunnable = Runnable {
        sleepEndAt = 0
        sleepMinutes = 0
        runCatching { if (playing) mediaPlayer.pause() }
        toast("Sleep timer: playback paused")
        updateOverlay()
    }

    private fun armSleep(minutes: Int) {
        handler.removeCallbacks(sleepRunnable)
        sleepEndOfVideo = false
        sleepMinutes = minutes
        if (minutes <= 0) {
            sleepEndAt = 0
            toast("Sleep timer off")
        } else {
            sleepEndAt = System.currentTimeMillis() + minutes * 60_000L
            handler.postDelayed(sleepRunnable, minutes * 60_000L)
            toast("Sleep timer: $minutes min")
        }
        updateOverlay()
    }

    private fun armSleepEndOfVideo() {
        handler.removeCallbacks(sleepRunnable)
        sleepEndAt = 0
        sleepMinutes = -1
        sleepEndOfVideo = true
        toast("Sleep timer: end of video")
        updateOverlay()
    }

    private fun checkEndOfVideoSleep() {
        if (!sleepEndOfVideo) return
        if (lengthMs > 0 && timeMs >= lengthMs * 97 / 100) {
            sleepEndOfVideo = false
            runCatching { if (playing) mediaPlayer.pause() }
            toast("Sleep timer: paused near end of video")
        }
    }

    /** Frame stepping: advance one frame's worth of time (~24 fps) while paused. */
    private fun frameStep() {
        runCatching {
            if (playing) mediaPlayer.pause()
            handler.postDelayed({ runCatching { mediaPlayer.time = timeMs + 41 } }, 150)
        }
        showPill("⏭ Frame +1")
    }

    // ----------------------------------------------------------------- OSD

    private fun showOverlay() {
        if (locked) return
        overlayShown = true
        topBar.visibility = View.VISIBLE
        bottomBar.visibility = View.VISIBLE
        topTitle.text = prettyTitle
        updateOverlay()
        scheduleHide()
        // VLC auto-focuses the Play/Pause button when controls appear
        val f = currentFocus
        if (f == null || (f !== seekbar && f !== timeTot && f.parent !== btnRow && f.parent !== topBar)) {
            playPauseBtn.requestFocus()
        }
    }

    private fun hideOverlay() {
        overlayShown = false
        runCatching { currentFocus?.clearFocus() }
        topBar.visibility = View.GONE
        bottomBar.visibility = View.GONE
        handler.removeCallbacks(overlayHideRunnable)
    }

    private fun scheduleHide() {
        handler.removeCallbacks(overlayHideRunnable)
        handler.postDelayed(overlayHideRunnable, 4000)
    }

    private fun showPill(text: String) {
        osdPill.text = text
        osdPill.visibility = View.VISIBLE
        handler.removeCallbacks(pillHideRunnable)
        handler.postDelayed(pillHideRunnable, 900)
    }

    private fun updateOverlay() {
        topTitle.text = prettyTitle
        timeCur.text = fmt(timeMs)
        timeTot.text = if (lengthMs > 0) {
            if (showRemaining) "-" + fmt(lengthMs - timeMs) else fmt(lengthMs)
        } else "…"
        if (lengthMs > 0 && !scrubbing) {
            seekbar.progress = (timeMs * 1000 / lengthMs).toInt().coerceIn(0, 1000)
        }
        runCatching { playPauseBtn.text = if (playing) "⏸" else "▶" }
    }

    /** Clean parsed title + quality badges instead of the raw file name. */
    private fun buildPrettyTitle() {
        val raw = titleText.substringBeforeLast('.')
        val info = runCatching { Parsers.parseMovieName(raw) }.getOrNull()
        prettyTitle = if (info?.parsed == true) {
            listOfNotNull(info.title, info.year?.let { "($it)" }).joinToString(" ")
        } else {
            raw.replace('.', ' ').replace('_', ' ').trim()
        }
        val b = ArrayList<String>()
        info?.quality?.let { b.add(it) }
        info?.source?.let { b.add(it) }
        val up = raw.uppercase(Locale.US)
        if (up.contains("HEVC") || up.contains("X265") || up.contains("H265")) b.add("HEVC")
        if (up.contains("10BIT")) b.add("10bit")
        if (up.contains("AAC")) b.add("AAC")
        if (up.contains("5.1") || up.contains("AC3") || up.contains("DD5")) b.add("5.1")
        if (up.contains("ESUB") || up.contains("ESUBS")) b.add("ESub")
        if (info?.dualAudio == true) b.add("Dual Audio")
        badgeLine = b.joinToString(" • ")
    }

    private fun fmt(ms: Long): String {
        val total = (ms / 1000).coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    // ------------------------------------------------------------- locking

    /** VLC screen lock: all input ignored, only the corner 🔓 badge works. */
    private fun setLocked(l: Boolean) {
        locked = l
        if (l) {
            hideOverlay()
            closeMenu()
            closeTrackDialog()
            infoPanel.visibility = View.GONE
            unlockBadge.visibility = View.VISIBLE
            unlockBadge.requestFocus()
            toast("Controls locked")
        } else {
            unlockBadge.visibility = View.GONE
            toast("Controls unlocked")
            showOverlay()
        }
    }

    // --------------------------------------------------------------- seek

    /**
     * Reliable ±seek for LibVLC 3.6.5 over HTTP/FTP streams:
     * - checks isSeekable first (an unseekable stream would just stall);
     * - when the duration is known, applies the target via BOTH time and
     *   position — setting only `time` can snap back or stall on network
     *   MKV/MP4 streams;
     * - falls back to time-only when the length is not yet reported;
     * - stamps lastSeekTimestamp so stale TimeChanged events are ignored;
     * - shows the center seek badge, cumulative on rapid taps, and resets
     *   the 4-second OSD auto-hide timer.
     */
    private fun seekBy(deltaMs: Long) {
        val seekable = runCatching { mediaPlayer.isSeekable }.getOrDefault(false)
        if (!seekable) return
        val total = runCatching { mediaPlayer.length }.getOrDefault(lengthMs)
        val current = runCatching { mediaPlayer.time }.getOrDefault(timeMs)
        val target = if (total > 0) {
            (current + deltaMs).coerceIn(0L, (total - 1000L).coerceAtLeast(0L))
        } else {
            (current + deltaMs).coerceAtLeast(0L)
        }
        if (total > 0) lengthMs = total
        timeMs = target
        lastSeekTimestamp = SystemClock.elapsedRealtime()
        // rapid taps accumulate into one badge: +00:10 → +00:20 → +00:30 …
        val now = SystemClock.elapsedRealtime()
        if (now - seekBurstStartTs <= 800) seekBurstDeltaMs += deltaMs
        else { seekBurstStartTs = now; seekBurstDeltaMs = deltaMs }
        applySeekTarget(target, total)
        updateOverlay()          // SeekBar progress + 00:00 timer immediately
        showPill((if (seekBurstDeltaMs >= 0) "+" else "−") +
            fmtOfSeconds(kotlin.math.abs(seekBurstDeltaMs) / 1000))
        if (overlayShown) {
            // OSD already open: keep it and reset the 4-second auto-hide timer
            scheduleHide()
        }
        // VLC behaviour: when the OSD is HIDDEN a seek shows only the center
        // seek pill badge (+00:10 / −00:10) — the full OSD does not pop open
    }

    /** Apply a seek target the network-stream-safe way (time + position). */
    private fun applySeekTarget(target: Long, total: Long) {
        runCatching {
            mediaPlayer.time = target
            if (total > 0) {
                mediaPlayer.position = (target.toFloat() / total.toFloat()).coerceIn(0f, 0.999f)
            }
        }
    }

    private fun fmtOfSeconds(sec: Long): String {
        val h = sec / 3600
        val m = (sec % 3600) / 60
        val s = sec % 60
        return if (h > 0) String.format(Locale.US, "%d:%02d:%02d", h, m, s)
        else String.format(Locale.US, "%02d:%02d", m, s)
    }

    private fun seekStepMs(repeat: Int): Long = when {
        repeat <= 1 -> 10_000L
        repeat <= 4 -> 30_000L
        repeat <= 9 -> 60_000L
        else -> 120_000L
    }

    /** True when an action pill (not the seekbar/time) has focus. */
    private fun osdFocusOnButton(): Boolean {
        if (!overlayShown) return false
        val f = currentFocus ?: return false
        return f !== seekbar && f !== timeTot
    }

    // ----------------------------------------------------------- next/prev

    /** Switch to a neighbouring video in the folder; true when one started. */
    private fun playNeighbor(delta: Int, wrap: Boolean = false): Boolean {
        if (videos.size < 2) return false
        val idx = videos.indexOfFirst { it.url == videoUrl }
        if (idx < 0) return false
        val next = if (wrap) (idx + delta + videos.size) % videos.size
                   else (idx + delta).coerceIn(0, videos.size - 1)
        if (next == idx) return false
        videoUrl = videos[next].url
        titleText = videos[next].name
        buildPrettyTitle()
        timeMs = 0
        lengthMs = 0
        swMode = false
        startPlayback(0L)
        return true
    }

    // ----------------------------------------------------- rotation/aspect

    private fun cycleRotation() {
        rotMode = (rotMode + 1) % rotNames.size
        runCatching { requestedOrientation = rotOrientations[rotMode] }
        toast("Orientation: " + rotNames[rotMode])
    }

    private fun cycleAspect() {
        aspectMode = (aspectMode + 1) % aspectNames.size
        runCatching { resizeSurface() }
        toast("Aspect: " + aspectNames[aspectMode])
        showOverlay()
    }

    // ------------------------------------------------------ overflow menu

    private fun openOverflowMenu() {
        closeTrackDialog()
        infoPanel.visibility = View.GONE
        menuStack.clear()
        pushMenuPage("More Options", buildOverflowEntries())
    }

    private fun buildOverflowEntries(): List<MenuEntry> {
        val out = ArrayList<MenuEntry>()
        out.add(MenuEntry("Playback Speed") { pushMenuPage("Playback Speed", buildSpeedEntries()) })
        out.add(MenuEntry("Jump to Time") { closeMenu(); showJumpDialog() })
        out.add(MenuEntry("Sleep Timer") { pushMenuPage("Sleep Timer", buildSleepEntries()) })
        out.add(MenuEntry("Equalizer") { pushMenuPage("Equalizer", buildEqEntries()) })
        out.add(MenuEntry("Audio Boost (Volume)") { pushMenuPage("Audio Boost (Volume)", buildBoostEntries()) })
        out.add(MenuEntry("Repeat / Loop") { pushMenuPage("Repeat / Loop", buildRepeatEntries()) })
        out.add(MenuEntry(if (Settings.autoNext) "Auto-play next: On  ✓" else "Auto-play next: Off") {
            Settings.autoNext = !Settings.autoNext
            rebuildMenu(); updateOverlay()
        })
        out.add(MenuEntry(if (Settings.resumeEnabled) "Resume positions: On  ✓" else "Resume positions: Off") {
            Settings.resumeEnabled = !Settings.resumeEnabled
            rebuildMenu()
        })
        out.add(MenuEntry("Frame Step (pause first)") { closeMenu(); frameStep() })
        out.add(MenuEntry("Media Information") { closeMenu(); toggleInfoPanel() })
        out.add(MenuEntry("Restart from beginning") {
            runCatching { Library.clearResume(videoUrl) }
            closeMenu(); startPlayback(0L)
        })
        return out
    }

    private fun buildSpeedEntries(): List<MenuEntry> {
        val speeds = arrayOf(0.5f, 0.75f, 1.0f, 1.25f, 1.5f, 2.0f)
        val cur = runCatching { mediaPlayer.rate }.getOrDefault(1.0f)
        return speeds.map { s ->
            MenuEntry(if (kotlin.math.abs(s - cur) < 0.01f) "$s x  ✓" else "$s x") {
                runCatching { mediaPlayer.rate = s }
                closeMenu(); updateOverlay(); showOverlay()
            }
        }
    }

    private fun buildSleepEntries(): List<MenuEntry> {
        val out = ArrayList<MenuEntry>()
        out.add(MenuEntry(if (!sleepEndOfVideo && sleepMinutes == 0) "Off  ✓" else "Off") {
            armSleep(0); rebuildMenu(); showOverlay()
        })
        val choices = intArrayOf(15, 30, 45, 60)
        for (m in choices) {
            out.add(MenuEntry(if (!sleepEndOfVideo && sleepMinutes == m) "$m min  ✓" else "$m min") {
                armSleep(m); rebuildMenu(); showOverlay()
            })
        }
        out.add(MenuEntry(if (sleepEndOfVideo) "End of video  ✓" else "End of video") {
            armSleepEndOfVideo(); rebuildMenu(); showOverlay()
        })
        return out
    }

    private fun buildEqEntries(): List<MenuEntry> {
        val out = ArrayList<MenuEntry>()
        out.add(MenuEntry(if (Settings.eqPreset < 0) "Equalizer Off  ✓" else "Equalizer Off") {
            Settings.eqPreset = -1
            applyEqualizer(); rebuildMenu(); updateOverlay(); showOverlay()
        })
        for (i in eqNames.indices) {
            out.add(MenuEntry(if (Settings.eqPreset == i) eqNames[i] + "  ✓" else eqNames[i]) {
                Settings.eqPreset = i
                applyEqualizer(); rebuildMenu(); updateOverlay(); showOverlay()
            })
        }
        return out
    }

    private fun buildBoostEntries(): List<MenuEntry> {
        return boostLevels.map { v ->
            MenuEntry(if (curVolume == v) "$v%  ✓" else "$v%") {
                curVolume = v
                applyVolume()
                showPill("🔊 Volume " + curVolume + "%")
                rebuildMenu(); showOverlay()
            }
        }
    }

    private fun buildRepeatEntries(): List<MenuEntry> {
        return repeatNames.indices.map { i ->
            MenuEntry(if (Settings.repeatMode == i) repeatNames[i] + "  ✓" else repeatNames[i]) {
                Settings.repeatMode = i
                toast("Repeat: " + repeatNames[i])
                rebuildMenu(); updateOverlay(); showOverlay()
            }
        }
    }

    private fun pushMenuPage(title: String, entries: List<MenuEntry>) {
        menuOpen = true
        menuStack.add(title to entries)
        menuSelection = 0
        rebuildMenu()
        menuPanel.visibility = View.VISIBLE
        showOverlay()
    }

    private fun popMenuPage() {
        if (menuStack.size > 1) {
            menuStack.removeAt(menuStack.size - 1)
            menuSelection = 0
            rebuildMenu()
        } else {
            closeMenu()
        }
    }

    private fun closeMenu() {
        menuOpen = false
        menuStack.clear()
        menuPanel.visibility = View.GONE
    }

    private fun rebuildMenu() {
        val page = menuStack.lastOrNull()
        menuTitle.text = page?.first ?: ""
        menuItems = page?.second ?: emptyList()
        menuList.removeAllViews()
        for (i in menuItems.indices) {
            val e = menuItems[i]
            val row = TextView(this).apply {
                text = (if (i == menuSelection) "▶ " else "   ") + e.label
                textSize = 18f
                setTextColor(if (e.isOff) Color.parseColor("#777F8A") else Color.WHITE)
                val p = Ui.dpI(this@PlayerActivity, 8)
                setPadding(p, p / 2, p, p / 2)
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                // mouse / air-mouse support: click a menu row directly
                // (D-pad navigation works alongside via dispatchKeyEvent)
                isFocusable = true
                isClickable = true
                setOnClickListener { menuSelection = i; rebuildMenu(); e.action() }
                Ui.scaleOnFocus(this, 1.03f)
                setOnHoverListener { v, ev ->
                    v.setBackgroundColor(
                        if (ev.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
                            ev.actionMasked == MotionEvent.ACTION_HOVER_MOVE) 0x22FFFFFF else Color.TRANSPARENT)
                    false
                }
            }
            menuList.addView(row)
        }
    }

    // ------------------------------------------------------ track dialog

    private fun openTrackDialog() {
        closeMenu()
        trackOpen = true
        trackCol = 0
        trackSel[0] = 0
        trackSel[1] = 0
        rebuildTrackDialog()
        trackPanel.visibility = View.VISIBLE
        showOverlay()
    }

    private fun closeTrackDialog() {
        trackOpen = false
        trackPanel.visibility = View.GONE
    }

    private fun rebuildTrackDialog() {
        trackTitle.text = "Audio & Subtitles   (◀▶ column · ▲▼ item · OK select)"
        val audio = ArrayList<MenuEntry>()
        val subs = ArrayList<MenuEntry>()

        val aTracks = runCatching { mediaPlayer.audioTracks }.getOrNull() ?: arrayOf()
        val aCur = runCatching { mediaPlayer.audioTrack }.getOrDefault(-1)
        for (t in aTracks) {
            audio.add(MenuEntry(trackLabel(t, aCur == t.id)) {
                runCatching { mediaPlayer.audioTrack = t.id }
                rebuildTrackDialog()
            })
        }
        audio.add(MenuEntry(if (aCur == -1) "Disable  ✓" else "Disable") {
            runCatching { mediaPlayer.audioTrack = -1 }
            rebuildTrackDialog()
        })
        audio.add(MenuEntry("Audio delay −50ms") {
            runCatching { mediaPlayer.audioDelay = (mediaPlayer.audioDelay ?: 0L) - 50_000L }
            rebuildTrackDialog()
        })
        audio.add(MenuEntry("Audio delay +50ms") {
            runCatching { mediaPlayer.audioDelay = (mediaPlayer.audioDelay ?: 0L) + 50_000L }
            rebuildTrackDialog()
        })

        val sTracks = runCatching { mediaPlayer.spuTracks }.getOrNull() ?: arrayOf()
        val sCur = runCatching { mediaPlayer.spuTrack }.getOrDefault(-1)
        subs.add(MenuEntry(if (sCur == -1) "Disable  ✓" else "Disable") {
            runCatching { mediaPlayer.spuTrack = -1 }
            rebuildTrackDialog()
        })
        for (t in sTracks) {
            subs.add(MenuEntry(trackLabel(t, sCur == t.id)) {
                runCatching { mediaPlayer.spuTrack = t.id }
                rebuildTrackDialog()
            })
        }
        subs.add(MenuEntry("Subtitle delay −50ms") {
            runCatching { mediaPlayer.spuDelay = (mediaPlayer.spuDelay ?: 0L) - 50_000L }
            rebuildTrackDialog()
        })
        subs.add(MenuEntry("Subtitle delay +50ms") {
            runCatching { mediaPlayer.spuDelay = (mediaPlayer.spuDelay ?: 0L) + 50_000L }
            rebuildTrackDialog()
        })
        val sizes = arrayOf("Small", "Normal", "Large", "Huge")
        for (i in sizes.indices) {
            subs.add(MenuEntry(if (Settings.subSizeIdx == i) "Size: " + sizes[i] + "  ✓" else "Size: " + sizes[i]) {
                Settings.subSizeIdx = i
                applySubtitleSize()
                rebuildTrackDialog()
            })
        }

        trackLists = listOf(audio, subs)
        audioCol.removeAllViews()
        subCol.removeAllViews()
        val cols = listOf(audioCol, subCol)
        for (c in 0..1) {
            val list = trackLists[c]
            for (i in list.indices) {
                val e = list[i]
                val sel = c == trackCol && i == trackSel[c]
                val row = TextView(this).apply {
                    text = (if (sel) "▶ " else if (c == trackCol) "   " else "    ") + e.label
                    textSize = 17f
                    setTextColor(when {
                        sel -> Color.WHITE
                        e.isOff -> Color.parseColor("#777F8A")
                        else -> Color.parseColor("#C8CDD4")
                    })
                    val p = Ui.dpI(this@PlayerActivity, 6)
                    setPadding(p, p / 2, p, p / 2)
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                    // mouse / air-mouse support: click a track, delay or size row
                    // (D-pad column/item navigation works alongside)
                    isFocusable = true
                    isClickable = true
                    setOnClickListener { trackCol = c; trackSel[c] = i; e.action() }
                    Ui.scaleOnFocus(this, 1.03f)
                    setOnHoverListener { v, ev ->
                        v.setBackgroundColor(
                            if (ev.actionMasked == MotionEvent.ACTION_HOVER_ENTER ||
                                ev.actionMasked == MotionEvent.ACTION_HOVER_MOVE) 0x22FFFFFF else Color.TRANSPARENT)
                        false
                    }
                }
                cols[c].addView(row)
            }
        }
    }

    private fun trackLabel(t: MediaPlayer.TrackDescription, current: Boolean): String =
        (if (current) "✓ " else "") + (t.name ?: "Track " + t.id)

    // -------------------------------------------------- jump to time dialog

    private fun showJumpDialog() {
        val input = EditText(this).apply {
            hint = "HH:MM:SS  or  MM:SS"
            inputType = InputType.TYPE_CLASS_DATETIME
            textSize = 18f
            setSingleLine(true)
        }
        AlertDialog.Builder(this)
            .setTitle("Jump to Time")
            .setMessage("Enter the timestamp to jump to, e.g. 1:23:45")
            .setView(input)
            .setPositiveButton("Jump") { _, _ ->
                val target = parseTimestamp(input.text.toString())
                if (target >= 0 && lengthMs > 0) {
                    timeMs = target.coerceIn(0, lengthMs - 500)
                    runCatching { mediaPlayer.time = timeMs }
                    updateOverlay()
                    showPill("→ " + fmt(timeMs))
                }
                showOverlay()
            }
            .setNegativeButton("Cancel") { _, _ -> showOverlay() }
            .show()
    }

    private fun parseTimestamp(s: String): Long {
        val parts = s.trim().split(":")
        return try {
            when (parts.size) {
                3 -> (parts[0].toLong() * 3600 + parts[1].toLong() * 60 + parts[2].toLong()) * 1000
                2 -> (parts[0].toLong() * 60 + parts[1].toLong()) * 1000
                else -> -1L
            }
        } catch (_: Throwable) {
            -1L
        }
    }

    // ------------------------------------------------------- media info

    private fun toggleInfoPanel() {
        if (infoPanel.visibility == View.VISIBLE) {
            infoPanel.visibility = View.GONE
            return
        }
        infoText.text = buildInfoText()
        infoPanel.visibility = View.VISIBLE
        showOverlay()
    }

    private fun buildInfoText(): String {
        val sb = StringBuilder()
        sb.append("Title: ").append(titleText).append('\n')
        if (videoWidth > 0) {
            sb.append("Resolution: ").append(videoWidth).append('×').append(videoHeight)
            if (videoSarNum != videoSarDen) sb.append("  (SAR ").append(videoSarNum).append(':').append(videoSarDen).append(')')
            sb.append('\n')
        }
        if (mediaCodecInfo.isNotEmpty()) sb.append("Video: ").append(mediaCodecInfo).append('\n')
        if (lengthMs > 0) sb.append("Duration: ").append(fmt(lengthMs)).append('\n')
        val speed = runCatching { mediaPlayer.rate }.getOrDefault(1.0f)
        sb.append("Speed: ").append(speed).append("x   Aspect: ").append(aspectNames[aspectMode]).append('\n')
        sb.append("EQ: ").append(if (Settings.eqPreset >= 0) eqNames[Settings.eqPreset] else "Off")
        sb.append("   Volume: ").append(curVolume).append('%').append('\n')
        sb.append("Repeat: ").append(repeatNames[Settings.repeatMode])
        sb.append("   Auto-next: ").append(if (Settings.autoNext) "On" else "Off").append('\n')
        if (sleepEndAt > 0) {
            val left = ((sleepEndAt - System.currentTimeMillis()) / 60_000L).coerceAtLeast(0)
            sb.append("Sleep timer: ").append(left).append(" min left\n")
        } else if (sleepEndOfVideo) {
            sb.append("Sleep timer: end of video\n")
        }
        val ac = runCatching { mediaPlayer.audioTracks.size }.getOrDefault(0)
        val sc = runCatching { mediaPlayer.spuTracks.size }.getOrDefault(0)
        sb.append("Audio tracks: ").append(ac).append("   Subtitle tracks: ").append(sc).append('\n')
        if (badgeLine.isNotEmpty()) sb.append("Tags: ").append(badgeLine).append('\n')
        sb.append("URL: ").append(videoUrl)
        return sb.toString()
    }

    // ------------------------------------------------------------- keys

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // (the old duplicate "any key shows the controls" block was removed in
        // v1.15.6: it ran BEFORE the seek-key filter below and popped the
        // header/footer open on every Left/Right/Rewind/FF seek. Only the
        // isSeekKey/isOkKey-filtered block near the OK handling remains.)

        // ---- locked mode: only the corner unlock badge works
        if (locked) {
            if (event.action == KeyEvent.ACTION_DOWN &&
                (event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER || event.keyCode == KeyEvent.KEYCODE_ENTER) &&
                currentFocus === unlockBadge) {
                setLocked(false)
                return true
            }
            return true   // swallow everything else while locked
        }

        // ---- overflow menu navigation (D-pad + mouse)
        if (menuOpen) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (menuSelection > 0) { menuSelection--; rebuildMenu() }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        if (menuSelection < menuItems.size - 1) { menuSelection++; rebuildMenu() }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        if (menuItems.isNotEmpty()) {
                            menuItemsenuSelection.coerceAtMost(menuItems.size - 1)].action()
                        }
                        return true
                    }
                    KeyEvent.KEYCODE_BACK -> { popMenuPage(); return true }
                }
            }
            return super.dispatchKeyEvent(event)
        }

        // ---- track dialog navigation: ◀▶ column, ▲▼ item, OK select
        if (trackOpen) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_DPAD_LEFT -> {
                        if (trackCol > 0) { trackCol = 0; rebuildTrackDialog() }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_RIGHT -> {
                        if (trackCol < 1) { trackCol = 1; rebuildTrackDialog() }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_UP -> {
                        if (trackSel[trackCol] > 0) { trackSel[trackCol]--; rebuildTrackDialog() }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_DOWN -> {
                        val size = trackLists.getOrNull(trackCol)?.size ?: 0
                        if (trackSel[trackCol] < size - 1) { trackSel[trackCol]++; rebuildTrackDialog() }
                        return true
                    }
                    KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        trackLists.getOrNull(trackCol)?.getOrNull(trackSel[trackCol])?.let { it.action() }
                        return true
                    }
                    KeyEvent.KEYCODE_BACK -> { closeTrackDialog(); showOverlay(); return true }
                }
            }
            return super.dispatchKeyEvent(event)
        }

        // ---- media info open: any OK/Back closes it
        if (infoPanel.visibility == View.VISIBLE) {
            if (event.action == KeyEvent.ACTION_DOWN) {
                when (event.keyCode) {
                    KeyEvent.KEYCODE_BACK, KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                        infoPanel.visibility = View.GONE
                        showOverlay(); return true
                    }
                }
            }
            return super.dispatchKeyEvent(event)
        }

        // ---- remote activity keeps the OSD alive (VLC): any non-seek,
        // non-OK key reveals the controls when hidden, or extends the
        // auto-hide timer while they are up. Seek keys (Left/Right/Rewind/FF)
        // stay SILENT: they seek with only the center pill badge and never
        // pop the header/footer open. OK-type keys are excluded because their
        // own cases below already show the OSD with the right focus.
        if (event.action == KeyEvent.ACTION_DOWN && event.repeatCount == 0) {
            val isSeekKey = event.keyCode == KeyEvent.KEYCODE_DPAD_LEFT ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_RIGHT ||
                event.keyCode == KeyEvent.KEYCODE_MEDIA_REWIND ||
                event.keyCode == KeyEvent.KEYCODE_MEDIA_FAST_FORWARD
            val isOkKey = event.keyCode == KeyEvent.KEYCODE_DPAD_CENTER ||
                event.keyCode == KeyEvent.KEYCODE_ENTER ||
                event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY ||
                event.keyCode == KeyEvent.KEYCODE_MEDIA_PAUSE ||
                event.keyCode == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_UP ||
                event.keyCode == KeyEvent.KEYCODE_DPAD_DOWN
            if (event.keyCode != KeyEvent.KEYCODE_BACK && !isSeekKey && !isOkKey) {
                if (!locked && !menuOpen && !trackOpen && !overlayShown) showOverlay()
                else if (overlayShown) scheduleHide()
            }
        }

        // ---- OK = play/pause (live VLC for Android TV): the very first OK
        // click toggles playback immediately (on ACTION_DOWN); the focused
        // OSD button is never double-fired and the ⏸/▶ badge confirms it
        if (event.action == KeyEvent.ACTION_DOWN) {
            when (event.keyCode) {
                KeyEvent.KEYCODE_DPAD_CENTER, KeyEvent.KEYCODE_ENTER -> {
                    if (osdFocusOnButton()) return super.dispatchKeyEvent(event)  // click focused pill
                    if (currentFocus === seekbar) {
                        okTogglePlay(); return true   // VLC: OK on the bar toggles play
                    }
                    if (currentFocus === timeTot) {
                        showRemaining = !showRemaining; updateOverlay(); return true
                    }
                    if (event.repeatCount == 0) okTogglePlay()  // first press only
                    return true
                }
                KeyEvent.KEYCODE_DPAD_LEFT -> {
                    if (osdFocusOnButton()) return super.dispatchKeyEvent(event)   // move between pills
                    // D-pad seek on the play bar (accelerating) or on the video
                    seekBy(-seekStepMs(event.repeatCount))
                    return true
                }
                KeyEvent.KEYCODE_DPAD_RIGHT -> {
                    if (osdFocusOnButton()) return super.dispatchKeyEvent(event)
                    seekBy(seekStepMs(event.repeatCount))
                    return true
                }
                KeyEvent.KEYCODE_DPAD_UP -> {
                    // on the very top row there is nothing to navigate above —
                    // VLC gives Up = volume up there (Down still navigates into
                    // the bar, and from the bar Up navigates back up)
                    if (currentFocus?.parent === topBar) { adjustVolume(10); return true }
                    if (osdFocusOnButton() || currentFocus === seekbar || currentFocus === timeTot) {
                        return super.dispatchKeyEvent(event)   // navigate up into the top bar
                    }
                    if (!overlayShown) {
                        showOverlay()   // remote Up/Down reveals the controls,
                        return true     // focused on the center Play/Pause button
                    }
                    adjustVolume(10)                            // VLC: Up = volume up
                    return true
                }
                KeyEvent.KEYCODE_DPAD_DOWN -> {
                    // on the bottom action row nothing lies below — VLC gives
                    // Down = volume down there (Up still navigates back up)
                    if (currentFocus?.parent === btnRow) { adjustVolume(-10); return true }
                    if (osdFocusOnButton() || currentFocus === seekbar || currentFocus === timeTot) {
                        return super.dispatchKeyEvent(event)   // navigate down into the button row
                    }
                    if (!overlayShown) {
                        showOverlay()   // remote Up/Down reveals the controls,
                        return true     // focused on the center Play/Pause button
                    }
                    adjustVolume(-10)                           // VLC: Down = volume down
                    return true
                }
                KeyEvent.KEYCODE_MEDIA_PLAY -> { if (!playing) okTogglePlay(); return true }
                KeyEvent.KEYCODE_MEDIA_PAUSE -> { if (playing) okTogglePlay(); return true }
                KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> { okTogglePlay(); return true }
                KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> { seekBy(10_000); return true }
                KeyEvent.KEYCODE_MEDIA_REWIND -> { seekBy(-10_000); return true }
                KeyEvent.KEYCODE_MEDIA_NEXT -> { playNeighbor(1); return true }
                KeyEvent.KEYCODE_MEDIA_PREVIOUS -> { playNeighbor(-1); return true }
                KeyEvent.KEYCODE_MEDIA_STOP -> { exitPlayer(); return true }
                KeyEvent.KEYCODE_BACK -> {
                    // VLC: Back first hides the OSD, second press exits cleanly
                    if (overlayShown) { hideOverlay(); return true }
                    exitPlayer()
                    return true
                }
            }
        }
        return super.dispatchKeyEvent(event)
    }

    /** Any mouse movement over the video re-shows the controls (VLC behaviour). */
    override fun onGenericMotionEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_HOVER_MOVE && !locked) {
            if (!overlayShown) showOverlay() else scheduleHide()
        }
        return super.onGenericMotionEvent(event)
    }

    /**
     * VLC TV OK key: immediate play/pause with the center ⏸/▶ badge. The OSD
     * bar comes up focused on the CENTER Play/Pause button (never a random
     * control) and auto-hides 4 s later — the focused Play/Pause pill is the
     * one button a follow-up OK is allowed to press, so pause ⇄ resume just
     * works without double-firing anything else.
     */
    private fun okTogglePlay() {
        val willPause = playing
        togglePlay()
        playing = !willPause        // optimistic; VLC Playing/Paused events confirm
        showPill(if (playing) "▶" else "⏸")
        showOverlay()
    }

    private fun togglePlay() {
        runCatching {
            if (playing) mediaPlayer.pause() else mediaPlayer.play()
        }
    }

    // ------------------------------------------------- subtitle size (premium)

    /**
     * Subtitle text size S/N/L/H. The LibVLC 3.6.5 Java binding has no live
     * subtitle-size setter, so apply it through the engine option and restart
     * the stream at the current position (only when the size actually changes
     * mid-playback).
     */
    private fun applySubtitleSize() {
        val rel = subRelSizes[Settings.subSizeIdx.coerceIn(0, subRelSizes.size - 1)]
        if (currentSubRel == rel) return
        val at = timeMs
        currentSubRel = rel
        runCatching {
            mediaPlayer.stop()
            mediaPlayer.release()
            libVlc.release()
            libVlc = LibVLC(this, arrayListOf(
                "--no-drop-late-frames",
                "--avcodec-hw=any",
                "--audio-time-stretch",
                "--no-osd",
                "--sub-margin=80",
                "--freetype-rel-fontsize=$rel"
            ))
            mediaPlayer = MediaPlayer(libVlc)
            mediaPlayer.setEventListener(::onVlcEvent)
            mediaPlayer.setVideoScale(MediaPlayer.ScaleType.SURFACE_BEST_FIT)
            mediaPlayer.vlcVout.setVideoView(surface)
            mediaPlayer.vlcVout.attachViews(this)
        }
        startPlayback(at)
        if (subUrls.isNotEmpty()) {
            for (s in subUrls) {
                runCatching { mediaPlayer.addSlave(IMedia.Slave.Type.Subtitle, Uri.parse(s), true) }
            }
        }
    }

    // ------------------------------------------------------- misc lifecycle

    /** True once the LibVLC engine has been torn down (idempotence guard). */
    private var released = false

    /**
     * Immediate synchronous LibVLC teardown. `finish()` alone does NOT stop
     * playback — onDestroy can lag behind for seconds on old TV boxes, and
     * LibVLC's native audio thread keeps playing the movie over the browser.
     * Every exit path (Back / ◀ Back / Stop / end-of-video) tears the engine
     * down HERE, so the audio dies with the screen.
     */
    private fun releasePlayer() {
        if (released) return
        released = true
        playing = false
        handler.removeCallbacksAndMessages(null)
        scope.cancel()
        runCatching { mediaPlayer.setEventListener(null) }
        runCatching { mediaPlayer.setVolume(0) }
        runCatching { mediaPlayer.stop() }
        runCatching {
            if (mediaPlayer.vlcVout.areViewsAttached()) {
                mediaPlayer.vlcVout.detachViews()
            }
        }
        runCatching { mediaPlayer.release() }
        runCatching { libVlc.release() }
    }

    /** Mark watched, save resume, kill the audio NOW, then close the screen. */
    private fun exitPlayer() {
        markWatched()
        saveResume()
        releasePlayer()
        finish()
    }

    override fun onPause() {
        super.onPause()
        // the instant the activity begins closing, kill the native audio —
        // without this the sound keeps playing until onDestroy eventually fires
        if (isFinishing) releasePlayer()
    }

    override fun onStop() {
        super.onStop()
        if (isFinishing || released) {
            releasePlayer()   // closing for good: nothing to keep warm
            return
        }
        markWatched()
        saveResume()
        // PAUSE, not stop: keeps the decoder positioned so onRestart resumes
        // exactly where we left off instead of restarting at 0:00.
        if (playing) {
            resumeAtMs = timeMs
            runCatching { mediaPlayer.pause() }
        }
    }

    override fun onRestart() {
        super.onRestart()
        if (released) return   // engine already torn down (finishing) — never re-attach
        if (resumeAtMs >= 0) {
            val at = resumeAtMs
            resumeAtMs = -1L
            handler.post {
                runCatching { mediaPlayer.vlcVout.attachViews(this) }
                startPlayback(at)
            }
        }
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) enterImmersiveFullscreen()
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig)
        handler.post {
            detectScreenSize()
            runCatching { resizeSurface() }
        }
    }

    override fun onResume() {
        super.onResume()
        handler.post {
            detectScreenSize()
            runCatching { resizeSurface() }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        releasePlayer()   // final safety net (no-op when already released)
    }
}
