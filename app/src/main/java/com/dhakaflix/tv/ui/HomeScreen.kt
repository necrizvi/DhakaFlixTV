package com.dhakaflix.tv.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.dhakaflix.tv.data.Category
import com.dhakaflix.tv.data.Parsers
import com.dhakaflix.tv.util.Ui
import org.json.JSONObject

/**
 * Home screen, restyled to the MovieLinkBD (com.mlbd.tv) TV layout:
 *
 * 1. Top bar — "DhakaFlixTV" brand in bold #F3F5F8 with the red #E50914
 *    accent mark, the current server breadcrumb in #9AA4B2, and focusable
 *    D-pad pill buttons on the right (Home / Favorites / Settings / Refresh).
 * 2. Category pill strip — rounded stadium pills (20dp radius, #141821 fill,
 *    #232A38 border) for every root BDIX section; selected / focused pills
 *    fill #E50914.
 * 3. Content rails — a vertical list of horizontal Netflix-style rails:
 *    Continue Watching (resume positions), Favorites, and the server
 *    Categories, each with an 18sp bold header and item count in #9AA4B2,
 *    rendering the shared 2:3 MovieLinkBD poster cards.
 */
class HomeScreen(context: Context) : FrameLayout(context) {

    var onOpenCategory: ((Category) -> Unit)? = null
    var onOpenPath: ((url: String, title: String) -> Unit)? = null
    var onPlayVideo: ((videoUrl: String, folderUrl: String, title: String) -> Unit)? = null
    var onOpenSettings: (() -> Unit)? = null
    var onRefresh: (() -> Unit)? = null

    var categories: List<Category> = emptyList()
    fun categoriesLoaded() = categories.isNotEmpty()

    private val railsRecycler = RecyclerView(context)
    private val status = TextView(context)
    private val progress = ProgressBar(context)
    private val posterLoader = PosterLoader(context)
    private val pillStrip = LinearLayout(context)
    private val breadcrumb = TextView(context)
    private val railAdapters = ArrayList<MediaCardAdapter>()
    private val railsAdapter = RailsAdapter()

    /** Rails model for the vertical RecyclerView. */
    data class Rail(val title: String, val items: List<CardItem>)

    class RailHolder(val row: LinearLayout) : RecyclerView.ViewHolder(row)

