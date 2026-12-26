package io.github.shengpeiyap.autoclicker

import android.content.Context
import android.graphics.Color
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import kotlin.math.roundToInt

/**
 * Number fields typed on keys inside the panel. A system keyboard would need the panel to take
 * the focus, which makes full-screen apps underneath show their system bars and shift.
 */
class NumberPad(context: Context) : LinearLayout(context) {
    private val density = resources.displayMetrics.density
    private fun dp(value: Int) = (value * density).roundToInt()
    private var active: TextView? = null
    private var fresh = false // the next key replaces the old number

    init {
        orientation = VERTICAL
        visibility = View.GONE
        for (row in listOf("123", "456", "789", ".0⌫")) {
            addView(LinearLayout(context).apply {
                for (key in row) {
                    addView(TextView(context).apply {
                        text = key.toString()
                        textSize = 18f
                        gravity = Gravity.CENTER
                        setTextColor(Color.BLACK)
                        background = box(0xFFDDDDDD.toInt())
                        setOnClickListener { press(key) }
                    }, LayoutParams(0, dp(40), 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) })
                }
            })
        }
    }

    private fun box(color: Int) = GradientDrawable().apply {
        setColor(color)
        cornerRadius = dp(6).toFloat()
    }

    fun field(value: String) = TextView(context).apply {
        text = value
        textSize = 18f
        setTextColor(Color.BLACK)
        setPadding(dp(8), dp(6), dp(8), dp(6))
        background = box(0xFFE8E8E8.toInt())
        setOnClickListener { select(this) }
    }

    private fun select(field: TextView) {
        active?.background = box(0xFFE8E8E8.toInt())
        active = field
        fresh = true
        field.background = box(0xFFF2C4C0.toInt())
        visibility = View.VISIBLE
    }

    private fun press(key: Char) {
        val field = active ?: return
        val old = if (fresh) "" else field.text.toString()
        fresh = false
        field.text = when {
            key == '⌫' -> old.dropLast(1)
            key == '.' && '.' in old -> old
            old.length >= 8 -> old
            else -> old + key
        }
    }
}
