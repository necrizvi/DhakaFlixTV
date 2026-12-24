package com.dhakaflix.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.dhakaflix.tv.util.Ui

/**
 * THE single reusable card + grid component of the app (DRY):
 * every screen — the opening Home page, category pages, year folders,
 * movie/episode folders and video file pages — renders its items with the
 * exact same 5-column vertical card grid (2:3 poster, identical padding,
 * identical D-pad focus border/zoom, identical title/badge styling).
 *
 * Thumbnail rule: only a DIRECT image inside that exact folder can become a
 * card thumbnail (first `.jpg`, else first image — never borrowed from a
 * deeper subfolder). Folders without one render a clean placeholder card:
 * solid dark surface #1A1E26 with a centered folder icon + the title below.
 */

/** Row-model consumed by [MediaCardAdapter] on every screen. */
data class CardItem(
    val url: String,
    val title: String,
    val badge: String = "",          // amber line under the title
    val chip: String = "",           // top-right corner chip (quality / "Folder")
    val isFolder: Boolean = false,
    val isWatched: Boolean = false
)

/** The one card view builder — identical look on every screen. */
object MediaCards {
    class Holder(
        val card: LinearLayout,
        val poster: PosterView,
        val icon: FolderIconView,
        val title: TextView,
        val badges: TextView,
        val chip: TextView,
        val watchedChip: TextView
    ) : RecyclerView.ViewHolder(card)

    fun createCard(context: Context): Holder {
        val card = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(Ui.dpI(context, 6), Ui.dpI(context, 6), Ui.dpI(context, 6), Ui.dpI(context, 6)) }
            background = Ui.focusBackground(context)
            isFocusable = true
            isClickable = true
            Ui.scaleOnFocus(this, 1.06f)
        }
        // poster area with 2:3 ratio + corner badges
        val posterFrame = FrameLayout(context)
        val poster = PosterView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            setBackgroundColor(Color.parseColor("#1A1E26"))
        }
        posterFrame.addView(poster, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        // folder placeholder: centered icon over the dark surface until/unless
        // a DIRECT image of this exact folder resolves (fixed wrap size so the
        // card's measured height stays deterministic — titles never clip)
        val icon = FolderIconView(context)
        posterFrame.addView(icon, FrameLayout.LayoutParams(
            Ui.dpI(context, 48), Ui.dpI(context, 40), Gravity.CENTER))
        val qualityChip = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.WHITE)
            setBackgroundColor(0xB3000000.toInt())
            val p = Ui.dpI(context, 4)
            setPadding(p, p / 2, p, p / 2)
        }
        posterFrame.addView(qualityChip, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END
        ).apply { setMargins(0, Ui.dpI(context, 6), Ui.dpI(context, 6), 0) })
        val watchedChip = TextView(context).apply {
            text = "✓"
            textSize = 13f
            setTextColor(Color.WHITE)
            setBackgroundColor(0xCC1B7F3B.toInt())
            val p = Ui.dpI(context, 5)
            setPadding(p, p / 2, p, p / 2)
            visibility = View.GONE
        }
        posterFrame.addView(watchedChip, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START
        ).apply { setMargins(Ui.dpI(context, 6), Ui.dpI(context, 6), 0, 0) })
        // title: ALWAYS rendered below the card, never hidden or omitted
        val title = TextView(context).apply {
            textSize = 14f
            setTextColor(Color.WHITE)                       // high contrast #FFFFFF
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
            val p = Ui.dpI(context, 4)
            setPadding(p, Ui.dpI(context, 6), p, 0)
        }
        val badges = TextView(context).apply {
            textSize = 12f
            setTextColor(Color.parseColor("#FFD166"))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            val p = Ui.dpI(context, 4)
            setPadding(p, Ui.dpI(context, 2), p, Ui.dpI(context, 6))
        }
        // fixed-height footer: 1-line and 2-line titles occupy the same space,
        // so neighboring cards never grow or shrink and second lines never clip
        val footer = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            minimumHeight = Ui.dpI(context, 56)
            addView(title, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
            addView(badges, LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        }
        card.addView(posterFrame)
        card.addView(footer)
        return Holder(card, poster, icon, title, badges, qualityChip, watchedChip)
    }
}

