package com.dhakaflix.tv.ui

import android.content.Context
import android.graphics.Color
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.inputmethod.InputMethodManager
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import com.dhakaflix.tv.data.Settings
import com.dhakaflix.tv.util.Ui

/**
 * Settings screen, styled with MovieLinkBD's dialog_server.xml look: a dark
 * #141821 rounded card floating on the #0B0D12 background, 20dp radius
 * stadium buttons and the crimson focus ring on every D-pad focusable item.
 */
class SettingsScreen(context: Context) : LinearLayout(context) {

    var onBack: (() -> Unit)? = null

    private val urlEdit = EditText(context)
    private val statusText = TextView(context)
    private val toggle = TextView(context)

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.parseColor(Ui.BG))
        val outer = Ui.dpI(context, 48)
        setPadding(outer, outer / 2, outer, outer / 2)
        gravity = Gravity.CENTER_HORIZONTAL

        // dark elevated dialog card
        val card = LinearLayout(context).apply {
            orientation = VERTICAL
            background = Ui.panelBackground(context, 14)
            val pad = Ui.dpI(context, 28)
            setPadding(pad, pad, pad, pad)
        }

        val title = TextView(context).apply {
            text = "⚙  Settings"
            textSize = 26f
            setTextColor(Color.parseColor(Ui.TEXT))
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setPadding(0, Ui.dpI(context, 8), 0, Ui.dpI(context, 4))
        }
        card.addView(title)
        card.addView(TextView(context).apply {
            text = "Server URL & playback preferences"
            textSize = 15f
            setTextColor(Color.parseColor(Ui.TEXT_DIM))
            setPadding(0, 0, 0, Ui.dpI(context, 12))
        })

        fun label(text: String) = TextView(context).apply {
            this.text = text
            textSize = 16f
            setTextColor(Color.parseColor(Ui.TEXT_DIM))
            setPadding(0, Ui.dpI(context, 12), 0, Ui.dpI(context, 4))
        }

        fun button(text: String, onClick: () -> Unit) = TextView(context).apply {
            this.text = text
            textSize = 18f
            setTextColor(Ui.pillTextColors())
            background = Ui.pillBackground(context)
            isFocusable = true
            isClickable = true
            val p = Ui.dpI(context, 20)
            setPadding(p, Ui.dpI(context, 10), p, Ui.dpI(context, 10))
            setOnClickListener { onClick() }
            Ui.scaleOnFocus(this, 1.05f)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dpI(context, 12)
            }
        }

        urlEdit.hint = "Home URL (e.g. ${Settings.DEFAULT_HOME_URL})"
        urlEdit.textSize = 18f
        urlEdit.setTextColor(Color.parseColor(Ui.TEXT))
        urlEdit.setHintTextColor(Color.parseColor(Ui.TEXT_DIM))
        urlEdit.isSingleLine = true
        urlEdit.background = Ui.panelBackground(context, 6)
        urlEdit.setPadding(Ui.dpI(context, 14), Ui.dpI(context, 10), Ui.dpI(context, 14), Ui.dpI(context, 10))
        urlEdit.setOnFocusChangeListener { v, focused ->
            v.background = if (focused) Ui.focusBackground(context, 6) else Ui.panelBackground(context, 6)
            if (focused) {
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(urlEdit, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        urlEdit.setOnClickListener {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(urlEdit, InputMethodManager.SHOW_IMPLICIT)
        }

        statusText.textSize = 15f
        statusText.setTextColor(Color.parseColor(Ui.TEXT_DIM))
        statusText.setPadding(0, Ui.dpI(context, 12), 0, 0)

        toggle.text = "Show non-video files: " + (if (Settings.showNonVideo) "ON" else "OFF")
        toggle.textSize = 18f
        toggle.setTextColor(Ui.pillTextColors())
        toggle.background = Ui.pillBackground(context)
        toggle.isFocusable = true
        toggle.isClickable = true
        val tp = Ui.dpI(context, 20)
        toggle.setPadding(tp, Ui.dpI(context, 10), tp, Ui.dpI(context, 10))
        toggle.setOnClickListener {
            Settings.showNonVideo = !Settings.showNonVideo
            toggle.text = "Show non-video files: " + (if (Settings.showNonVideo) "ON" else "OFF")
        }
        Ui.scaleOnFocus(toggle, 1.05f)
        toggle.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dpI(context, 12)
        }

        val saveBtn = button("Save URL") {
            var u = urlEdit.text.toString().trim()
            if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://$u"
            Settings.homeUrl = u
            statusText.text = "Saved. Go back and the app reloads from $u"
        }
        saveBtn.background = Ui.redButtonBackground(context)
        saveBtn.setTextColor(Color.parseColor(Ui.TEXT))

        card.addView(label("Server / Home page URL"))
        card.addView(urlEdit)
        card.addView(saveBtn)
        card.addView(button("Reset to default") {
            Settings.resetHomeUrl()
            urlEdit.setText(Settings.homeUrl)
            statusText.text = "Reset to ${Settings.DEFAULT_HOME_URL}"
        })
        card.addView(toggle)
        card.addView(statusText)
        statusText.text = ""

        // back pill under the card
        val back = TextView(context).apply {
            text = "◀  Back"
            textSize = 18f
            setTextColor(Ui.pillTextColors())
            background = Ui.pillBackground(context)
            isFocusable = true
            isClickable = true
            val p = Ui.dpI(context, 20)
            setPadding(p, Ui.dpI(context, 10), p, Ui.dpI(context, 10))
            setOnClickListener { onBack?.invoke() }
            Ui.scaleOnFocus(this, 1.05f)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dpI(context, 16)
            }
        }
        addView(card, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.WRAP_CONTENT).apply {
            bottomMargin = Ui.dpI(context, 16)
        })
        addView(back)
    }

    fun onStart() {
        urlEdit.setText(Settings.homeUrl)
        urlEdit.post { urlEdit.requestFocus() }
    }

    fun onStop() {
        val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
        imm.hideSoftInputFromWindow(urlEdit.windowToken, 0)
    }
}
