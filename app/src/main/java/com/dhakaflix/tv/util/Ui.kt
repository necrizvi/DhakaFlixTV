package com.dhakaflix.tv.util

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View

/**
 * MovieLinkBD (com.mlbd.tv) design system for DhakaFlixTV: the exact dark
 * cinema palette, D-pad focus treatment and pill geometry shared by every
 * screen. All colors live here as the single source of truth.
 */
object Ui {

    // ---------------------------------------------------------- surfaces
    const val BG = "#0B0D12"          // app background (deep obsidian)
    const val SURFACE = "#141821"     // elevated card / pill / dialog surface
    const val SURFACE_FOCUS = "#1C2230"  // focused / active surface

    // ------------------------------------------------------------ accents
    const val RED = "#E50914"         // primary accent + D-pad focus ring
    const val GOLD = "#F5C518"        // badge accent (year / quality / count)

    // -------------------------------------------------------------- text
    const val TEXT = "#F3F5F8"        // primary text
    const val TEXT_DIM = "#9AA4B2"    // secondary / metadata text

    // ----------------------------------------------------------- strokes
    const val HAIRLINE = "#232A38"    // dividers / unfocused strokes

    /** Legacy aliases kept for readability at call sites. */
    private const val AMBER = GOLD
    private const val PANEL = SURFACE
    private const val STROKE = HAIRLINE

    /** dp -> pixels, rounded. */
    fun dpI(context: Context, dp: Int): Int =
        (dp * context.resources.displayMetrics.density + 0.5f).toInt()

    // ------------------------------------------------------- focus visuals

    /**
     * MovieLinkBD focus treatment: crimson #E50914 ring (3dp) over the focused
     * surface #1C2230. Used by cards, action buttons and dialogs.
     */
    fun focusBackground(context: Context, radiusDp: Int = 10): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpI(context, radiusDp).toFloat()
            setColor(Color.parseColor(SURFACE_FOCUS))
            setStroke(dpI(context, 3), Color.parseColor(RED))
        }

    /** Rounded stadium pill (22dp radius) for OSD buttons: dark idle state, crimson focus state. */
    fun pillBackground(context: Context): Drawable {
        val r = dpI(context, 22).toFloat()
        val idle = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(Color.parseColor("#66141821"))
            setStroke(dpI(context, 1), Color.parseColor(HAIRLINE))
        }
        val focused = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(Color.parseColor("#40E50914"))
            setStroke(dpI(context, 3), Color.parseColor(RED))
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), idle)
        }
    }

    /**
     * Card background state list: unfocused = #141821 surface with a hairline
     * #232A38 stroke; focused = #1C2230 surface with the 3dp #E50914 ring.
     */
    fun cardBackground(context: Context, radiusDp: Int = 10): StateListDrawable {
        val r = dpI(context, radiusDp).toFloat()
        val idle = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(Color.parseColor(SURFACE))
            setStroke(dpI(context, 1), Color.parseColor(HAIRLINE))
        }
        val focused = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(Color.parseColor(SURFACE_FOCUS))
            setStroke(dpI(context, 3), Color.parseColor(RED))
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), idle)
        }
    }

    /** Dark rounded panel used by the settings dialog and detail metadata. */
    fun panelBackground(context: Context, radiusDp: Int = 14): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpI(context, radiusDp).toFloat()
            setColor(Color.parseColor(SURFACE))
            setStroke(dpI(context, 1), Color.parseColor(HAIRLINE))
        }

    /** Rounded translucent badge (bg_badge.xml style) for year / quality chips. */
    fun badgeBackground(context: Context, radiusDp: Int = 5): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpI(context, radiusDp).toFloat()
            setColor(0xCC0B0D12.toInt())
        }

    /** Solid red primary button (Play Now): red fill, brighter red on focus. */
    fun redButtonBackground(context: Context, radiusDp: Int = 22): StateListDrawable {
        val r = dpI(context, radiusDp).toFloat()
        val idle = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(Color.parseColor(RED))
        }
        val focused = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(Color.parseColor("#FF2B35"))
            setStroke(dpI(context, 3), Color.parseColor(TEXT))
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), idle)
        }
    }

    /** Pill text: white when focused (sits on the red ring), dim otherwise. */
    fun pillTextColors(): ColorStateList = ColorStateList(
        arrayOf(
            intArrayOf(android.R.attr.state_focused),
            intArrayOf()
        ),
        intArrayOf(
            Color.parseColor(TEXT),
            Color.parseColor(TEXT_DIM)
        )
    )

    /** Remote-friendly MovieLinkBD motion: 1.05x spring-style tween on focus. */
    fun scaleOnFocus(view: View, factor: Float = 1.05f) {
        view.setOnFocusChangeListener { v, focused ->
            v.animate()
                .scaleX(if (focused) factor else 1f)
                .scaleY(if (focused) factor else 1f)
                .setDuration(140)
                .start()
        }
    }
}
