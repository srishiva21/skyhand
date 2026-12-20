package io.opensky.android.ui

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.drawable.GradientDrawable
import android.text.InputType
import android.text.TextUtils
import android.view.Gravity
import android.view.HapticFeedbackConstants
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import androidx.appcompat.widget.SwitchCompat
import io.opensky.android.design.DesignTokens

/**
 * Accessible Night-Sky UI primitives bound to DesignTokens:
 * - Minimum text size >= 13sp
 * - All interactive touch targets >= 48dp (WCAG / Android Accessibility Scanner compliant)
 * - RTL-safe relative padding & margins
 * - Native SwitchCompat toggles, styled Spinner dropdown, and actionable Fix banners
 */
object UiKit {
    fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    fun nightSurface(context: Context, radiusDp: Int = DesignTokens.RadiusDp.CARD): GradientDrawable =
        GradientDrawable(
            GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(DesignTokens.Color.SURFACE_TOP, DesignTokens.Color.SURFACE_BOTTOM)
        ).apply {
            cornerRadius = context.dp(radiusDp).toFloat()
            setStroke(context.dp(1), DesignTokens.Color.LINE)
        }

    fun card(context: Context): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.VERTICAL
        background = nightSurface(context, DesignTokens.RadiusDp.CARD)
        setPaddingRelative(context.dp(16), context.dp(16), context.dp(16), context.dp(16))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(12) }
    }

    fun heading(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = DesignTokens.TextSizeSp.HEADING
        setTextColor(DesignTokens.Color.TEXT)
        paint.isFakeBoldText = true
        setPaddingRelative(0, 0, 0, context.dp(4))
    }

    fun caption(context: Context, text: String, color: Int = DesignTokens.Color.TEXT_2): TextView =
        TextView(context).apply {
            this.text = text
            textSize = DesignTokens.TextSizeSp.CAPTION
            setTextColor(color)
        }

    fun sectionLabel(context: Context, text: String): TextView = TextView(context).apply {
        this.text = text
        textSize = DesignTokens.TextSizeSp.CAPTION
        setTextColor(DesignTokens.Color.TEXT_3)
        paint.isFakeBoldText = true
        setPaddingRelative(context.dp(4), context.dp(12), 0, context.dp(6))
    }

    fun primaryButton(context: Context, text: String, onClick: () -> Unit): Button = Button(context).apply {
        this.text = text
        isAllCaps = false
        textSize = DesignTokens.TextSizeSp.LABEL
        paint.isFakeBoldText = true
        setTextColor(DesignTokens.Color.ON_LIGHT)
        background = GradientDrawable().apply {
            cornerRadius = context.dp(DesignTokens.RadiusDp.PILL).toFloat()
            setColor(DesignTokens.Color.PRIMARY)
        }
        minimumHeight = context.dp(48)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.dp(8) }
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
    }

    fun secondaryButton(context: Context, text: String, onClick: () -> Unit): Button = Button(context).apply {
        this.text = text
        isAllCaps = false
        textSize = DesignTokens.TextSizeSp.LABEL
        setTextColor(DesignTokens.Color.TEXT)
        gravity = Gravity.START or Gravity.CENTER_VERTICAL
        setPaddingRelative(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
        background = GradientDrawable().apply {
            cornerRadius = context.dp(DesignTokens.RadiusDp.TILE).toFloat()
            setColor(DesignTokens.Color.FILL)
            setStroke(context.dp(1), DesignTokens.Color.LINE)
        }
        minimumHeight = context.dp(48)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.dp(6) }
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
    }

    fun accentButton(context: Context, text: String, onClick: () -> Unit): Button = Button(context).apply {
        this.text = text
        isAllCaps = false
        textSize = DesignTokens.TextSizeSp.LABEL
        paint.isFakeBoldText = true
        setTextColor(DesignTokens.Color.TEXT)
        background = GradientDrawable().apply {
            cornerRadius = context.dp(DesignTokens.RadiusDp.PILL).toFloat()
            setColor(DesignTokens.Color.ACCENT)
        }
        minimumHeight = context.dp(48)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.dp(8) }
        setOnClickListener {
            it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onClick()
        }
    }

    fun switchRow(
        context: Context,
        label: String,
        checked: Boolean,
        onToggle: (Boolean) -> Unit
    ): SwitchCompat = SwitchCompat(context).apply {
        text = label
        isChecked = checked
        textSize = DesignTokens.TextSizeSp.LABEL
        setTextColor(DesignTokens.Color.TEXT)
        minimumHeight = context.dp(48)
        setPaddingRelative(context.dp(14), context.dp(10), context.dp(14), context.dp(10))
        background = GradientDrawable().apply {
            cornerRadius = context.dp(DesignTokens.RadiusDp.TILE).toFloat()
            setColor(DesignTokens.Color.FILL)
            setStroke(context.dp(1), DesignTokens.Color.LINE)
        }
        val states = arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf())
        thumbTintList = ColorStateList(states, intArrayOf(DesignTokens.Color.ICE, DesignTokens.Color.TEXT_2))
        trackTintList = ColorStateList(states, intArrayOf(DesignTokens.Color.ACCENT, DesignTokens.Color.WELL))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.dp(6) }
        setOnCheckedChangeListener { view, isChecked ->
            view.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
            onToggle(isChecked)
        }
    }

    fun dropdown(
        context: Context,
        labels: List<String>,
        selectedIndex: Int,
        contentDesc: String,
        onSelected: (Int) -> Unit
    ): Spinner = Spinner(context).apply {
        contentDescription = contentDesc
        minimumHeight = context.dp(48)
        background = GradientDrawable().apply {
            cornerRadius = context.dp(DesignTokens.RadiusDp.TILE).toFloat()
            setColor(DesignTokens.Color.WELL)
            setStroke(context.dp(1), DesignTokens.Color.LINE)
        }
        setPaddingRelative(context.dp(10), context.dp(4), context.dp(10), context.dp(4))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { topMargin = context.dp(6) }

        val adapter = object : ArrayAdapter<String>(context, android.R.layout.simple_spinner_item, labels) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = (super.getView(position, convertView, parent) as TextView)
                tv.setTextColor(DesignTokens.Color.TEXT)
                tv.textSize = DesignTokens.TextSizeSp.LABEL
                tv.setPaddingRelative(context.dp(6), context.dp(10), context.dp(6), context.dp(10))
                return tv
            }

            override fun getDropDownView(position: Int, convertView: View?, parent: ViewGroup): View {
                val tv = (super.getDropDownView(position, convertView, parent) as TextView)
                tv.setBackgroundColor(DesignTokens.Color.SURFACE_BOTTOM)
                tv.setTextColor(DesignTokens.Color.TEXT)
                tv.textSize = DesignTokens.TextSizeSp.LABEL
                tv.minimumHeight = context.dp(48)
                tv.gravity = Gravity.CENTER_VERTICAL
                tv.setPaddingRelative(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
                return tv
            }
        }
        this.adapter = adapter
        val safeIdx = selectedIndex.coerceIn(0, (labels.size - 1).coerceAtLeast(0))
        setSelection(safeIdx, false)
        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
            private var initialized = false
            override fun onItemSelected(parent: AdapterView<*>?, view: View?, position: Int, id: Long) {
                if (!initialized) {
                    initialized = true
                    if (position == safeIdx) return
                }
                onSelected(position)
            }
            override fun onNothingSelected(parent: AdapterView<*>?) {}
        }
    }

    fun fixBanner(
        context: Context,
        message: String,
        fixLabel: String,
        onFix: () -> Unit
    ): LinearLayout = LinearLayout(context).apply {
        orientation = LinearLayout.HORIZONTAL
        gravity = Gravity.CENTER_VERTICAL
        background = GradientDrawable().apply {
            cornerRadius = context.dp(DesignTokens.RadiusDp.TILE).toFloat()
            setColor(DesignTokens.Color.WELL)
            setStroke(context.dp(1), DesignTokens.Color.WARN)
        }
        setPaddingRelative(context.dp(12), context.dp(10), context.dp(10), context.dp(10))
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            LinearLayout.LayoutParams.WRAP_CONTENT
        ).apply { bottomMargin = context.dp(10) }

        addView(caption(context, message, DesignTokens.Color.WARN).apply {
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = context.dp(8)
            }
        })
        addView(Button(context).apply {
            text = fixLabel
            isAllCaps = false
            textSize = DesignTokens.TextSizeSp.CAPTION
            paint.isFakeBoldText = true
            setTextColor(DesignTokens.Color.ON_LIGHT)
            minimumHeight = context.dp(48)
            minimumWidth = context.dp(76)
            setPaddingRelative(context.dp(14), context.dp(8), context.dp(14), context.dp(8))
            background = GradientDrawable().apply {
                cornerRadius = context.dp(DesignTokens.RadiusDp.PILL).toFloat()
                setColor(DesignTokens.Color.WARN)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onFix()
            }
        })
    }

    fun inputField(context: Context, hintText: String, isPassword: Boolean = false): EditText =
        EditText(context).apply {
            hint = hintText
            textSize = DesignTokens.TextSizeSp.LABEL
            setSingleLine(true)
            if (isPassword) {
                inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            }
            minimumHeight = context.dp(48)
            setTextColor(DesignTokens.Color.TEXT)
            setHintTextColor(DesignTokens.Color.TEXT_3)
            background = GradientDrawable().apply {
                cornerRadius = context.dp(DesignTokens.RadiusDp.TILE).toFloat()
                setColor(DesignTokens.Color.WELL)
                setStroke(context.dp(1), DesignTokens.Color.LINE)
            }
            setPaddingRelative(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(6) }
        }

    fun multiLineInputField(context: Context, hintText: String, minLinesCount: Int = 3): EditText =
        EditText(context).apply {
            hint = hintText
            textSize = DesignTokens.TextSizeSp.LABEL
            minLines = minLinesCount
            maxLines = 6
            gravity = Gravity.TOP or Gravity.START
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_MULTI_LINE
            setTextColor(DesignTokens.Color.TEXT)
            setHintTextColor(DesignTokens.Color.TEXT_3)
            background = GradientDrawable().apply {
                cornerRadius = context.dp(DesignTokens.RadiusDp.TILE).toFloat()
                setColor(DesignTokens.Color.WELL)
                setStroke(context.dp(1), DesignTokens.Color.LINE)
            }
            setPaddingRelative(context.dp(14), context.dp(12), context.dp(14), context.dp(12))
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply { topMargin = context.dp(6) }
        }

    fun tabPill(
        context: Context,
        label: String,
        selected: Boolean,
        isLast: Boolean = false,
        onClick: () -> Unit
    ): TextView =
        TextView(context).apply {
            text = label
            contentDescription = label
            isSelected = selected
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            textSize = DesignTokens.TextSizeSp.CAPTION
            gravity = Gravity.CENTER
            minimumHeight = context.dp(48)
            paint.isFakeBoldText = selected
            setTextColor(if (selected) DesignTokens.Color.ON_LIGHT else DesignTokens.Color.TEXT_2)
            setPaddingRelative(context.dp(10), context.dp(10), context.dp(10), context.dp(10))
            background = GradientDrawable().apply {
                cornerRadius = context.dp(DesignTokens.RadiusDp.PILL).toFloat()
                setColor(if (selected) DesignTokens.Color.PRIMARY else DesignTokens.Color.FILL)
            }
            layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f).apply {
                marginEnd = if (isLast) 0 else context.dp(6)
            }
            setOnClickListener {
                it.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY)
                onClick()
            }
        }

    fun divider(context: Context): View = View(context).apply {
        setBackgroundColor(DesignTokens.Color.LINE)
        layoutParams = LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT,
            context.dp(1)
        ).apply {
            topMargin = context.dp(10)
            bottomMargin = context.dp(10)
        }
    }
}
