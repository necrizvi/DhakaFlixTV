package com.dhakaflix.tv

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import android.annotation.SuppressLint
import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.widget.FrameLayout
import android.widget.TextView
import com.dhakaflix.tv.data.Category
import com.dhakaflix.tv.data.Library
import com.dhakaflix.tv.data.Parsers
import com.dhakaflix.tv.data.Repo
import com.dhakaflix.tv.data.Settings
import com.dhakaflix.tv.ui.BrowserScreen
import com.dhakaflix.tv.ui.HomeScreen
import com.dhakaflix.tv.ui.PosterLoader
import com.dhakaflix.tv.ui.SettingsScreen
import com.dhakaflix.tv.util.Ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

class MainActivity : Activity() {

    private enum class Mode { HOME, BROWSER, SETTINGS }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var root: FrameLayout
    private lateinit var home: HomeScreen
    private lateinit var browser: BrowserScreen
    private lateinit var settings: SettingsScreen
    private lateinit var errorPanel: FrameLayout

    private var mode = Mode.HOME

    /** Directory navigation stack: (folderUrl, breadcrumb, focusedPosition, inheritedPoster). */
    private data class NavFrame(val url: String, val breadcrumb: String, val focusPos: Int,
                                val inheritedPoster: String?)
    private val navStack = ArrayList<NavFrame>()
    private var currentUrl = ""
    private var currentBreadcrumb = ""
    /** Inherited parent-series poster used for the CURRENT listing (nullable). */
    private var currentInheritedPoster: String? = null
    private var homeLoadJob: Job? = null
    /** In-flight folder load: cancelled whenever a new folder is opened. */
    private var dirLoadJob: Job? = null

    private var errorRetry: (() -> Unit)? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Settings.init(this)
        Library.init(this)

        root = FrameLayout(this)
        root.setBackgroundColor(Color.parseColor(Ui.BG))

        home = HomeScreen(this)
        browser = BrowserScreen(this)
        settings = SettingsScreen(this)
        errorPanel = buildErrorPanel()

        root.addView(home)
        root.addView(browser)
        root.addView(settings)
        root.addView(errorPanel)

        home.onOpenCategory = { c -> openDirectory(c.url, c.name) }
        home.onOpenSettings = { showSettings() }
        home.onOpenPath = { url, title -> openDirectory(url, title) }
        home.onPlayVideo = { videoUrl, folderUrl, title ->
            com.dhakaflix.tv.PlayerActivity.start(this@MainActivity, videoUrl, folderUrl, title)
        }
        home.onRefresh = { loadHome(force = true) }
        browser.host = object : BrowserScreen.Host {
            override fun openDirectory(url: String) {
                // pass the current folder's resolved poster down to the child
                // page BEFORE pushing the nav frame (season/episode folders
                // without their own artwork inherit the series poster)
                val inherited = browser.currentFolderPoster()
                pushNavFrame()
                openDirectory(url, browser.breadcrumbText(url), inherited)
            }

            override fun openParent(url: String) {
                popNav()   // going up = restoring the previous frame
            }

            override fun playVideo(
                videoUrl: String, folderUrl: String, title: String,
                playlistUrls: List<String>,
                playlistTitles: List<String>,
                index: Int
            ) {
                com.dhakaflix.tv.PlayerActivity.start(
                    this@MainActivity, videoUrl, folderUrl, title,
                    playlistUrls, playlistTitles, index)
            }

            override fun refresh() {
                loadDirectory(currentUrl, force = true, push = false,
                    inheritedPoster = currentInheritedPoster)
            }

            override fun notifyFocusRestored() {}

            override fun openSettings() {
                showSettings()
            }
        }
        settings.onBack = {
            if (modeBeforeSettings == Mode.BROWSER) showView(Mode.BROWSER)
            else showHome(keepData = true)
        }

