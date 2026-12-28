package com.dhakaflix.tv.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Shader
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
 * THE single reusable card + grid component of the app (DRY), restyled to the
 * exact MovieLinkBD (com.mlbd.tv) card anatomy:
 *
 * - 2:3 vertical poster card (~150dp wide on a 5-column TV grid),
 * - 10dp rounded corners, #141821 surface, 1dp #232A38 hairline border,
 * - D-pad focus: 3dp #E50914 crimson ring on the #1C2230 surface + 1.05x scale,
 * - bottom scrim gradient (#000B0D12 -> #E60B0D12) over the lower part of the
 *   poster with the title (13sp semi-bold #F3F5F8, max 2 lines) and the
 *   metadata subtitle (11sp #9AA4B2),
 * - top-right translucent rounded badge (#F5C518 text): year / quality /
 *   Folder tag, top-left watched ✓ badge,
 * - thin #E50914 progress bar along the very bottom edge for
 *   Continue Watching cards.
 *
 * Thumbnail rule unchanged: only a DIRECT image inside that exact folder can
 * become a card thumbnail; folders without one render the dark gradient
 * placeholder (surface -> focused surface) with a centered minimalist
 * folder / film icon — never a raw text link.
 */

/** Row-model consumed by [MediaCardAdapter] on every screen. */
data class CardItem(
    val url: String,
    val title: String,
    val badge: String = "",          // metadata line over the scrim (#9AA4B2)
    val chip: String = "",           // top-right badge (quality / "Folder")
    val isFolder: Boolean = false,
    val isWatched: Boolean = false,
    val progress: Float = -1f        // 0..1 resume fraction, -1 = no progress bar
)

/** The one card view builder — identical look on every screen. */
object MediaCards {
    class Holder(
        val card: FrameLayout,
        val poster: PosterView,
        val icon: FolderIconView,
        val title: TextView,
        val badges: TextView,
        val chip: TextView,
        val watchedChip: TextView,
        val progressEdge: ProgressEdgeView
    ) : RecyclerView.ViewHolder(card)

    fun createCard(context: Context): Holder {
        // outer focus frame: transparent idle (geometry kept via stroke), and
        // on focus the 3dp crimson MovieLinkBD ring around the whole card
        val card = FrameLayout(context).apply {
            layoutParams = FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT
            ).apply { setMargins(Ui.dpI(context, 7), Ui.dpI(context, 7), Ui.dpI(context, 7), Ui.dpI(context, 7)) }
            background = focusFrame(context)
            val pad = Ui.dpI(context, 5)
            setPadding(pad, pad, pad, pad)
            isFocusable = true
            isClickable = true
            Ui.scaleOnFocus(this, 1.05f)
        }
        // inner visual card: #141821 surface, hairline border, rounded corners
        val inner = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = innerCard(context)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {}
        }
        // poster area with 2:3 ratio + corner badges
        val posterFrame = FrameLayout(context)
        val poster = PosterView(context).apply {
            scaleType = ImageView.ScaleType.CENTER_CROP
            // MovieLinkBD placeholder gradient behind artwork: surface -> focus surface
            setBackgroundColor(Color.TRANSPARENT)
        }
        posterFrame.addView(poster, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        // folder placeholder: centered minimalist icon over the dark gradient
        // until a DIRECT image of this exact folder resolves
        val icon = FolderIconView(context)
        posterFrame.addView(icon, FrameLayout.LayoutParams(
            Ui.dpI(context, 48), Ui.dpI(context, 40), Gravity.CENTER))
        // bottom scrim + typography overlay (bg_scrim.xml style)
        val scrimCol = LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.BOTTOM
            background = scrim(context)
            val p = Ui.dpI(context, 6)
            setPadding(p, Ui.dpI(context, 12), p, Ui.dpI(context, 6))
        }
        val title = TextView(context).apply {
            textSize = 13f
            setTextColor(Color.parseColor(Ui.TEXT))
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        val badges = TextView(context).apply {
            textSize = 11f
            setTextColor(Color.parseColor(Ui.TEXT_DIM))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
        }
        scrimCol.addView(title, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        scrimCol.addView(badges, LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT))
        posterFrame.addView(scrimCol, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM))
        // top-right rounded translucent badge (#F5C518 text)
        val qualityChip = TextView(context).apply {
            textSize = 11f
            setTextColor(Color.parseColor(Ui.GOLD))
            background = Ui.badgeBackground(context)
            val p = Ui.dpI(context, 5)
            setPadding(p, Ui.dpI(context, 2), p, Ui.dpI(context, 2))
        }
        posterFrame.addView(qualityChip, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.END
        ).apply { setMargins(0, Ui.dpI(context, 6), Ui.dpI(context, 6), 0) })
        // top-left watched badge
        val watchedChip = TextView(context).apply {
            text = "✓"
            textSize = 12f
            setTextColor(Color.parseColor(Ui.GOLD))
            background = Ui.badgeBackground(context)
            val p = Ui.dpI(context, 5)
            setPadding(p, Ui.dpI(context, 2), p, Ui.dpI(context, 2))
            visibility = View.GONE
        }
        posterFrame.addView(watchedChip, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT, Gravity.TOP or Gravity.START
        ).apply { setMargins(Ui.dpI(context, 6), Ui.dpI(context, 6), 0, 0) })
        // thin #E50914 resume progress bar along the very bottom edge
        val progressEdge = ProgressEdgeView(context).apply {
            visibility = View.GONE
        }
        posterFrame.addView(progressEdge, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, Ui.dpI(context, 3), Gravity.BOTTOM))
        inner.addView(posterFrame)
        card.addView(inner, FrameLayout.LayoutParams(
            FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.WRAP_CONTENT))
        return Holder(card, poster, icon, title, badges, qualityChip, watchedChip, progressEdge)
    }

    /** Idle outer frame: invisible 3dp stroke keeps focused geometry identical. */
    private fun focusFrame(context: Context): android.graphics.drawable.StateListDrawable {
        val r = Ui.dpI(context, 12).toFloat()
        val idle = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(Color.TRANSPARENT)
            setStroke(Ui.dpI(context, 3), Color.TRANSPARENT)
        }
        val focused = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(Color.parseColor(Ui.SURFACE_FOCUS))
            setStroke(Ui.dpI(context, 3), Color.parseColor(Ui.RED))
        }
        return android.graphics.drawable.StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), idle)
        }
    }

    /** Inner card surface: #141821 + 1dp #232A38 hairline, 10dp corners. */
    private fun innerCard(context: Context): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.RECTANGLE
            cornerRadius = Ui.dpI(context, 10).toFloat()
            setColor(Color.parseColor(Ui.SURFACE))
            setStroke(Ui.dpI(context, 1), Color.parseColor(Ui.HAIRLINE))
        }

    /** Bottom scrim: transparent -> #E60B0D12 (bg_scrim.xml style). */
    private fun scrim(context: Context): android.graphics.drawable.GradientDrawable =
        android.graphics.drawable.GradientDrawable(
            android.graphics.drawable.GradientDrawable.Orientation.BOTTOM_TOP,
            intArrayOf(0xE60B0D12.toInt(), 0x000B0D12)
        ).apply { cornerRadius = Ui.dpI(context, 10).toFloat() }
}