    init {
        setBackgroundColor(Color.parseColor(Ui.BG))

        // ------------------------------------------------------- top bar
        val brand = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        brand.addView(View(context).apply {
            setBackgroundColor(Color.parseColor(Ui.RED))
        }, LinearLayout.LayoutParams(Ui.dpI(context, 5), Ui.dpI(context, 26)).apply {
            rightMargin = Ui.dpI(context, 10)
        })
        brand.addView(TextView(context).apply {
            text = "DhakaFlixTV"
            textSize = 24f
            setTextColor(Color.parseColor(Ui.TEXT))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT))

        breadcrumb.textSize = 14f
        breadcrumb.setTextColor(Color.parseColor(Ui.TEXT_DIM))
        breadcrumb.maxLines = 1

        val brandCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(brand)
            addView(breadcrumb, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dpI(context, 4)
            })
        }

        fun navPill(text: String, onClick: () -> Unit): TextView = TextView(context).apply {
            this.text = text
            textSize = 16f
            setTextColor(Ui.pillTextColors())
            background = Ui.pillBackground(context)
            isFocusable = true
            isClickable = true
            val p = Ui.dpI(context, 16)
            setPadding(p, Ui.dpI(context, 8), p, Ui.dpI(context, 8))
            setOnClickListener { onClick() }
            Ui.scaleOnFocus(this, 1.05f)
        }
        val navRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.END
        }
        navRow.addView(navPill("Home") { railsAdapter.focusRail(0) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = Ui.dpI(context, 8)
            })
        navRow.addView(navPill("★ Favorites") {
            railsAdapter.focusRail(railIndexByTitle("Favorites"))
        }, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
            leftMargin = Ui.dpI(context, 8)
        })
        navRow.addView(navPill("⚙ Settings") { onOpenSettings?.invoke() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = Ui.dpI(context, 8)
            })
        navRow.addView(navPill("↻ Refresh") { onRefresh?.invoke() },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                leftMargin = Ui.dpI(context, 8)
            })

        val topBar = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(brandCol, LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f))
            addView(navRow)
        }

        // ------------------------------------------------- category pills
        val pillScroll = HorizontalScrollView(context).apply {
            setHorizontalScrollBarEnabled(false)
        }
        pillStrip.orientation = LinearLayout.HORIZONTAL
        pillStrip.setPadding(0, Ui.dpI(context, 4), 0, Ui.dpI(context, 4))
        pillScroll.addView(pillStrip)

        // ------------------------------------------------------- content
        railsRecycler.layoutManager = LinearLayoutManager(context)
        railsRecycler.adapter = railsAdapter
        railsRecycler.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        railsRecycler.isFocusable = false
        railsRecycler.clipToPadding = false
        railsRecycler.setPadding(0, 0, 0, Ui.dpI(context, 24))

        status.textSize = 18f
        status.setTextColor(Color.parseColor(Ui.TEXT_DIM))
        status.gravity = Gravity.CENTER

        val contentFrame = FrameLayout(context)
        contentFrame.addView(railsRecycler, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        contentFrame.addView(status, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.CENTER
        })
        contentFrame.addView(progress, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER
        })

        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(topBar, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(pillScroll, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dpI(context, 8)
            })
            addView(contentFrame, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = Ui.dpI(context, 12)
            })
        }
        val side = Ui.dpI(context, 48)
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            setMargins(side / 4, Ui.dpI(context, 20), side / 4, 0)
        })

        // a poster resolved while its card is off-screen: rebind it in its rail
        posterLoader.onResolved = { url ->
            try {
                for (a in railAdapters) {
                    val pos = a.indexOfUrl(url)
                    if (pos >= 0) {
                        a.notifyItemChanged(pos)
                        break
                    }
                }
            } catch (_: Throwable) {
            }
        }
    }

    private fun railIndexByTitle(title: String): Int {
        for (i in railsAdapter.rails.indices) if (railsAdapter.rails[i].title == title) return i
        return 0
    }

    // ---------------------------------------------------------- rails data

    /** Read-only view of the player's saved resume positions (video urls -> ms). */
    private fun resumeUrls(): List<String> = try {
        val prefs = context.getSharedPreferences("dhakaflix_library", Context.MODE_PRIVATE)
        val o = JSONObject(prefs.getString("resumes", "{}") ?: "{}")
        val urls = ArrayList<String>()
        val keys = o.keys()
        while (keys.hasNext()) urls.add(keys.next())
        urls
    } catch (_: Throwable) {
        emptyList()
    }

    private fun lastSegment(url: String): String = try {
        Parsers.decodePercent(url.trimEnd('/').substringAfterLast('/'))
    } catch (_: Throwable) {
        url
    }

    private fun buildRails(): List<Rail> {
        val rails = ArrayList<Rail>()

        // Continue Watching — recent resume positions, video cards with a
        // red resume affordance; clicking plays straight into the player
        val resumes = resumeUrls().take(12).map { videoUrl ->
            CardItem(
                url = videoUrl,
                title = lastSegment(videoUrl),
                badge = "Resume • " + lastSegment(videoUrl.substringBeforeLast('/')),
                chip = "▶",
                isFolder = false
            )
        }
        if (resumes.isNotEmpty()) rails.add(Rail("Continue Watching", resumes))

        // Favorites — starred movie folders
        val favs = com.dhakaflix.tv.data.Library.favorites().take(20).map { fUrl ->
            CardItem(
                url = fUrl,
                title = lastSegment(fUrl),
                badge = "★ Favorite",
                chip = "Folder",
                isFolder = true
            )
        }
        if (favs.isNotEmpty()) rails.add(Rail("Favorites", favs))

        // Server categories — the BDIX root sections from the home page
        if (categories.isNotEmpty()) {
            rails.add(Rail("Server Categories", categories.map { c ->
                CardItem(
                    url = c.url,
                    title = c.name,
                    badge = c.group,
                    chip = "Folder",
                    isFolder = true
                )
            }))
        }
        return rails
    }

    // ---------------------------------------------------------- states

    fun showLoading() {
        status.visibility = GONE
        progress.visibility = VISIBLE
        railsRecycler.visibility = GONE
        breadcrumb.text = "Connecting to server…"
    }

    fun showError(message: String, host: String) {
        progress.visibility = GONE
        status.text = "Can't reach $host.\n$message\nIs the TV box on the same network?\n\nPress ↻ Refresh to retry."
        status.visibility = VISIBLE
        railsRecycler.visibility = GONE
        breadcrumb.text = "Offline"
    }

    fun showCategories(categories: List<Category>) {
        progress.visibility = GONE
        this.categories = categories
        breadcrumb.text = try {
            "Server: " + (android.net.Uri.parse(categories.firstOrNull()?.url
                ?: com.dhakaflix.tv.data.Settings.homeUrl).host ?: "")
        } catch (_: Throwable) {
            ""
        }
        if (categories.isEmpty()) {
            status.text = "No categories found on the home page.\nCheck the home URL in Settings."
            status.visibility = VISIBLE
            railsRecycler.visibility = GONE
            return
        }
        status.visibility = GONE
        railsAdapter.rails = buildRails()
        railsAdapter.notifyDataSetChanged()
        railsRecycler.visibility = VISIBLE
        buildPills(categories)
        railsAdapter.focusRail(0)
    }

    /** Stadium pills for the root sections + "All". */
    private fun buildPills(categories: List<Category>) {
        pillStrip.removeAllViews()
        fun pill(text: String, selected: Boolean, onClick: () -> Unit): TextView =
            TextView(context).apply {
                this.text = text
                textSize = 15f
                setTextColor(Ui.pillTextColors())
                background = pillBg(selected)
                isFocusable = true
                isClickable = true
                val p = Ui.dpI(context, 18)
                setPadding(p, Ui.dpI(context, 8), p, Ui.dpI(context, 8))
                setOnClickListener {
                    // selected pill visual: crimson fill
                    for (i in 0 until pillStrip.childCount) {
                        val c = pillStrip.getChildAt(i) as TextView
                        c.background = pillBg(c === this)
                    }
                    onClick()
                }
                Ui.scaleOnFocus(this, 1.05f)
            }
        pillStrip.addView(pill("All", true) { railsAdapter.focusRail(0) },
            LinearLayout.LayoutParams(LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = Ui.dpI(context, 8)
            })
        for (c in categories) {
            pillStrip.addView(pill(c.name, false) {
                onOpenCategory?.invoke(c)
            }, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT).apply {
                rightMargin = Ui.dpI(context, 8)
            })
        }
    }

    /** Stadium pill background: #141821 + hairline idle, crimson when selected/focused. */
    private fun pillBg(selected: Boolean): android.graphics.drawable.StateListDrawable {
        val r = Ui.dpI(context, 20).toFloat()
        val idle = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(Color.parseColor(Ui.SURFACE))
            setStroke(Ui.dpI(context, 1), Color.parseColor(Ui.HAIRLINE))
        }
        val active = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(Color.parseColor(Ui.RED))
            setStroke(Ui.dpI(context, 2), Color.parseColor(Ui.RED))
        }
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), active)
            if (selected) addState(intArrayOf(), active) else addState(intArrayOf(), idle)
        }
    }

    /** Stop the poster loader's background scope; called from MainActivity.onDestroy. */
    fun destroy() {
        posterLoader.destroy()
    }

    fun retryDefaultFocus(): Boolean {
        if (railsRecycler.visibility == VISIBLE && railsAdapter.rails.isNotEmpty()) {
            railsAdapter.focusRail(0)
            return true
        }
        return false
    }

    // ----------------------------------------------------- rails adapter

    /** Vertical adapter: one horizontal card rail per section. */
    inner class RailsAdapter : RecyclerView.Adapter<RailHolder>() {

        var rails: List<Rail> = emptyList()

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RailHolder {
            val col = LinearLayout(context).apply {
                orientation = LinearLayout.VERTICAL
            }
            return RailHolder(col)
        }
        override fun getItemCount() = rails.size

        override fun onBindViewHolder(holder: RailHolder, position: Int) {
            val rail = rails[position]
            val col = holder.row
            col.removeAllViews()

            // section header: 18sp bold title + item count in #9AA4B2
            val headerRow = LinearLayout(context).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(Ui.dpI(context, 4), Ui.dpI(context, 6), Ui.dpI(context, 4), Ui.dpI(context, 4))
            }
            headerRow.addView(TextView(context).apply {
                text = rail.title
                textSize = 18f
                setTextColor(Color.parseColor(Ui.TEXT))
                setTypeface(typeface, android.graphics.Typeface.BOLD)
            })
            headerRow.addView(TextView(context).apply {
                text = "  ${rail.items.size}"
                textSize = 14f
                setTextColor(Color.parseColor(Ui.TEXT_DIM))
            })
            col.addView(headerRow, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))

            // horizontal card rail
            val hRecycler = RecyclerView(context).apply {
                layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
                descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
                isFocusable = false
                clipToPadding = false
                setPadding(0, 0, 0, Ui.dpI(context, 4))
            }
            val adapter = MediaCardAdapter(context, posterLoader).apply {
                itemWidthPx = Ui.dpI(context, 150)
                onItemClick = { item ->
                    if (item.isFolder) {
                        onOpenPath?.invoke(item.url, item.title)
                    } else {
                        // continue-watching video card: straight into the player
                        onPlayVideo?.invoke(item.url, item.url.substringBeforeLast('/'), item.title)
                    }
                }
            }
            adapter.items = rail.items
            hRecycler.adapter = adapter
            if (!railAdapters.contains(adapter)) railAdapters.add(adapter)
            col.addView(hRecycler, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }

        /** Focus the first card of the given rail (Home pill / initial focus). */
        fun focusRail(index: Int) {
            if (rails.isEmpty()) return
            val i = index.coerceIn(0, rails.size - 1)
            railsRecycler.post {
                try {
                    railsRecycler.scrollToPosition(i)
                    railsRecycler.post {
                        try {
                            val child = railsRecycler.findViewHolderForAdapterPosition(i)?.itemView
                            if (child is ViewGroup && child.childCount > 1) {
                                val rec = child.getChildAt(1) as? RecyclerView
                                rec?.post {
                                    rec.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
                                }
                            }
                        } catch (_: Throwable) {
                        }
                    }
                } catch (_: Throwable) {
                }
            }
        }
    }
}
