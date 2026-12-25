package com.smartfleet.driver.ui

import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.appcompat.widget.SwitchCompat
import com.smartfleet.driver.service.SmartFleetService

/** The look that all screens share: colours for day and night, cards, texts and buttons. */
abstract class BaseActivity : AppCompatActivity() {
    protected val prefs by lazy { getSharedPreferences(SmartFleetService.PREFS, MODE_PRIVATE) }
    protected var darkMode = true

    /** Sets the colours and an empty scrolling page, and returns the column to fill. */
    protected fun createPage(): LinearLayout {
        darkMode = prefs.getBoolean(SmartFleetService.KEY_DARK_MODE, true)
        window.statusBarColor = color("#08101E")
        window.navigationBarColor = color("#08101E")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            window.decorView.systemUiVisibility = if (darkMode) 0 else
                (View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR or View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR)
        }
        if (Build.VERSION.SDK_INT >= 29) {
            window.isStatusBarContrastEnforced = false
            window.isNavigationBarContrastEnforced = false
        }

        val scroll = ScrollView(this).apply {
            isFillViewport = true
            setBackgroundColor(color("#08101E"))
        }
        val page = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(20), dp(24), dp(20), dp(28))
        }
        scroll.addView(page)
        setContentView(scroll)
        return page
    }

    protected fun inputField(value: String, example: String) = EditText(this).apply {
        setSingleLine(true)
        setText(value)
        setHint(example)
        textSize = 16f
        setTextColor(color("#F4F7FC"))
        setHintTextColor(color("#70819A"))
        setPadding(dp(14), dp(12), dp(14), dp(12))
        background = rounded("#0B1729", 12, "#26364B", 1)
    }

    protected fun switchRow(title: String, description: String, control: SwitchCompat): LinearLayout {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, dp(12), 0, dp(12))
        }
        val copy = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        copy.addView(text(title, 16, color("#F4F7FC"), true))
        copy.addView(text(description, 12, color("#91A2B9"), false).apply {
            setPadding(0, dp(4), dp(8), 0)
        })
        row.addView(copy, LinearLayout.LayoutParams(0, -2, 1f))
        row.addView(control)
        return row
    }

    protected fun card() = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL
        setPadding(dp(17), dp(16), dp(17), dp(16))
        background = rounded("#111F32", 18, "#1E3048", 1)
    }

    protected fun sectionTitle(value: String) = text(value, 11, color("#42D6B2"), true).apply {
        letterSpacing = 0.12f
        setPadding(dp(2), 0, 0, dp(9))
    }

    protected fun text(value: String, size: Int, tint: Int, bold: Boolean): TextView =
        TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(tint)
            if (bold) typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            includeFontPadding = true
        }

    protected fun primaryButton(label: String) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 16f
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        setTextColor(color("#06151A"))
        background = rounded("#42D6B2", 15)
    }

    protected fun secondaryButton(label: String) = Button(this).apply {
        text = label
        isAllCaps = false
        textSize = 14f
        setTextColor(color("#DCE6F2"))
        background = rounded("#172941", 13, "#2A3D56", 1)
    }

    protected fun divider(): View = View(this).apply {
        setBackgroundColor(color("#26374D"))
        layoutParams = LinearLayout.LayoutParams(-1, dp(1))
    }

    protected fun gap(height: Int) = View(this).apply {
        layoutParams = LinearLayout.LayoutParams(1, dp(height))
    }

    protected fun rounded(fill: String, radius: Int, stroke: String? = null, strokeWidth: Int = 0) =
        GradientDrawable().apply {
            setColor(color(fill))
            cornerRadius = dp(radius).toFloat()
            if (stroke != null) setStroke(dp(strokeWidth), color(stroke))
        }

    protected fun color(hex: String): Int {
        if (darkMode) return Color.parseColor(hex)
        val light = when (hex.uppercase()) {
            "#08101E" -> "#F2F6FA"
            "#42D6B2" -> "#087F70"
            "#F4F7FC" -> "#17283B"
            "#9BAAC0" -> "#5C6C80"
            "#F4B860" -> "#B87520"
            "#111F32" -> "#FFFFFF"
            "#1E3048" -> "#DCE5EE"
            "#C7D2E2" -> "#26384D"
            "#0B1729" -> "#F5F8FC"
            "#70819A" -> "#8594A6"
            "#26364B" -> "#D1DCE7"
            "#8091A8" -> "#63758B"
            "#06151A" -> "#FFFFFF"
            "#172941" -> "#E8EEF5"
            "#DCE6F2" -> "#26384D"
            "#2A3D56" -> "#D1DCE7"
            "#26374D" -> "#DCE5EE"
            "#0D1D2C" -> "#E6F5F1"
            "#91A2B9" -> "#66788E"
            "#FF7B72" -> "#B3261E"
            else -> hex
        }
        return Color.parseColor(light)
    }
    protected fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()
}
