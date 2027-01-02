package com.dhakaflix.tv.ui

import android.content.Context
import android.graphics.Color
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.KeyEvent
import android.view.View
import android.view.ViewGroup
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.dhakaflix.tv.data.Entry
import com.dhakaflix.tv.data.EntryKind
import com.dhakaflix.tv.data.Library
import com.dhakaflix.tv.data.Listing
import com.dhakaflix.tv.data.Parsers
import com.dhakaflix.tv.data.Repo
import com.dhakaflix.tv.data.Settings
import com.dhakaflix.tv.util.Ui
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import java.util.Locale

/**
 * Directory browser: breadcrumb + toolbar (Sort / Filter / Refresh) +
 * 5-column MovieLinkBD poster grid +, when the open folder contains playable
 * video files, an activity_detail.xml-style dark header (big 2:3 poster,
 * title, metadata pills, red Play Now / dark Favorite, item_stream rows).
 */
class BrowserScreen(context: Context) : FrameLayout(context) {

    interface Host {
        fun openDirectory(url: String)
        fun openParent(url: String)

        /**
         * Play a video. playlistUrls/playlistTitles carry the FULL natural-order
         * playlist of the open folder and [index] the file actually clicked, so
         * multi-episode folders auto-advance when an episode ends.
         */
        fun playVideo(
            videoUrl: String, folderUrl: String, title: String,
            playlistUrls: List<String> = emptyList(),
            playlistTitles: List<String> = emptyList(),
            index: Int = 0
        )
        fun refresh()
        fun notifyFocusRestored()
        fun openSettings()
    }

    var host: Host? = null

    enum class Sort(val label: String) { SERVER("Sort: Name"), DATE("Sort: Newest"), SIZE("Sort: Size") }

    private val breadcrumb = TextView(context)
    private val sortBtn = TextView(context)
    private val filterBtn = TextView(context)
    private val favBtn = TextView(context)
    private val refreshBtn = TextView(context)
    private lateinit var backBtn: TextView
    private val settingsBtn = TextView(context)
    private val filterRow = LinearLayout(context)
    private val filterEdit = EditText(context)
    private val filterApply = TextView(context)
    private val recycler = RecyclerView(context)
    private val status = TextView(context)
    // MovieLinkBD activity_detail.xml-style header: big poster left, title /
    // metadata pills / Play Now / Favorite + stream rows right
    private val detailPanel = LinearLayout(context)
    private val detailPoster = PosterView(context)
    private val detailTitle = TextView(context)
    private val detailMeta = LinearLayout(context)
    private val detailPlay = TextView(context)
    private val detailFav = TextView(context)
    private val detailStreams = RecyclerView(context)

    /** Focus position to restore on the next setListing (Back navigation). */
    var pendingFocusPos: Int? = null

    var listing: Listing = Listing("", emptyList())
    var sort: Sort = Sort.SERVER
    var filterText: String = ""
    var favOnly: Boolean = false
    private var gridMode = false
    /** true when the open folder contains playable video files (detail mode). */
    private var detailMode = false
    /** Inherited poster of the CURRENT folder (from its parent series folder). */
    private var currentInherited: String? = null
    private val posterLoader = PosterLoader()
    private val gridAdapter = MediaCardAdapter(context, posterLoader)
    private val clickScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var resolving = false