/** The one grid adapter — used by the Home rails AND the directory browser. */
class MediaCardAdapter(
    private val context: Context,
    private val posterLoader: PosterLoader? = null
) : RecyclerView.Adapter<MediaCards.Holder>() {

    var items: List<CardItem> = emptyList()
    var onItemClick: ((CardItem) -> Unit)? = null
    var onItemLongClick: ((CardItem, Int) -> Unit)? = null
    /** Fixed card width in px (used by the Home horizontal rails); 0 = fill cell. */
    var itemWidthPx: Int = 0

    fun indexOfUrl(url: String) = items.indexOfFirst { it.url == url }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): MediaCards.Holder =
        MediaCards.createCard(context).also {
            if (itemWidthPx > 0) {
                it.card.layoutParams = FrameLayout.LayoutParams(
                    itemWidthPx, FrameLayout.LayoutParams.WRAP_CONTENT)
            }
        }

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
            // thin red resume bar along the bottom edge
            if (item.progress in 0f..1f) {
                holder.progressEdge.visibility = View.VISIBLE
                holder.progressEdge.fraction = item.progress
            } else {
                holder.progressEdge.visibility = View.GONE
            }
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

/** ImageView that always keeps a 2:3 (poster) aspect ratio and paints the
 *  MovieLinkBD dark gradient placeholder behind the artwork. */
open class PosterView(context: Context) : ImageView(context) {
    private val placeholder = android.graphics.drawable.GradientDrawable(
        android.graphics.drawable.GradientDrawable.Orientation.TL_BR,
        intArrayOf(Color.parseColor(Ui.SURFACE), Color.parseColor(Ui.SURFACE_FOCUS))
    )

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val w = MeasureSpec.getSize(widthMeasureSpec)
        super.onMeasure(widthMeasureSpec,
            MeasureSpec.makeMeasureSpec((w * 3f / 2f).toInt(), MeasureSpec.EXACTLY))
    }

    override fun onDraw(canvas: Canvas) {
        // gradient placeholder always under the artwork
        placeholder.setBounds(0, 0, width, height)
        placeholder.draw(canvas)
        super.onDraw(canvas)
    }
}

/** Thin resume-progress edge (bottom of a Continue Watching card). */
class ProgressEdgeView(context: Context) : View(context) {
    var fraction: Float = 0f
        set(v) { field = v.coerceIn(0f, 1f); invalidate() }

    private val track = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(Ui.HAIRLINE) }
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor(Ui.RED) }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), track)
        if (fraction > 0f) {
            canvas.drawRect(0f, 0f, width * fraction, height.toFloat(), fill)
        }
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
        body.color = 0xFF55617A.toInt()
        tab.color = 0xFF6B7891.toInt()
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

/** Minimal ViewOutlineProvider helper used to clip card children to the
 *  rounded outline of their background drawable. */
open class ViewOutlineProvider : android.view.ViewOutlineProvider() {
    override fun getOutline(view: View, outline: android.graphics.Outline) {
        val bg = view.background
        if (bg is android.graphics.drawable.GradientDrawable) {
            outline.setConvexPath(android.graphics.Path().apply {
                addRoundRect(
                    RectF(0f, 0f, view.width.toFloat(), view.height.toFloat()),
                    Ui.dpI(view.context, 10).toFloat(), Ui.dpI(view.context, 10).toFloat(),
                    android.graphics.Path.Direction.CW
                )
            })
        } else {
            outline.setRect(0, 0, view.width, view.height)
        }
    }
}