/** The one grid adapter — used by the Home screen AND the directory browser. */
class MediaCardAdapter(
    private val context: Context,
    private val posterLoader: PosterLoader? = null
) : RecyclerView.Adapter<MediaCards.Holder>() {

    var items: List<CardItem> = emptyList()
    var onItemClick: ((CardItem) -> Unit)? = null
    var onItemLongClick: ((CardItem, Int) -> Unit)? = null

    fun indexOfUrl(url: String) = items.indexOfFirst { it.url == url }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MediaCards.Holder =
        MediaCards.createCard(context)

    override fun getItemCount() = items.size

    override fun onBindViewHolder(holder: MediaCards.Holder, position: Int) {
        val item = items[position]
        try {
            // recycled-view safety: clear any PREVIOUS poster BEFORE rebinding
            // so a stale bitmap can never flash through; a new image is shown
            // only after the loader's tag check (poster.tag == item.url) passes
            holder.poster.setImageDrawable(null)
            holder.poster.visibility = View.INVISIBLE
            // the title is unconditional: every card always shows its name
            holder.title.visibility = View.VISIBLE
            holder.title.text = item.title
            holder.badges.text = item.badge
            holder.badges.visibility = if (item.badge.isEmpty()) View.GONE else View.VISIBLE
            holder.chip.text = item.chip
            holder.chip.visibility = if (item.chip.isEmpty()) View.GONE else View.VISIBLE
            holder.watchedChip.visibility = if (item.isWatched) View.VISIBLE else View.GONE
        } catch (_: Throwable) {
        }
        try {
            holder.itemView.setOnClickListener { onItemClick?.invoke(item) }
            holder.itemView.setOnLongClickListener {
                // RecyclerView recycling: the captured `position` can be stale
                // by the time the long click lands — resolve the live index
                val pos = holder.adapterPosition
                if (pos != RecyclerView.NO_POSITION) onItemLongClick?.invoke(item, pos)
                true
            }
            holder.itemView.tag = item.url
            // placeholder glyph follows the item kind: folder icon for folders,
            // film-clip icon for files — a video file never looks like a folder
            holder.icon.fileMode = !item.isFolder
            // recycled cards on Android 5.0–7.0 can keep showing the previous
            // glyph until the next invalidation pass — force the redraw now
            holder.icon.invalidate()
            if (posterLoader != null && item.isFolder) {
                // POSTER RESOLUTION IS FOLDER-ONLY. A FILE url passed to the
                // loader makes Repo.fetch download the WHOLE file body looking
                // for an h5ai table — for a 2 GB video that is an instant OOM.
                // Files never have posters: bind the placeholder and stop.
                holder.icon.visibility = View.VISIBLE
                posterLoader.load(item.url, holder.poster, holder.icon)
            } else {
                // no poster for this item: keep the poster INVISIBLE (not GONE)
                // so the fixed 2:3 frame keeps its exact height — every card in
                // every row stays the same height and bottom-aligned, with the
                // centered placeholder
                holder.icon.visibility = View.VISIBLE
                holder.poster.setImageDrawable(null)
                holder.poster.visibility = View.INVISIBLE
            }
        } catch (_: Throwable) {
        }
    }
}

/** ImageView that always keeps a 2:3 (poster) aspect ratio. */
class PosterView(context: Context) : ImageView(context) {
    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec,
            MeasureSpec.makeMeasureSpec((w * 3f / 2f).toInt(), MeasureSpec.EXACTLY))
    }
}

/** Flat placeholder glyph for cards without a direct poster: a folder for
 *  folders, a film clip with a play triangle for files (no emoji/asset). */
class FolderIconView(context: Context) : View(context) {
    /** true → draw the video-file glyph instead of the folder. */
    var fileMode = false

    private val body = Paint(Paint.ANTI_ALIAS_FLAG)
    private val tab = Paint(Paint.ANTI_ALIAS_FLAG)

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val s = minOf(w, h)
        val cx = w / 2f
        val cy = h / 2f
        val iw = s * 0.42f                 // icon width
        val ih = s * 0.32f                 // icon height
        val left = cx - iw / 2f
        val top = cy - ih / 2f
        val r = s * 0.03f
        body.color = 0xFF3D4757.toInt()
        tab.color = 0xFF55617A.toInt()
        if (fileMode) {
            // film clip: rounded frame + centered play triangle
            canvas.drawRoundRect(RectF(left, top, left + iw, top + ih), r * 1.6f, r * 1.6f, body)
            val tx = cx + iw * 0.06f
            val tw = ih * 0.34f
            val th = ih * 0.36f
            canvas.drawPath(
                android.graphics.Path().apply {
                    moveTo(tx - tw / 2f, cy - th)
                    lineTo(tx - tw / 2f, cy + th)
                    lineTo(tx - tw / 2f + tw * 1.5f, cy)
                    close()
                }, tab)
        } else {
            // folder tab
            canvas.drawRoundRect(RectF(left, top, left + iw * 0.42f, top + ih * 0.32f), r, r, tab)
            // folder body
            canvas.drawRoundRect(RectF(left, top + ih * 0.14f, left + iw, top + ih), r, r, body)
        }
    }
}