    init {        setBackgroundColor(Color.parseColor(Ui.BG))

        breadcrumb.textSize = 20f
        breadcrumb.setTextColor(Color.parseColor(Ui.TEXT_DIM))
        breadcrumb.maxLines = 1
        breadcrumb.ellipsize = null
        fun toolBtn(text: String): TextView = TextView(context).apply {
            this.text = text
            textSize = 17f
            setTextColor(Ui.pillTextColors())
            background = Ui.pillBackground(context)   // dark pill rest, crimson focus ring
            isFocusable = true
            isClickable = true
            setPadding(Ui.dpI(context, 16), Ui.dpI(context, 8), Ui.dpI(context, 16), Ui.dpI(context, 8))
            Ui.scaleOnFocus(this, 1.05f)
        }
        sortBtn.text = "⇅ ${Sort.SERVER.label}"
        filterBtn.text = "🔍 Search"
        refreshBtn.text = "↻ Refresh"
        for (b in listOf(sortBtn, filterBtn, refreshBtn)) {
            b.setOnClickListener { v -> onToolbar(v) }
        }

        // favorites pill: show only starred folders (long-press OK stars a card)
        favBtn.text = "★ Favorites"
        favBtn.setOnClickListener {
            favOnly = !favOnly
            favBtn.text = if (favOnly) "★ Favorites ✓" else "★ Favorites"
            refilter()
        }

        // cache pill removed: zero-cache build, nothing to clear

        // Back pill + breadcrumb + Settings (top navigation row)
        backBtn = toolBtn("◀ Back")
        backBtn.id = View.generateViewId()
        backBtn.setOnClickListener { host?.openParent(listing.url.ifEmpty { "/home" }) }
        settingsBtn.text = "⚙ Settings"
        settingsBtn.isFocusable = true
        settingsBtn.isClickable = true
        settingsBtn.setOnClickListener { host?.openSettings() }
        Ui.scaleOnFocus(settingsBtn, 1.05f)

        // unified pill styling for the whole toolbar — the exact same look as
        // backBtn (toolBtn): dark pill rest, crimson D-pad focus ring, 1.05x
        // focus scale. Without this, Sort/Search/Favorites/Refresh/Settings were
        // plain unstyled TextViews the D-pad could not even reach.
        for (b in listOf(sortBtn, filterBtn, favBtn, refreshBtn, settingsBtn)) {
            b.textSize = 17f
            b.setTextColor(Ui.pillTextColors())
            b.background = Ui.pillBackground(context)
            b.isFocusable = true
            b.isClickable = true
            b.setPadding(Ui.dpI(context, 16), Ui.dpI(context, 8), Ui.dpI(context, 16), Ui.dpI(context, 8))
            Ui.scaleOnFocus(b, 1.05f)
        }

        val breadcrumbRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(backBtn, LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { rightMargin = Ui.dpI(context, 16) })
            breadcrumb.textSize = 20f
            addView(breadcrumb, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(settingsBtn, LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = Ui.dpI(context, 16) })
        }

