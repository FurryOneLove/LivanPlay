package com.shilapi.xcertplay.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.graphics.drawable.StateListDrawable
import android.view.Gravity
import android.widget.Button
import androidx.core.view.doOnLayout
import com.shilapi.xcertplay.DiPlayPalette
import com.shilapi.xcertplay.host.R
import kotlin.math.roundToInt

/**
 * The app's button look, shared by the settings screen and the CarPlay start panel:
 * rounded, accent-filled when primary, outlined card colour otherwise.
 *
 * Text in the "Title · Value" form opens a choice, so it reads as a setting row:
 * start-aligned, muted value, chevron. Any other text stays a centred action button.
 * The plain text is unchanged, so callers and tests keep matching "Title · Value".
 */
internal class SettingButton(
    context: Context,
    private val muted: Int,
    private val accent: Int,
) : Button(context) {
    var action = false
    var cornerReferenceHeight = 56
    var contentOffsetY = 0f

    override fun onDraw(canvas: android.graphics.Canvas) {
        val checkpoint = canvas.save()
        canvas.translate(0f, contentOffsetY)
        super.onDraw(canvas)
        canvas.restoreToCount(checkpoint)
    }

    override fun setText(text: CharSequence?, type: BufferType?) {
        val split = if (action) -1 else text?.indexOf(VALUE_SEPARATOR) ?: -1
        if (text == null || split <= 0) {
            super.setText(text, type)
            gravity = Gravity.CENTER
            setCompoundDrawablesRelative(null, null, null, null)
            return
        }
        val styled = android.text.SpannableString(text).apply {
            setSpan(android.text.style.ForegroundColorSpan(muted), split, text.length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
        }
        super.setText(styled, BufferType.SPANNABLE)
        gravity = Gravity.CENTER_VERTICAL or Gravity.START
        setCompoundDrawablesRelativeWithIntrinsicBounds(null, null,
            context.getDrawable(R.drawable.ic_dp_chevron)?.mutate()?.apply { setTint(accent) }, null)
    }

    companion object {
        const val VALUE_SEPARATOR = " · "
    }
}

internal object LivanButtons {
    /** Paints [button] in the app style for [palette]; call again when the palette changes. */
    fun style(button: SettingButton, palette: DiPlayPalette, primary: Boolean) = button.run {
        val density = resources.displayMetrics.density
        fun dp(value: Int) = (value * density).roundToInt()
        fun rounded(color: Int, stroke: Int, radius: Float = dp(20).toFloat()) = GradientDrawable().apply {
            setColor(color); cornerRadius = radius; setStroke(dp(1), stroke)
        }
        fun focusRing(radiusDp: Int) = StateListDrawable().apply {
            addState(intArrayOf(android.R.attr.state_focused), GradientDrawable().apply {
                setColor(Color.TRANSPARENT); cornerRadius = dp(radiusDp).toFloat(); setStroke(dp(3), palette.focusRing)
            })
        }
        val fill = if (primary) palette.accent else palette.button
        val outline = if (primary) palette.accent else palette.outline
        isAllCaps = false; textSize = 18f
        setTextColor(if (primary) palette.onAccent else palette.primaryText)
        typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        background = RippleDrawable(ColorStateList.valueOf(palette.ripple), rounded(fill, outline), null)
        setPadding(dp(16), 0, dp(16), 0); minHeight = dp(56); stateListAnimator = null
        compoundDrawablePadding = dp(12)
        foreground = focusRing(20)
        doOnLayout {
            // Short buttons retain the full-size button's corner proportions.
            val radius = minOf(dp(20).toFloat(), height * 20f / cornerReferenceHeight)
            background = RippleDrawable(ColorStateList.valueOf(palette.ripple), rounded(fill, outline, radius), null)
            foreground = focusRing((radius / density).roundToInt())
        }
    }
}
