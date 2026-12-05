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
    val BACKGROUND_TOP = Color.rgb(7, 20, 38)
    val BACKGROUND_BOTTOM = Color.rgb(2, 7, 16)
    val SURFACE = Color.rgb(13, 29, 50)
    val SURFACE_RAISED = Color.rgb(18, 43, 70)
    val BORDER = Color.rgb(29, 70, 102)
    val CYAN = Color.rgb(57, 217, 255)
    val BLUE = Color.rgb(53, 132, 255)
    val GREEN = Color.rgb(82, 229, 167)
    val AMBER = Color.rgb(255, 200, 87)
    val RED = Color.rgb(255, 107, 122)
    val TEXT = Color.rgb(242, 250, 255)
    val TEXT_SECONDARY = Color.rgb(164, 190, 211)
    val MUTED = Color.rgb(132, 157, 180)

    fun background(): GradientDrawable = GradientDrawable(
        GradientDrawable.Orientation.TOP_BOTTOM,
        intArrayOf(BACKGROUND_TOP, BACKGROUND_BOTTOM)
    )

    fun card(context: Context, radiusDp: Int = 22): GradientDrawable =
        GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = dp(context, radiusDp).toFloat()
            setColor(Color.argb(242, Color.red(SURFACE), Color.green(SURFACE), Color.blue(SURFACE)))
            setStroke(dp(context, 1), BORDER)
        }

    fun field(context: Context): GradientDrawable = GradientDrawable().apply {
        cornerRadius = dp(context, 14).toFloat()
        setColor(SURFACE_RAISED)
        setStroke(dp(context, 1), Color.rgb(38, 86, 120))
    }

    fun primaryButton(context: Context, button: Button) {
        val content = GradientDrawable(
            GradientDrawable.Orientation.LEFT_RIGHT,
            intArrayOf(Color.rgb(12, 143, 176), Color.rgb(35, 103, 224))
        ).apply {
            cornerRadius = dp(context, 16).toFloat()
        }
        button.background =
            if (Build.VERSION.SDK_INT >= 21) {
                RippleDrawable(
                    ColorStateList.valueOf(Color.argb(70, 255, 255, 255)),
                    content,
                    null
                )
            } else {
                content
            }
        button.setTextColor(Color.WHITE)
        button.textSize = 15f
        button.typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        button.isAllCaps = false
        button.minHeight = dp(context, 52)
        button.setPadding(dp(context, 18), dp(context, 10), dp(context, 18), dp(context, 10))
    }

    fun secondaryButton(context: Context, button: Button) {
        button.background = GradientDrawable().apply {
            cornerRadius = dp(context, 14).toFloat()
            setColor(SURFACE_RAISED)
            setStroke(dp(context, 1), BORDER)
        }
        button.setTextColor(TEXT)
        button.textSize = 14f
        button.isAllCaps = false
        button.minHeight = dp(context, 46)
        button.setPadding(dp(context, 14), dp(context, 8), dp(context, 14), dp(context, 8))
    }

    fun styleField(context: Context, field: EditText) {
        field.background = fieldDrawable(context)
        field.setTextColor(TEXT)
        field.setHintTextColor(MUTED)
        field.textSize = 15f
        field.setPadding(dp(context, 16), dp(context, 12), dp(context, 16), dp(context, 12))
        field.minHeight = dp(context, 52)
    }

    fun styleCheck(context: Context, check: CheckBox) {
        check.setTextColor(TEXT)
        check.textSize = 14f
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
            setTextColor(CYAN)
            textSize = 13f
            letterSpacing = 0.12f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(dp(context, 2), dp(context, 4), 0, dp(context, 10))
        }

    fun body(context: Context, text: String, color: Int = TEXT_SECONDARY): TextView =
        TextView(context).apply {
            this.text = text
            setTextColor(color)
            textSize = 13f
            setLineSpacing(dp(context, 2).toFloat(), 1f)
        }

    fun cardLayout(context: Context, title: String): LinearLayout {
        return LinearLayout(context).apply {
            orientation = LinearLayout.VERTICAL
            background = card(context)
            setPadding(dp(context, 16), dp(context, 16), dp(context, 16), dp(context, 16))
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
            cornerRadius = dp(context, 14).toFloat()
            setColor(SURFACE_RAISED)
            setStroke(dp(context, 1), BORDER)
        }
}
