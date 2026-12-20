package net.namekdev.moments

import android.app.Dialog
import android.content.Context
import android.content.res.Resources
import android.os.Build
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.NumberPicker
import android.widget.TextView

fun formatDurationDescription(resources: Resources, minutes: Int, seconds: Int): String = when {
    minutes > 0 && seconds > 0 -> resources.getString(
        R.string.duration_minutes_seconds,
        resources.getQuantityString(R.plurals.minutes_count, minutes, minutes),
        resources.getQuantityString(R.plurals.seconds_count, seconds, seconds),
    )
    minutes > 0 -> resources.getQuantityString(R.plurals.minutes_count, minutes, minutes)
    else -> resources.getQuantityString(R.plurals.seconds_count, seconds, seconds)
}

/**
 * Sage-themed modal allowing users to pick an interval in minutes and seconds
 * before confirming with Done or cancelling without changing the saved setting.
 */
class IntervalPickerDialog(
    private val context: Context,
    initialMinutes: Int,
    initialSeconds: Int,
    private val onConfirm: (Int) -> Unit,
    private val onDismiss: () -> Unit,
) {
    private val dialog = Dialog(context, R.style.PickerDialog)
    internal val minutesPicker: NumberPicker
    internal val secondsPicker: NumberPicker
    private val hint: TextView
    private val mutedColor = context.getColor(R.color.muted)
    private val errorColor = resolveErrorColor(context)

    val isShowing: Boolean get() = dialog.isShowing

    init {
        dialog.setContentView(R.layout.interval_picker_dialog)
        minutesPicker = dialog.findViewById(R.id.interval_minutes_picker)
        secondsPicker = dialog.findViewById(R.id.interval_seconds_picker)
        hint = dialog.findViewById(R.id.interval_picker_hint)

        val safeMinutes = initialMinutes.coerceIn(0, Int.MAX_VALUE / 60)
        val safeSeconds = initialSeconds.coerceIn(0, 59)
        val maxMinutes = maxOf(DEFAULT_MAX_MINUTES, safeMinutes)
        val formatter = NumberPicker.Formatter { value -> value.toString().padStart(2, '0') }

        configureWheel(minutesPicker, 0, maxMinutes, safeMinutes, wrap = false, formatter = formatter)
        configureWheel(secondsPicker, 0, 59, safeSeconds, wrap = true, formatter = formatter)

        if (Build.VERSION.SDK_INT >= 29) {
            val wheelTextSize = context.resources.getDimension(R.dimen.interval_picker_text_size)
            val dividerHeight = (1 * context.resources.displayMetrics.density).toInt().coerceAtLeast(1)
            val ink = context.getColor(R.color.ink)
            for (picker in listOf(minutesPicker, secondsPicker)) {
                picker.textColor = ink
                picker.textSize = wheelTextSize
                picker.selectionDividerHeight = dividerHeight
            }
        }

        val density = context.resources.displayMetrics.density
        val (_, windowHeight) = usableWindowSize(context)
        if (windowHeight < (480 * density) && context.resources.configuration.fontScale < 1.3f) {
            val wheelHeight = (132 * density).toInt()
            for (picker in listOf(minutesPicker, secondsPicker)) {
                picker.layoutParams = picker.layoutParams.apply { height = wheelHeight }
            }
        }

        val onChange = NumberPicker.OnValueChangeListener { _, _, _ ->
            updateHint(minutesPicker.value, secondsPicker.value)
        }
        minutesPicker.setOnValueChangedListener(onChange)
        secondsPicker.setOnValueChangedListener(onChange)
        updateHint(safeMinutes, safeSeconds)

        dialog.findViewById<View>(R.id.interval_picker_close).setOnClickListener { dialog.dismiss() }
        dialog.findViewById<View>(R.id.interval_picker_cancel).setOnClickListener { dialog.dismiss() }
        dialog.findViewById<View>(R.id.interval_picker_confirm).setOnClickListener {
            val (minutes, seconds) = currentMinutesAndSeconds()
            if (minutes == 0 && seconds == 0) {
                reformatWheel(minutesPicker)
                reformatWheel(secondsPicker)
                updateHint(0, 0)
                return@setOnClickListener
            }
            val total = (minutes.toLong() * 60L + seconds.toLong())
                .coerceIn(1L, Int.MAX_VALUE.toLong()).toInt()
            // Clear the dismiss callback first so confirming commits cleanly without a redundant cancel.
            dialog.setOnDismissListener(null)
            dialog.dismiss()
            onConfirm(total)
        }
        dialog.setOnDismissListener { onDismiss() }
    }

    fun show() {
        dialog.window?.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_STATE_HIDDEN)
        dialog.show()
        val density = context.resources.displayMetrics.density
        val (windowWidth, _) = usableWindowSize(context)
        val width = minOf(windowWidth - (40 * density).toInt(), (360 * density).toInt()).coerceAtLeast(1)
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    fun currentMinutesAndSeconds(): Pair<Int, Int> {
        minutesPicker.clearFocus()
        secondsPicker.clearFocus()
        return minutesPicker.value to secondsPicker.value
    }

    fun dismiss(notify: Boolean = true) {
        if (!notify) dialog.setOnDismissListener(null)
        dialog.dismiss()
    }

    private fun updateHint(minutes: Int, seconds: Int) {
        if (minutes == 0 && seconds == 0) {
            hint.setText(R.string.interval_min_error)
            hint.setTextColor(errorColor)
        } else {
            hint.text = formatDurationDescription(context.resources, minutes, seconds)
            hint.setTextColor(mutedColor)
        }
    }

    companion object {
        private const val DEFAULT_MAX_MINUTES = 999

        private fun configureWheel(
            picker: NumberPicker,
            min: Int,
            max: Int,
            initial: Int,
            wrap: Boolean,
            formatter: NumberPicker.Formatter,
        ) {
            picker.minValue = min
            picker.maxValue = max
            picker.setFormatter(formatter)
            picker.wrapSelectorWheel = wrap
            // Force NumberPicker to format the initial value even when it equals the default 0.
            picker.value = if (initial == min && max > min) min + 1 else min
            picker.value = initial.coerceIn(min, max)
        }

        private fun reformatWheel(picker: NumberPicker) {
            val current = picker.value
            if (picker.maxValue > picker.minValue) {
                picker.value = if (current == picker.minValue) picker.minValue + 1 else picker.minValue
                picker.value = current
            }
        }

        private fun resolveErrorColor(context: Context): Int {
            val typed = TypedValue()
            return if (context.theme.resolveAttribute(android.R.attr.colorError, typed, true)) {
                if (typed.resourceId != 0) context.getColor(typed.resourceId) else typed.data
            } else {
                context.getColor(R.color.ink)
            }
        }
    }
}
