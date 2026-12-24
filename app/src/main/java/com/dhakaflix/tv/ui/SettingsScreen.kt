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

/** Settings screen: home URL, reset, non-video toggle. */
class SettingsScreen(context: Context) : LinearLayout(context) {

    var onBack: (() -> Unit)? = null

    private val urlEdit = EditText(context)
    private val statusText = TextView(context)
    private val toggle = TextView(context)

    init {
        orientation = VERTICAL
        setBackgroundColor(Color.parseColor("#0E1116"))
        val pad = Ui.dpI(context, 48)
        setPadding(pad, pad / 2, pad, pad / 2)

        val title = TextView(context).apply {
            text = "Settings"
            textSize = 26f
            setTextColor(Color.WHITE)
            setPadding(0, Ui.dpI(context, 8), 0, Ui.dpI(context, 16))
        }

        fun label(text: String) = TextView(context).apply {
            this.text = text
            textSize = 18f
            setTextColor(Color.parseColor("#9AA3AF"))
            setPadding(0, Ui.dpI(context, 12), 0, Ui.dpI(context, 4))
        }

        fun button(text: String, onClick: () -> Unit) = TextView(context).apply {
            this.text = text
            textSize = 19f
            setTextColor(Color.WHITE)
            background = Ui.focusBackground(context)
            isFocusable = true
            isClickable = true
            val p = Ui.dpI(context, 10)
            setPadding(p * 2, p, p * 2, p)
            setOnClickListener { onClick() }
            Ui.scaleOnFocus(this)
            layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
                topMargin = Ui.dpI(context, 10)
            }
        }

        urlEdit.hint = "Home URL (e.g. ${Settings.DEFAULT_HOME_URL})"
        urlEdit.textSize = 19f
        urlEdit.setTextColor(Color.WHITE)
        urlEdit.setHintTextColor(Color.parseColor("#9AA3AF"))
        urlEdit.isSingleLine = true
        urlEdit.background = Ui.focusBackground(context, 6)
        urlEdit.setPadding(Ui.dpI(context, 12), Ui.dpI(context, 10), Ui.dpI(context, 12), Ui.dpI(context, 10))
        urlEdit.setOnFocusChangeListener { v, focused ->
            if (focused) {
                val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
                imm.showSoftInput(urlEdit, InputMethodManager.SHOW_IMPLICIT)
            }
        }
        urlEdit.setOnClickListener {
            val imm = context.getSystemService(Context.INPUT_METHOD_SERVICE) as InputMethodManager
            imm.showSoftInput(urlEdit, InputMethodManager.SHOW_IMPLICIT)
        }

        statusText.textSize = 17f
        statusText.setTextColor(Color.parseColor("#9AA3AF"))
        statusText.setPadding(0, Ui.dpI(context, 12), 0, 0)

        toggle.text = "Show non-video files: " + (if (Settings.showNonVideo) "ON" else "OFF")
        toggle.textSize = 19f
        toggle.setTextColor(Color.WHITE)
        toggle.background = Ui.focusBackground(context)
        toggle.isFocusable = true
        toggle.isClickable = true
        val tp = Ui.dpI(context, 10)
        toggle.setPadding(tp * 2, tp, tp * 2, tp)
        toggle.setOnClickListener {
            Settings.showNonVideo = !Settings.showNonVideo
            toggle.text = "Show non-video files: " + (if (Settings.showNonVideo) "ON" else "OFF")
        }
        Ui.scaleOnFocus(toggle)
        toggle.layoutParams = LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT).apply {
            topMargin = Ui.dpI(context, 10)
        }

        addView(title)
        addView(label("Home page URL"))
        addView(urlEdit)
        addView(button("Save URL") {
            var u = urlEdit.text.toString().trim()
            if (!u.startsWith("http://") && !u.startsWith("https://")) u = "http://$u"
            Settings.homeUrl = u
            statusText.text = "Saved. Go back and the app reloads from $u"
        })
        addView(button("Reset to default") {
            Settings.resetHomeUrl()
            urlEdit.setText(Settings.homeUrl)
            statusText.text = "Reset to ${Settings.DEFAULT_HOME_URL}"
        })
        addView(toggle)
        addView(statusText)
        statusText.text = ""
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