        val toolbar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(sortBtn)
            addView(filterBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = Ui.dpI(context, 8) })
            addView(favBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = Ui.dpI(context, 8) })
            addView(refreshBtn, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = Ui.dpI(context, 8) })
        }
        // Up from the action row lands on Back, Down from Back returns to it
        for (b in listOf(sortBtn, filterBtn, favBtn, refreshBtn)) {
            b.nextFocusUpId = backBtn.id
        }

        filterRow.orientation = LinearLayout.HORIZONTAL
        filterRow.gravity = Gravity.CENTER_VERTICAL
        filterRow.visibility = GONE
        filterEdit.hint = "Filter in this folder"
        filterEdit.textSize = 18f
        filterEdit.setTextColor(Color.parseColor(Ui.TEXT))
        filterEdit.setHintTextColor(Color.parseColor(Ui.TEXT_DIM))
        filterEdit.isSingleLine = true
        filterEdit.background = Ui.panelBackground(context, 6)
        // filter/search row: a proper child of the header column (never overlaps
        // the grid); input gets weight 1f beside Close, 16 dp horizontal padding
        filterEdit.setPadding(Ui.dpI(context, 16), Ui.dpI(context, 8), Ui.dpI(context, 16), Ui.dpI(context, 8))
        filterEdit.layoutParams = LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f)
        filterEdit.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) {
                filterText = s?.toString() ?: ""
                refilter()
            }
        })
        // TV remote: OK on a focused EditText should open the system keyboard
        filterEdit.setOnFocusChangeListener { v, focused ->
            v.background = if (focused) Ui.focusBackground(context, 6) else Ui.panelBackground(context, 6)
            if (focused) showKeyboard()
        }
        filterEdit.setOnClickListener { showKeyboard() }
        filterApply.text = "Close"
        filterApply.textSize = 18f
        filterApply.setTextColor(Ui.pillTextColors())
        filterApply.background = Ui.pillBackground(context)
        filterApply.isFocusable = true
        filterApply.isClickable = true
        val fp = Ui.dpI(context, 8)
        filterApply.setPadding(fp * 2, fp, fp * 2, fp)
        filterApply.setOnClickListener { hideFilterRow() }
        Ui.scaleOnFocus(filterApply)
        filterRow.addView(filterEdit)
        filterRow.addView(filterApply, LinearLayout.LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply { leftMargin = Ui.dpI(context, 12) })

        recycler.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        recycler.isFocusable = false
        recycler.layoutManager = LinearLayoutManager(context)

        status.textSize = 20f
        status.setTextColor(Color.parseColor(Ui.TEXT_DIM))
        status.gravity = Gravity.CENTER

        buildDetailPanel(context)

        // STRICT vertical stack (a Column, not overlapping FrameLayout children):
        //   1) top navigation row (Back + breadcrumb + Settings)
        //   2) action toolbar row (Sort/Search/Favorites/Refresh/Clear Cache)
        //   3) expandable search row (hidden until Search is clicked)
        //   4) the 5-column grid, height 0dp + weight 1 → never covers the header
        val headerColumn = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(Ui.dpI(context, 16), Ui.dpI(context, 16), Ui.dpI(context, 16), 0)
            addView(breadcrumbRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(toolbar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dpI(context, 8)
            })
            addView(filterRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dpI(context, 8)
            })
        }
        val contentFrame = FrameLayout(context)
        contentFrame.addView(recycler, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        contentFrame.addView(status, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.CENTER
        })
        status.visibility = GONE
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(headerColumn, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(detailPanel, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dpI(context, 12)
                leftMargin = Ui.dpI(context, 16)
                rightMargin = Ui.dpI(context, 16)
            })
            addView(contentFrame, LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = Ui.dpI(context, 16)
            })
        }
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        // one unified card grid everywhere: a video file plays right away, a
        // folder auto-plays when it resolves to a single video, otherwise it
        // opens; long-press OK (or right-click) stars/unstars the movie
        gridAdapter.onItemClick = { item -> onCardClicked(item) }
        gridAdapter.onItemLongClick = { item, pos ->
            val now = Library.toggleFavorite(item.url)
            try {
                android.widget.Toast.makeText(context,
                    if (now) "★ Added to Favorites" else "Removed from Favorites",
                    android.widget.Toast.LENGTH_SHORT).show()
            } catch (_: Throwable) {
            }
            rebuildItems()
            gridAdapter.notifyItemChanged(pos)
        }

        // a poster resolved while its card is off-screen: rebind that grid position
        posterLoader.onResolved = { url ->
            try {
                val pos = gridAdapter.indexOfUrl(url)
                if (pos >= 0) gridAdapter.notifyItemChanged(pos)
                // the CURRENT folder's own poster just resolved (it was still
                // in flight when the page opened): push it down to its
                // children now so season/episode cards inherit it
                if (url == listing.url) {
                    applyChildInheritance()
                    prefetchChildPosters()
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun showKeyboard() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.showSoftInput(filterEdit, InputMethodManager.SHOW_IMPLICIT)
    }

    // ------------------------------------------------- detail panel (MLBD)

    /** Stream-row model for the detail view (item_stream.xml style). */
    private data class StreamRow(val entry: Entry, val label: String, val size: String, val format: String)

    private val streamAdapter = StreamAdapter()

    /** MovieLinkBD detail header: dark #141821 panel, 2:3 poster left, title +
     *  metadata pills + Play Now (red) + Favorite (dark) right, then the
     *  playable video files as item_stream rows below. */
    private fun buildDetailPanel(c: Context) {
        detailPanel.orientation = LinearLayout.VERTICAL
        detailPanel.background = Ui.panelBackground(c, 14)
        val pad = Ui.dpI(c, 16)
        detailPanel.setPadding(pad, pad, pad, pad)
        detailPanel.visibility = GONE

        val head = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        // left: 2:3 poster card with hairline border
        val posterFrame = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            background = android.graphics.drawable.GradientDrawable().apply {
                cornerRadius = Ui.dpI(c, 10).toFloat()
                setColor(Color.parseColor(Ui.SURFACE_FOCUS))
                setStroke(Ui.dpI(c, 1), Color.parseColor(Ui.HAIRLINE))
            }
            clipToOutline = true
        }
        detailPoster.scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
        posterFrame.addView(detailPoster, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        head.addView(posterFrame, LinearLayout.LayoutParams(
            Ui.dpI(c, 150), LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = Ui.dpI(c, 20)
        })
        // right column
        val right = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        detailTitle.textSize = 24f
        detailTitle.setTextColor(Color.parseColor(Ui.TEXT))
        detailTitle.setTypeface(detailTitle.typeface, android.graphics.Typeface.BOLD)
        detailTitle.maxLines = 2
        detailTitle.ellipsize = android.text.TextUtils.TruncateAt.END
        right.addView(detailTitle, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // metadata pills row
        detailMeta.orientation = LinearLayout.HORIZONTAL
        detailMeta.setPadding(0, Ui.dpI(c, 10), 0, Ui.dpI(c, 4))
        right.addView(detailMeta, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // actions row: Play Now (red primary) + Favorite (dark secondary)
        val actions = LinearLayout(c).apply {
            orientation = LinearLayout.HORIZONTAL
            setPadding(0, Ui.dpI(c, 10), 0, 0)
        }
        fun actionBtn(tv: TextView) {
            tv.textSize = 17f
            tv.isFocusable = true
            tv.isClickable = true
            val p = Ui.dpI(c, 20)
            tv.setPadding(p, Ui.dpI(c, 10), p, Ui.dpI(c, 10))
            Ui.scaleOnFocus(tv, 1.05f)
        }
        actionBtn(detailPlay)
        detailPlay.setTextColor(Color.parseColor(Ui.TEXT))
        detailPlay.background = Ui.redButtonBackground(c)
        detailPlay.setOnClickListener { playFirstVideo() }
        actions.addView(detailPlay, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = Ui.dpI(c, 12)
        })
        actionBtn(detailFav)
        detailFav.setTextColor(Ui.pillTextColors())
        detailFav.background = Ui.pillBackground(c)
        detailFav.setOnClickListener {
            val now = Library.toggleFavorite(listing.url)
            styleFavButton(now)
        }
        actions.addView(detailFav)
        right.addView(actions, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        head.addView(right, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))

        detailPanel.addView(head, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        // stream rows header
        detailPanel.addView(TextView(c).apply {
            text = "Files"
            textSize = 16f
            setTextColor(Color.parseColor(Ui.TEXT))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, Ui.dpI(c, 16), 0, Ui.dpI(c, 6))
        })
        detailStreams.layoutManager = LinearLayoutManager(c)
        detailStreams.adapter = streamAdapter
        detailStreams.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        detailPanel.addView(detailStreams, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
    }

    private fun styleFavButton(fav: Boolean) {
        detailFav.text = if (fav) "★ In Favorites" else "☆ Add Favorite"
    }

    private fun playFirstVideo() {
        val videos = Parsers.videoPlaylist(listing.entries)
        if (videos.isNotEmpty()) {
            host?.playVideo(videos[0].url, listing.url, videos[0].name,
                videos.map { it.url }, videos.map { it.name }, 0)
        }
    }

    /** Full natural-order playlist of the open folder (URLs + titles). */
    private fun currentPlaylist(): Pair<List<String>, List<String>> {
        val videos = Parsers.videoPlaylist(listing.entries)
        return videos.map { it.url } to videos.map { it.name }
    }

    /** Launch [entryUrl] with the whole folder as its playlist. */
    private fun playWithPlaylist(entryUrl: String, title: String) {
        val (urls, titles) = currentPlaylist()
        val idx = urls.indexOf(entryUrl).let { if (it >= 0) it else 0 }
        host?.playVideo(entryUrl, listing.url.ifEmpty { entryUrl.substringBeforeLast('/') }, title,
            urls, titles, idx)
    }

    private fun metaPill(text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = 13f
        setTextColor(Color.parseColor(Ui.GOLD))
        background = Ui.badgeBackground(context)
        val p = Ui.dpI(context, 8)
        setPadding(p, Ui.dpI(context, 3), p, Ui.dpI(context, 3))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            rightMargin = Ui.dpI(context, 8)
        }
    }

    private fun humanize(bytes: Long?): String {
        val b = bytes ?: return ""
        if (b <= 0) return ""
        val kb = b / 1024.0
        val mb = kb / 1024.0
        val gb = mb / 1024.0
        return when {
            gb >= 1.0 -> String.format(Locale.US, "%.1f GB", gb)
            mb >= 1.0 -> String.format(Locale.US, "%.0f MB", mb)
            else -> String.format(Locale.US, "%.0f KB", kb)
        }
    }

    /** Populate / hide the detail header for the given listing. */
    private fun updateDetailPanel(l: Listing, breadcrumb: String) {
        val videos = Parsers.videosIn(l.entries)
        detailMode = videos.isNotEmpty()
        if (!detailMode) {
            detailPanel.visibility = GONE
            return
        }
        detailPanel.visibility = VISIBLE
        // title: last breadcrumb segment
        detailTitle.text = breadcrumb.split('›').lastOrNull()?.trim()?.ifEmpty { "Folder" } ?: "Folder"
        // metadata pills: file count, total size, server
        detailMeta.removeAllViews()
        detailMeta.addView(metaPill("${videos.size} video${if (videos.size == 1) "" else "s"}"))
        val total = videos.sumOf { it.sizeBytes ?: 0L }
        if (total > 0) detailMeta.addView(metaPill(humanize(total)))
        try {
            val hostStr = l.url.toHttpUrlOrNull()?.host
            if (!hostStr.isNullOrEmpty()) detailMeta.addView(metaPill(hostStr))
        } catch (_: Throwable) {
        }
        styleFavButton(Library.isFavorite(l.url))
        detailPlay.text = if (videos.size == 1) "▶  Play Now" else "▶  Play First"
        // poster: this folder's direct artwork, else the inherited
        // parent-series poster (season/episode folders without their own
        // .jpg/.png still show the series artwork)
        detailPoster.setImageDrawable(null)
        posterLoader.setInherited(l.url, currentInherited)
        posterLoader.load(l.url, detailPoster, null)
        // stream rows (natural episode order so the playlist matches the UI)
        streamAdapter.rows = Parsers.videoPlaylist(l.entries).map { v ->
            val ext = v.name.substringAfterLast('.', "").uppercase(Locale.US)
            StreamRow(v, v.name, humanize(v.sizeBytes), ext.ifEmpty { "FILE" })
        }
        streamAdapter.notifyDataSetChanged()
    }

    /** item_stream.xml-style row: dark #141821 card, hairline border, red
     *  focus ring, format badge, size + play icon. Click = play. */
    private inner class StreamAdapter : RecyclerView.Adapter<StreamAdapter.VH>() {
        var rows: List<StreamRow> = emptyList()

        inner class VH(val row: LinearLayout) : RecyclerView.ViewHolder(row)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val row = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                background = Ui.cardBackground(context, 8)
                isFocusable = true
                isClickable = true
                val p = Ui.dpI(context, 14)
                setPadding(p, Ui.dpI(context, 12), p, Ui.dpI(context, 12))
                Ui.scaleOnFocus(this, 1.05f)
                layoutParams = RecyclerView.LayoutParams(
                    RecyclerView.LayoutParams.MATCH_PARENT, RecyclerView.LayoutParams.WRAP_CONTENT).apply {
                    bottomMargin = Ui.dpI(context, 6)
                }
            }
            return VH(row)
        }

        override fun getItemCount() = rows.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val r = rows[position]
            val row = holder.row
            row.removeAllViews()
            // play glyph
            row.addView(TextView(context).apply {
                text = "▶"
                textSize = 16f
                setTextColor(Color.parseColor(Ui.RED))
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                    rightMargin = Ui.dpI(context, 12)
                }
            })
            // title + size column
            val col = LinearLayout(context).apply { orientation = LinearLayout.VERTICAL }
            col.addView(TextView(context).apply {
                text = r.label
                textSize = 15f
                setTextColor(Color.parseColor(Ui.TEXT))
                maxLines = 1
                ellipsize = android.text.TextUtils.TruncateAt.END
            }, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            if (r.size.isNotEmpty()) {
                col.addView(TextView(context).apply {
                    text = r.size
                    textSize = 12f
                    setTextColor(Color.parseColor(Ui.TEXT_DIM))
                })
            }
            row.addView(col, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            // format badge
            row.addView(TextView(context).apply {
                text = r.format
                textSize = 12f
                setTextColor(Color.parseColor(Ui.GOLD))
                background = Ui.badgeBackground(context)
                val p = Ui.dpI(context, 8)
                setPadding(p, Ui.dpI(context, 3), p, Ui.dpI(context, 3))
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = Ui.dpI(context, 10)
            })
            row.setOnClickListener { playWithPlaylist(r.entry.url, r.label) }
        }
    }


    // ------------------------------------------------------------ card click

    /**
     * Smart card click:
     * - video FILE → play immediately (this was silently broken: every click
     *   used to navigate, so files "showed like a folder and didn't play");
     * - other FILE → hint toast, no navigation;
     * - FOLDER → auto-play when it resolves to a single video, else open it.
     */
    private fun onCardClicked(item: CardItem) {
        val entry = listing.entries.firstOrNull { it.url == item.url }
        when {
            entry != null && entry.kind == EntryKind.FILE && Parsers.isVideo(entry.name) ->
                playWithPlaylist(entry.url, item.title)
            entry != null && entry.kind == EntryKind.FILE -> {
                try {
                    android.widget.Toast.makeText(context, "Not a playable video file",
                        android.widget.Toast.LENGTH_SHORT).show()
                } catch (_: Throwable) {
                }
            }
            else -> resolveFolderForPlay(item)
        }
    }

    /**
     * Folder click: look inside (fresh fetch every time in the zero-cache build):
     * exactly one video → play it; one lone subfolder (release wrapper like
     * "Movie (1996) 1080p/Release.name/file.mkv") → drill down, max 3 levels;
     * anything else → open the folder normally. On any fetch failure fall
     * back to plain navigation, never a dead click.
     */
    private fun resolveFolderForPlay(item: CardItem) {
        if (resolving) return
        resolving = true
        status.text = "Checking folder…"
        status.visibility = VISIBLE
        clickScope.launch {
            var url = item.url
            var title = item.title
            // the deepest folder we successfully looked into; when there is no
            // single play target (2+ videos, empty folder) we open THIS rather
            // than the clicked wrapper, so its video cards are one click away
            var opened = item.url
            try {
                var depth = 0
                while (depth < 3) {
                    val l = Repo.loadListing(url)
                    opened = url
                    val videos = Parsers.videoPlaylist(l.entries)
                    when {
                        videos.size == 1 -> {
                            status.visibility = GONE
                            resolving = false
                            // single playable file: play it WITH its folder
                            // playlist (of one) so the stack stays consistent
                            host?.playVideo(videos[0].url, url, title,
                                videos.map { it.url }, videos.map { it.name }, 0)
                            return@launch
                        }
                        videos.size > 1 -> break          // multi-video folder: show its files
                        Parsers.subFolders(l.entries).size == 1 -> {
                            // lone wrapper subfolder: drill down toward the video
                            url = Parsers.subFolders(l.entries)[0].url
                            title = Parsers.subFolders(l.entries)[0].name
                            depth++
                        }
                        else -> break                     // nothing playable inside
                    }
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                status.visibility = GONE
                resolving = false
                return@launch          // screen destroyed mid-drill: nothing to update
            } catch (_: Throwable) {
                opened = item.url   // network / parse failure: back to the clicked folder
            }
            status.visibility = GONE
            resolving = false
            host?.openDirectory(opened)
        }
    }

    /** Tear down background work; called from MainActivity.onDestroy. */
    fun destroy() {
        posterLoader.destroy()
        clickScope.cancel()
    }

    private fun onToolbar(v: View) {
        when (v) {
            sortBtn -> {
                sort = Sort.values()[(sort.ordinal + 1) % Sort.values().size]
                sortBtn.text = "⇅ ${sort.label}"   // keep the ⇅ sort icon prefix
                refilter()
            }
            filterBtn -> {
                filterRow.visibility = if (filterRow.visibility == VISIBLE) GONE else VISIBLE
                if (filterRow.visibility == VISIBLE) {
                    // post to the row's queue: the EditText must be laid out
                    // before requestFocus or the soft keyboard never opens on
                    // older Android 5–7 TV boxes
                    filterRow.post { filterEdit.requestFocus() }
                } else recyclerPostFocus(0)
            }
            refreshBtn -> host?.refresh()
        }
    }
    private fun hideFilterRow() {
        filterRow.visibility = GONE
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(filterEdit.windowToken, 0)
        recyclerPostFocus(0)
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        // Back closes the filter row first
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_BACK
            && filterRow.visibility == VISIBLE) {
            hideFilterRow()
            return true
        }
        // MENU opens Settings — same as the ⚙ pill (some boxes lack a working
        // pointer for the top-right pill)
        if (event.action == KeyEvent.ACTION_DOWN && event.keyCode == KeyEvent.KEYCODE_MENU) {
            host?.openSettings()
            return true
        }
        return super.dispatchKeyEvent(event)
    }

    // ------------------------------------------------------------- content

    fun breadcrumbText(url: String): String {
        val path = try {
            url.toHttpUrlOrNull()?.encodedPath ?: "/"
        } catch (_: Exception) {
            "/"
        }
        return path.split('/').filter { it.isNotEmpty() }
            .joinToString("  ›  ") { com.dhakaflix.tv.data.Parsers.decodePercent(it) }
    }

    fun setListing(l: Listing, breadcrumbText: String, inheritedPoster: String? = null) {
        // folder switch: drop every pending poster request first so the old
        // folder's jobs can't clog the 4-way pool on 1 GB-RAM TV boxes
        posterLoader.cancelPending()
        listing = l
        breadcrumb.text = breadcrumbText
        currentInherited = inheritedPoster
        // register the inherited parent-series poster BEFORE any prefetch so
        // this folder (and its children) can fall back to it
        posterLoader.setInherited(l.url, inheritedPoster)
        layoutModeFor(l)
        updateDetailPanel(l, breadcrumbText)
        refilter()
        // auto-fetch posters for every subfolder on this page right away —
        // no manual Refresh needed; the bounded pool + cache do the rest
        if (gridMode) {
            try {
                applyChildInheritance()
                prefetchChildPosters()
            } catch (_: Throwable) {
            }
        }
        recyclerPostFocus(pendingFocusPos ?: firstFocusIndex())
        pendingFocusPos = null
    }

    /**
     * The poster the CURRENT folder's children should inherit: the current
     * folder's own resolved artwork, else the poster IT inherited (so a
     * series poster cascades down season -> episode levels).
     */
    fun currentFolderPoster(): String? = posterLoader.posterFor(listing.url) ?: currentInherited

    /** Register the current folder's effective poster as its children's
     *  inherited fallback (season/episode folders without direct artwork). */
    private fun applyChildInheritance() {
        val p = currentFolderPoster() ?: return
        try {
            for (e in visibleEntries().filter { it.kind == EntryKind.FOLDER }) {
                posterLoader.setInherited(e.url, p)
            }
        } catch (_: Throwable) {
        }
    }

    private fun prefetchChildPosters() {
        try {
            posterLoader.prefetchAll(
                visibleEntries().filter { it.kind == EntryKind.FOLDER }.map { it.url })
        } catch (_: Throwable) {
        }
    }

    private fun layoutModeFor(l: Listing) {
        // every directory page uses the same 5-column poster card grid
        gridMode = true
        recycler.layoutManager = GridLayoutManager(context, 5)
        recycler.adapter = gridAdapter
    }

    private fun visibleEntries(): List<Entry> {
        // no "Parent Directory" row anywhere: the Back pill + hardware Back go up
        var list = listing.entries.filter { it.kind != EntryKind.PARENT }
        // detail mode: video files are already rendered as item_stream rows in
        // the detail header — the grid below shows folders / other items only
        if (detailMode) {
            list = list.filter { it.kind != EntryKind.FILE || !Parsers.isVideo(it.name) }
        }
        if (!Settings.showNonVideo) {
            list = list.filter { e ->
                e.kind != EntryKind.FILE || Parsers.isVideo(e.name) || Parsers.isSubtitle(e.name) || Parsers.isImage(e.name)
            }
        }
        if (favOnly) {
            val favs = Library.favorites().toSet()
            list = list.filter { it.url in favs }
        }
        val f = filterText.trim()
        if (f.isNotEmpty()) {
            list = list.filter { it.name.contains(f, ignoreCase = true) }
        }
        return when (sort) {
            Sort.SERVER -> list
            Sort.DATE -> list.sortedByDescending { it.dateMs ?: 0L }
            Sort.SIZE -> list.sortedByDescending { it.sizeBytes ?: -1L }
        }
    }

    private fun firstFocusIndex(): Int = 0

    /** Map the visible entries onto the unified CardItem grid model.
     *  Strict raw-name rule: the card title is the EXACT name text scraped from
     *  the directory listing link (already URL-decoded by the parser) — years,
     *  quality tags etc. are shown as-is in the gold badge line, never stripped
     *  from the title. */
    private fun rebuildItems() {
        gridAdapter.items = visibleEntries().map { e ->
            val info = Parsers.parseMovieName(e.name)
            val b = ArrayList<String>()
            info.year?.let { b.add(it) }
            info.quality?.let { b.add(it) }
            info.source?.let { b.add(it) }
            if (info.dualAudio) b.add("Dual Audio")
            val watched = Library.watchedForFolder(e.url)
            if (Library.isFavorite(e.url)) b.add("★")
            if (watched) b.add("Watched")
            CardItem(
                url = e.url,
                title = e.name,
                badge = b.joinToString(" • "),
                chip = Parsers.chipFor(e, info),
                isFolder = e.kind == EntryKind.FOLDER,
                isWatched = watched
            )
        }
    }

    fun refilter() {
        rebuildItems()
        gridAdapter.notifyDataSetChanged()
        val n = visibleEntries().size
        if (n == 0) {
            if (detailMode) {
                // pure video folder: the detail header holds everything
                status.visibility = GONE
                recycler.visibility = GONE
            } else {
                status.text = if (filterText.isEmpty()) "Empty folder" else "No matches for \"${filterText}\""
                status.visibility = VISIBLE
                recycler.visibility = GONE
            }
        } else {
            status.visibility = GONE
            recycler.visibility = VISIBLE
        }
    }

    fun recyclerPostFocus(position: Int) {
        recycler.post {
            try {
                if ((recycler.adapter?.itemCount ?: 0) > 0) {
                    recycler.scrollToPosition(position.coerceAtMost((recycler.adapter?.itemCount ?: 1) - 1))
                    recycler.post {
                        try {
                            recycler.findViewHolderForAdapterPosition(position)?.itemView?.requestFocus()
                                ?: recycler.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                        } catch (_: Throwable) {
                        }
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    fun restoreFocus(position: Int) {
        recyclerPostFocus(position)
        host?.notifyFocusRestored()
    }

    fun currentFocusPosition(): Int {
        val v = recycler.focusedChild
        return recycler.getChildAdapterPosition(v).let { if (it < 0) 0 else it }
    }
}
