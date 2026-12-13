package com.esp32.mirror.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.view.Gravity
import android.view.View
import android.widget.Button
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.TextView
import kotlin.math.roundToInt

object UiTheme {
    val BACKGROUND_TOP = Color.rgb(245, 245, 247)
    val BACKGROUND_BOTTOM = Color.rgb(245, 245, 247)
    val SURFACE = Color.WHITE
    val SURFACE_RAISED = Color.rgb(242, 242, 247)
    val BORDER = Color.rgb(231, 231, 236)
    val CYAN = Color.rgb(0, 122, 255)
    val BLUE = Color.rgb(0, 122, 255)
    val GREEN = Color.rgb(52, 199, 89)
    val AMBER = Color.rgb(255, 159, 10)
    val RED = Color.rgb(255, 69, 58)
    val TEXT = Color.rgb(28, 28, 30)
    val TEXT_SECONDARY = Color.rgb(99, 99, 102)
    val MUTED = Color.rgb(142, 142, 147)

    fun background(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(BACKGROUND_TOP, BACKGROUND_BOTTOM)
    )

    fun card(context: Context, radiusDp: Int = 21): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, radiusDp).toFloat()
            setColor(SURFACE)
            setStroke(dp(context, 1), Color.argb(12, 0, 0, 0))
        }

    fun field(context: Context): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(context, 12).toFloat()
        setColor(SURFACE)
        setStroke(dp(context, 1), BORDER)
    }

    fun primaryButton(context: Context, button: Button) {
        val content = GradientDrawable().apply {
            cornerRadius = dp(context, 13).toFloat()
            setColor(BLUE)
        }
        button.background =
            if (Build.VERSION.SDK_INT >= 21) {
                RippleDrawable(
                    ColorStateList.valueOf(Color.argb(36, 255, 255, 255)),
                    content,
                    null
                )
            } else {
                content
            }
        button.setTextColor(Color.WHITE)
        button.textSize = 14f
        button.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        button.isAllCaps = false
        button.minHeight = dp(context, 47)
        button.setPadding(dp(context, 18), dp(context, 10), dp(context, 18), dp(context, 10))
    }

    fun secondaryButton(context: Context, button: Button) {
        val content = GradientDrawable().apply {
            cornerRadius = dp(context, 13).toFloat()
            setColor(SURFACE)
            setStroke(dp(context, 1), BORDER)
        }
        button.background = RippleDrawable(
            ColorStateList.valueOf(Color.argb(24, 0, 0, 0)),
            content,
            null
        )
        button.setTextColor(BLUE)
        button.textSize = 13f
        button.isAllCaps = false
        button.minHeight = dp(context, 45)
        button.setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8))
    }

    fun styleField(context: Context, field: EditText) {
        field.background = fieldDrawable(context)
        field.setTextColor(TEXT)
        field.setHintTextColor(MUTED)
        field.textSize = 15f
        field.setPadding(dp(context, 14), dp(context, 10), dp(context, 14), dp(context, 10))
        field.minHeight = dp(context, 46)
    }

    fun styleCheck(context: Context, check: CheckBox) {
        check.setTextColor(TEXT)
        check.textSize = 13f
        check.buttonTintList = ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf()
            ),
            intArrayOf(CYAN, MUTED)
        )
        check.setPadding(0, dp(context, 5), 0, dp(context, 5))
    }

    fun styleRadio(context: Context, radio: RadioButton) {
        radio.setTextColor(TEXT)
        radio.textSize = 14f
        radio.setPadding(0, dp(context, 5), 0, dp(context, 5))
        radio.buttonTintList = ColorStateList(
            arrayOf(
                intArrayOf(android.R.attr.state_checked),
                intArrayOf()
            ),
            intArrayOf(CYAN, MUTED)
        )
    }

    fun sectionTitle(context: Context, text: String): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(TEXT_SECONDARY)
            textSize = 13f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(context, 2), 0, 0, dp(context, 10))
        }

    fun body(context: Context, text: String, color: Int = TEXT_SECONDARY): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(color)
            textSize = 14f
            setLineSpacing(dp(context, 2).toFloat(), 1f)
        }

    fun cardLayout(context: Context, title: String): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = card(context)
            setPadding(dp(context, 18), dp(context, 18), dp(context, 18), dp(context, 18))
            addView(sectionTitle(context, title))
        }
    }

    fun addFieldLabel(context: Context, parent: LinearLayout, label: String) {
        parent.addView(TextView(context).apply {
            text = label
            setTextColor(TEXT_SECONDARY)
            textSize = 12f
            gravity = Gravity.START
            setPadding(0, dp(context, 10), 0, dp(context, 5))
        })
    }

    fun dp(context: Context, value: Int): Int =
        (value * context.resources.displayMetrics.density).roundToInt()

    private fun fieldDrawable(context: Context): GradientDrawable =
        GradientDrawable().apply {
            cornerRadius = dp(context, 12).toFloat()
            setColor(SURFACE_RAISED)
            setStroke(dp(context, 1), BORDER)
        }
}
