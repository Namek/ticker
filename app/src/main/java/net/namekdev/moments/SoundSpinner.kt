package net.namekdev.moments

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Typeface
import android.os.Build
import android.util.AttributeSet
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.widget.BaseAdapter
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView
import net.namekdev.moments.databinding.SoundPickerDialogBinding

internal fun usableWindowSize(context: Context): Pair<Int, Int> {
    if (Build.VERSION.SDK_INT >= 30) {
        val windowManager = context.getSystemService(WindowManager::class.java)
        val metrics = windowManager.currentWindowMetrics
        val insets = metrics.windowInsets.getInsetsIgnoringVisibility(
            WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout(),
        )
        val bounds = metrics.bounds
        val width = (bounds.width() - insets.left - insets.right).coerceAtLeast(1)
        val height = (bounds.height() - insets.top - insets.bottom).coerceAtLeast(1)
        return width to height
    }
    @Suppress("DEPRECATION")
    val displayMetrics = context.resources.displayMetrics
    return displayMetrics.widthPixels to displayMetrics.heightPixels
}

/**
 * Vertical dialog container that keeps its header and footer pinned while letting
 * the middle ListView wrap tightly on tall windows and scroll within [maxHeightPx].
 */
class SoundPickerLayout(context: Context, attrs: AttributeSet) : LinearLayout(context, attrs) {
    var maxHeightPx: Int = Int.MAX_VALUE

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        val specMode = MeasureSpec.getMode(heightMeasureSpec)
        val specSize = MeasureSpec.getSize(heightMeasureSpec)
        val maxH = when {
            maxHeightPx < Int.MAX_VALUE && specMode != MeasureSpec.UNSPECIFIED -> minOf(specSize, maxHeightPx)
            maxHeightPx < Int.MAX_VALUE -> maxHeightPx
            specMode != MeasureSpec.UNSPECIFIED -> specSize
            else -> Int.MAX_VALUE
        }
        val listView = findViewById<View>(R.id.picker_list)
        if (listView == null || maxH == Int.MAX_VALUE) {
            super.onMeasure(widthMeasureSpec, heightMeasureSpec)
            return
        }
        val widthMode = MeasureSpec.getMode(widthMeasureSpec)
        val widthSize = MeasureSpec.getSize(widthMeasureSpec)
        val childHeightSpec = MeasureSpec.makeMeasureSpec(maxH, MeasureSpec.AT_MOST)
        var chromeHeight = paddingTop + paddingBottom
        var maxChildWidth = 0
        for (i in 0 until childCount) {
            val child = getChildAt(i)
            if (child === listView || child.visibility == GONE) continue
            measureChildWithMargins(child, widthMeasureSpec, 0, childHeightSpec, 0)
            val lp = child.layoutParams as MarginLayoutParams
            chromeHeight += child.measuredHeight + lp.topMargin + lp.bottomMargin
            maxChildWidth = maxOf(maxChildWidth, child.measuredWidth + lp.leftMargin + lp.rightMargin)
        }
        val listLp = listView.layoutParams as MarginLayoutParams
        val availableForList = (maxH - chromeHeight - listLp.topMargin - listLp.bottomMargin).coerceAtLeast(0)
        measureChildWithMargins(
            listView,
            widthMeasureSpec,
            0,
            MeasureSpec.makeMeasureSpec(availableForList, MeasureSpec.AT_MOST),
            0,
        )
        val totalHeight = (chromeHeight + listView.measuredHeight + listLp.topMargin + listLp.bottomMargin)
            .coerceAtMost(maxH)
        maxChildWidth = maxOf(maxChildWidth, listView.measuredWidth + listLp.leftMargin + listLp.rightMargin)
        val measuredWidth = if (widthMode == MeasureSpec.EXACTLY) {
            widthSize
        } else {
            resolveSize(maxChildWidth + paddingLeft + paddingRight, widthMeasureSpec)
        }
        val measuredHeight = if (specMode == MeasureSpec.EXACTLY) {
            specSize
        } else {
            resolveSize(totalHeight, heightMeasureSpec)
        }
        setMeasuredDimension(measuredWidth, measuredHeight)
    }
}

/**
 * ListView that exposes the picker's active selection state cleanly to accessibility
 * services even in touch mode, where ListView resets view-level isSelected on layout.
 */
class SoundPickerListView(context: Context, attrs: AttributeSet) : ListView(context, attrs) {
    var selectedPositionProvider: (() -> Int)? = null

    override fun onInitializeAccessibilityNodeInfoForItem(
        view: View,
        position: Int,
        info: AccessibilityNodeInfo,
    ) {
        super.onInitializeAccessibilityNodeInfoForItem(view, position, info)
        info.isSelected = position == selectedPositionProvider?.invoke()
    }
}

/**
 * Sound selector backed by a sage-themed modal where users can audition sounds freely
 * before confirming with Done or cancelling without changing the saved selection.
 */
class SoundSpinner(context: Context, attrs: AttributeSet) : TextView(context, attrs) {
    var pickerTitle: CharSequence = ""
    var items: List<String> = emptyList()
        set(value) {
            field = value
            updateDisplayText()
        }
    var selectedItemPosition: Int = 0
        private set
    var onConfirm: ((Int) -> Unit)? = null
    var onPreview: ((Int) -> Unit)? = null
    var onOpenPicker: (() -> Unit)? = null
    var onDismissPicker: (() -> Unit)? = null
    var playingPositionProvider: (() -> Int?)? = null

