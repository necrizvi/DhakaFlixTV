package com.dhakaflix.tv.ui

import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.dhakaflix.tv.data.Category
import com.dhakaflix.tv.util.Ui

/**
 * Home screen: dynamic categories fetched from the home page, rendered with
 * THE one unified card component (MediaCardAdapter) — the exact same 5-column
 * 2:3 poster card grid used on every directory page. Root categories have no
 * direct image inside them, so they show the clean folder placeholder card.
 */
class HomeScreen(context: Context) : FrameLayout(context) {

    var onOpenCategory: ((Category) -> Unit)? = null
    var onOpenSettings: (() -> Unit)? = null

    var categories: List<Category> = emptyList()
    fun categoriesLoaded() = categories.isNotEmpty()

    private val recycler = RecyclerView(context)
    private val status = TextView(context)
    private val progress = ProgressBar(context)
    private val posterLoader = PosterLoader(context)
    private val adapter = MediaCardAdapter(context, posterLoader)

    init {
        setBackgroundColor(Color.parseColor("#0E1116"))

        val title = TextView(context).apply {
            text = "DhakaFlix TV"
            textSize = 30f
            setTextColor(Color.WHITE)
            setPadding(0, Ui.dpI(context, 8), 0, Ui.dpI(context, 12))
        }
        val settingsBtn = TextView(context).apply {
            text = "Settings"
            textSize = 18f
            setTextColor(Color.WHITE)
            background = Ui.focusBackground(context)
            val p = Ui.dpI(context, 10)
            setPadding(p * 2, p, p * 2, p)
            setOnClickListener { onOpenSettings?.invoke() }
            Ui.scaleOnFocus(this)
        }

        status.text = "Loading…"
        status.visibility = GONE   // only the spinner shows while loading; text is for errors/empty
        status.textSize = 20f
        status.setTextColor(Color.parseColor("#9AA3AF"))
        status.gravity = Gravity.CENTER

        recycler.layoutManager = GridLayoutManager(context, 5)
        recycler.adapter = adapter
        recycler.descendantFocusability = ViewGroup.FOCUS_AFTER_DESCENDANTS
        recycler.isFocusable = false

        // same card behavior as the browser grid: click opens the category
        adapter.onItemClick = { item ->
            val c = categories.firstOrNull { it.url == item.url }
            if (c != null) onOpenCategory?.invoke(c)
        }

        // STRICT vertical stack (a Column, not overlapping FrameLayout children):
        //   1) title row: "DhakaFlix TV" + Settings button
        //   2) the 5-column grid, height 0dp + weight 1 → never covers the header
        val titleRow = LinearLayout(context).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            addView(title, LinearLayout.LayoutParams(0, LayoutParams.WRAP_CONTENT, 1f))
            addView(settingsBtn, LinearLayout.LayoutParams(
                LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT))
        }
        val contentFrame = FrameLayout(context)
        contentFrame.addView(recycler, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT))
        contentFrame.addView(status, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT).apply {
            gravity = Gravity.CENTER
        })
        contentFrame.addView(progress, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT).apply {
            gravity = Gravity.CENTER
        })
        recycler.visibility = GONE
        val column = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            addView(titleRow, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT))
            addView(contentFrame, LinearLayout.LayoutParams(
                LayoutParams.MATCH_PARENT, 0, 1f).apply {
                topMargin = Ui.dpI(context, 8)
            })
        }
        val pad = Ui.dpI(context, 48)
        addView(column, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT).apply {
            setMargins(pad / 4, Ui.dpI(context, 24), pad / 4, Ui.dpI(context, 12))
        })

        // a poster resolved while its card is off-screen: rebind that grid position
        posterLoader.onResolved = { url ->
            try {
                val pos = adapter.indexOfUrl(url)
                if (pos >= 0) adapter.notifyItemChanged(pos)
            } catch (_: Throwable) {
            }
        }
    }

    fun showLoading() {
        // ONE indicator at a time: the spinner alone while loading; the text
        // below stays reserved for errors and empty states
        status.visibility = GONE
        progress.visibility = VISIBLE
        recycler.visibility = GONE
    }

    fun showError(message: String, host: String) {
        progress.visibility = GONE
        status.text = "Can't reach $host.\n$message\nIs the TV box on the same network?\n\nPress Retry on the button below."
        status.visibility = VISIBLE
        recycler.visibility = GONE
    }

    fun showCategories(categories: List<Category>) {
        progress.visibility = GONE
        this.categories = categories
        if (categories.isEmpty()) {
            status.text = "No categories found on the home page.\nCheck the home URL in Settings."
            status.visibility = VISIBLE
            recycler.visibility = GONE
            return
        }
        status.visibility = GONE
        adapter.items = categories.map { c ->
            CardItem(
                url = c.url,
                title = c.name,
                badge = c.group,
                chip = "Folder",
                isFolder = true
            )
        }
        adapter.notifyDataSetChanged()
        recycler.visibility = VISIBLE
        recycler.post {
            recycler.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus()
        }
    }

    /** Stop the poster loader's background scope; called from MainActivity.onDestroy. */
    fun destroy() {
        posterLoader.destroy()
    }

    fun retryDefaultFocus(): Boolean {
        if (recycler.visibility == VISIBLE && adapter.items.isNotEmpty()) {
            recycler.post { recycler.findViewHolderForAdapterPosition(0)?.itemView?.requestFocus() }
            return true
        }
        return false
    }
}