        setContentView(root)
        showHome(keepData = false)
    }

    // ------------------------------------------------------------- screens

    private fun showView(m: Mode) {
        mode = m
        home.visibility = if (m == Mode.HOME) View.VISIBLE else View.GONE
        browser.visibility = if (m == Mode.BROWSER) View.VISIBLE else View.GONE
        settings.visibility = if (m == Mode.SETTINGS) View.VISIBLE else View.GONE
        errorPanel.visibility = View.GONE
    }

    private fun showHome(keepData: Boolean) {
        showView(Mode.HOME)
        if (!keepData) {
            navStack.clear()
            if (home.categoriesLoaded()) {
                home.retryDefaultFocus()
            } else {
                loadHome(force = false)
            }
        } else {
            home.retryDefaultFocus()
        }
    }

    private fun showSettings() {
        modeBeforeSettings = mode
        showView(Mode.SETTINGS)
        settings.onStart()
    }

    /** Where Settings' Back button returns to (home or the open browser page). */
    private var modeBeforeSettings: Mode = Mode.HOME

    @SuppressLint("SetTextI18n")
    private fun buildErrorPanel(): FrameLayout {
        val p = FrameLayout(this)
        p.setBackgroundColor(Color.parseColor(Ui.BG))

        val col = FrameLayout(this)
        val msg = TextView(this).apply {
            textSize = 20f
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(Ui.dpI(this@MainActivity, 48), 0, Ui.dpI(this@MainActivity, 48), 0)
        }
        val retry = TextView(this).apply {
            text = "Retry"
            textSize = 20f
            setTextColor(Color.WHITE)
            background = Ui.focusBackground(this@MainActivity)
            isFocusable = true
            isClickable = true
            val pad = Ui.dpI(this@MainActivity, 12)
            setPadding(pad * 3, pad, pad * 3, pad)
            setOnClickListener { errorRetry?.invoke() }
            Ui.scaleOnFocus(this)
        }
        val retryParams = FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT
        )
        retryParams.gravity = Gravity.CENTER or Gravity.BOTTOM
        retryParams.bottomMargin = Ui.dpI(this, 80)
        col.addView(msg, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT, Gravity.CENTER
        ))
        col.addView(retry, retryParams)
        p.addView(col)
        p.tag = msg
        return p
    }

    private fun showError(message: String, url: String, retry: () -> Unit) {
        try {
            errorRetry = retry
            errorPanel.visibility = View.VISIBLE
            val host = try {
                url.toHttpUrlOrNull()?.host ?: url
            } catch (_: Exception) {
                url
            }
            val msg = errorPanel.tag as TextView
            msg.text = "Can't reach $host.\n$message\n\nIs the TV box on the same network?"
            errorPanel.findFocus() ?: (errorPanel.getChildAt(0) as FrameLayout).getChildAt(1).requestFocus()
        } catch (_: Throwable) {
        }
    }

    // ------------------------------------------------------------- loaders

    private fun loadHome(force: Boolean) {
        homeLoadJob?.cancel()
        errorPanel.visibility = View.GONE   // a new request clears any old error
        home.showLoading()
        homeLoadJob = scope.launch {
            try {
                val url = Settings.homeUrl
                val categories = Repo.loadHome(url)
                home.categories = categories
                home.showCategories(categories)
            } catch (e: CancellationException) {
                throw e              // superseded by a newer home load — no error panel
            } catch (e: Throwable) {
                val host = Settings.homeUrl
                showError(errorMessage(e), host) { loadHome(force) }
            }
        }
    }

    private fun errorMessage(e: Throwable): String = when (e) {
        is Repo.HttpException -> if (e.code == 401) "Server asks for a login (HTTP 401)." +
            " This app does not support accounts." else "Server error (HTTP ${e.code})."
        else -> "Network error: ${e.javaClass.simpleName}"
    }

    fun openDirectory(url: String, breadcrumb: String, inheritedPoster: String? = null) {
        currentUrl = url
        currentBreadcrumb = breadcrumb
        currentInheritedPoster = inheritedPoster
        showView(Mode.BROWSER)
        loadDirectory(url, force = false, push = false, inheritedPoster = inheritedPoster)
    }

    private fun pushNavFrame() {
        navStack.add(NavFrame(currentUrl, currentBreadcrumb, browser.currentFocusPosition(),
            currentInheritedPoster))
    }

    private fun loadDirectory(url: String, force: Boolean, push: Boolean,
                              inheritedPoster: String? = null) {
        // cancel any in-flight folder load first: fast folder clicks must never
        // mix out-of-order responses (an older folder painted over a newer one)
        dirLoadJob?.cancel()
        errorPanel.visibility = View.GONE   // a new request clears any old error
        dirLoadJob = scope.launch {
            try {
                val listing = Repo.loadListing(url, force)
                currentInheritedPoster = inheritedPoster
                browser.setListing(listing, breadcrumbFor(listing), inheritedPoster)
                currentUrl = url
                currentBreadcrumb = breadcrumbFor(listing)
            } catch (e: CancellationException) {
                throw e                    // superseded by a newer folder load
            } catch (e: Throwable) {
                // zero-cache build: nothing to fall back to, show the error panel
                showError(errorMessage(e), url) { loadDirectory(url, force, push, inheritedPoster) }
            }
        }
    }

    private fun breadcrumbFor(listing: com.dhakaflix.tv.data.Listing): String {
        val path = try {
            (listing.url.ifEmpty { currentUrl }).toHttpUrlOrNull()?.encodedPath ?: "/"
        } catch (_: Exception) {
            "/"
        }
        val segs = path.split('/').filter { it.isNotEmpty() && it != ".." }
        val decoded = segs.map { Parsers.decodePercent(it) }
        return decoded.joinToString("  ›  ")
    }

    // ------------------------------------------------------------ back key

    private fun popNav() {
        if (navStack.isNotEmpty()) {
            val frame = navStack.removeAt(navStack.size - 1)
            currentUrl = frame.url
            currentBreadcrumb = frame.breadcrumb
            currentInheritedPoster = frame.inheritedPoster
            showView(Mode.BROWSER)
            // zero-cache build: refetch the folder from the server, then
            // restore the focus position once the listing is on screen
            browser.pendingFocusPos = frame.focusPos
            loadDirectory(frame.url, force = false, push = false,
                inheritedPoster = frame.inheritedPoster)
        } else {
            showHome(keepData = true)
        }
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        when {
            errorPanel.visibility == View.VISIBLE -> {
                errorPanel.visibility = View.GONE
                showHome(keepData = true)
            }
            mode == Mode.SETTINGS -> {
                // stop the settings screen, then return to where it was opened
                // from: the open browser page (folder listing stays on screen)
                // or the home screen
                settings.onStop()
                settings.onBack?.invoke()
            }
            mode == Mode.BROWSER -> popNav()
            else -> finish()
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        home.destroy()
        browser.destroy()
        scope.cancel()
    }
}