    private var pickerDialog: Dialog? = null
    private var pickerAdapter: BaseAdapter? = null
    private var pendingSelection: Int = 0

    val isPickerShowing: Boolean get() = pickerDialog?.isShowing == true
    val currentPendingSelection: Int get() = pendingSelection

    init {
        isClickable = true
        isFocusable = true
    }

    fun setSelectedPosition(position: Int) {
        selectedItemPosition = if (items.isEmpty()) position.coerceAtLeast(0) else position.coerceIn(0, items.lastIndex)
        updateDisplayText()
    }

    internal fun commitSelection(position: Int) {
        setSelectedPosition(position)
        onConfirm?.invoke(selectedItemPosition)
    }

    fun refreshPicker() {
        pickerAdapter?.notifyDataSetChanged()
    }

    override fun onInitializeAccessibilityNodeInfo(info: AccessibilityNodeInfo) {
        super.onInitializeAccessibilityNodeInfo(info)
        info.className = Spinner::class.java.name
    }

    @SuppressLint("ClickableViewAccessibility") // Delegates to the modal dialog; touch, keyboard & TalkBack invoke performClick().
    override fun performClick(): Boolean {
        super.performClick()
        return openPicker()
    }

    fun openPicker(initialSelection: Int = selectedItemPosition): Boolean {
        if (!isEnabled || items.isEmpty()) return false
        dismissPicker(notify = false)
        pendingSelection = initialSelection.coerceIn(0, items.lastIndex)
        onOpenPicker?.invoke()
        val dialog = Dialog(context, R.style.PickerDialog)
        val dialogBinding = SoundPickerDialogBinding.inflate(LayoutInflater.from(context))
        dialog.setContentView(dialogBinding.root)
        dialogBinding.pickerTitle.text = pickerTitle.ifEmpty { context.getString(R.string.app_name) }

        val cancelAction = { dialog.dismiss() }
        dialogBinding.pickerClose.setOnClickListener { cancelAction() }
        dialogBinding.pickerCancel.setOnClickListener { cancelAction() }
        dialogBinding.pickerConfirm.setOnClickListener {
            val chosen = pendingSelection
            // Clear the dismiss callback first so confirming commits cleanly without a redundant cancel.
            dialog.setOnDismissListener(null)
            pickerDialog = null
            pickerAdapter = null
            dialog.dismiss()
            onDismissPicker?.invoke()
            commitSelection(chosen)
        }

        val listView = dialogBinding.pickerList
        val mediumFace = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val regularFace = Typeface.create("sans-serif", Typeface.NORMAL)
        val accentTint = ColorStateList.valueOf(context.getColor(R.color.accent))
        val listAdapter = object : BaseAdapter() {
            override fun getCount(): Int = items.size
            override fun getItem(position: Int): String = items[position]
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = (convertView ?: LayoutInflater.from(context)
                    .inflate(R.layout.sound_picker_item, parent, false)) as TextView
                val isCurrent = position == pendingSelection
                val isPlaying = position == playingPositionProvider?.invoke()
                val iconRes = when {
                    isPlaying -> R.drawable.ic_sound
                    isCurrent -> R.drawable.ic_check
                    else -> 0
                }
                row.text = items[position]
                row.setBackgroundResource(if (isCurrent) R.drawable.picker_item_selected else R.drawable.picker_item_unselected)
                row.setTextColor(context.getColor(if (isCurrent) R.color.accent else R.color.ink))
                row.typeface = if (isCurrent) mediumFace else regularFace
                row.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, iconRes, 0)
                row.compoundDrawableTintList = if (iconRes != 0) accentTint else null
                row.isSelected = isCurrent
                if (Build.VERSION.SDK_INT >= 30) {
                    row.stateDescription = if (isCurrent) context.getString(R.string.sound_selected) else null
                }
                return row
            }
        }
        pickerAdapter = listAdapter
        listView.choiceMode = ListView.CHOICE_MODE_SINGLE
        listView.selectedPositionProvider = { pendingSelection }
        listView.adapter = listAdapter
        listView.setItemChecked(pendingSelection, true)
        listView.setOnItemClickListener { _, _, position, _ ->
            pendingSelection = position
            listView.setItemChecked(position, true)
            listAdapter.notifyDataSetChanged()
            onPreview?.invoke(position)
        }

        dialog.setOnDismissListener {
            if (pickerDialog === dialog) {
                pickerDialog = null
                pickerAdapter = null
                onDismissPicker?.invoke()
            }
        }

        val density = context.resources.displayMetrics.density
        val (windowWidth, windowHeight) = usableWindowSize(context)
        val width = minOf(windowWidth - (40 * density).toInt(), (400 * density).toInt()).coerceAtLeast(1)
        dialogBinding.root.maxHeightPx = (windowHeight * 0.78f).toInt().coerceAtLeast(1)

        pickerDialog = dialog
        dialog.show()
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        listView.post {
            if (pendingSelection >= 0) {
                listView.setSelectionFromTop(pendingSelection, listView.height / 3)
            }
        }
        return true
    }

    fun dismissPicker(notify: Boolean = true) {
        val hadDialog = pickerDialog != null
        pickerDialog?.setOnDismissListener(null)
        pickerDialog?.dismiss()
        pickerDialog = null
        pickerAdapter = null
        if (hadDialog && notify) onDismissPicker?.invoke()
    }

    override fun onDetachedFromWindow() {
        dismissPicker(notify = false)
        super.onDetachedFromWindow()
    }

    private fun updateDisplayText() {
        text = items.getOrNull(selectedItemPosition).orEmpty()
    }
}
