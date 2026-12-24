package com.dhakaflix.tv.util

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.StateListDrawable
import android.view.View

/**
 * Small D-pad UI helpers shared by all screens: dp conversion, the amber
 * focus pill used across menus and cards, and focus-scaling for TV remotes.
 */
object Ui {

    private const val AMBER = "#FFD166"
    private const val PANEL = "#161B22"
    private const val STROKE = "#5A6472"

    /** dp -> pixels, rounded. */
    fun dpI(context: Context, dp: Int): Int =
        (dp * context.resources.displayMetrics.density + 0.5f).toInt()

    /** Amber-tinted rounded background shown behind the focused item. */
    fun focusBackground(context: Context, radiusDp: Int = 10): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dpI(context, radiusDp).toFloat()
            setColor(Color.parseColor("#33FFD166"))
            setStroke(dpI(context, 2), Color.parseColor(AMBER))
        }

    /** Rounded pill for OSD buttons: dark idle state, amber focus state. */
    fun pillBackground(context: Context): Drawable {
        val r = dpI(context, 22).toFloat()
        val idle = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(Color.parseColor("#66161B22"))
            setStroke(dpI(context, 1), Color.parseColor(STROKE))
        }
        val focused = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = r
            setColor(Color.parseColor("#40FFD166"))
            setStroke(dpI(context, 2), Color.parseColor(AMBER))
        }
        return StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), focused)
            addState(intArrayOf(), idle)
        }
    }

    /** Pill text: amber when focused, white otherwise. */
    fun pillTextColors(): ColorStateList = ColorStateList(
        arrayOf(
            intArrayOf(android.R.attr.state_focused),
            intArrayOf()
        ),
        intArrayOf(
            Color.parseColor(AMBER),
            Color.WHITE
        )
    )

    /** Remote-friendly focus feedback: gently scale the focused view up. */
    fun scaleOnFocus(view: View, factor: Float = 1.08f) {
        view.setOnFocusChangeListener { v, focused ->
            v.animate()
                .scaleX(if (focused) factor else 1f)
                .scaleY(if (focused) factor else 1f)
                .setDuration(120)
                .start()
        }
    }
}
