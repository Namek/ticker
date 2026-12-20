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
import android.widget.BaseAdapter
import android.widget.ListView
import android.widget.Spinner
import android.widget.TextView

/**
 * Spinner backed by a sage-themed modal where users can audition sounds freely
 * before confirming with Done or cancelling without changing the saved selection.
 */
class SoundSpinner(context: Context, attrs: AttributeSet) : Spinner(context, attrs) {
    var onSelection: ((Int) -> Unit)? = null
    var onConfirm: ((Int) -> Unit)? = null
    var onPreview: ((Int) -> Unit)? = null
    var onDismissPreview: (() -> Unit)? = null
    var playingPositionProvider: (() -> Int?)? = null
    private var pickerDialog: Dialog? = null
    private var pickerAdapter: BaseAdapter? = null

    override fun setSelection(position: Int) {
        super.setSelection(position)
        onSelection?.invoke(position)
    }

    private fun commitSelection(position: Int) {
        super.setSelection(position)
        if (onConfirm != null) onConfirm?.invoke(position) else onSelection?.invoke(position)
    }

    fun refreshPicker() {
        pickerAdapter?.notifyDataSetChanged()
    }

    @SuppressLint("ClickableViewAccessibility") // Delegates to the modal dialog; keyboard & TalkBack invoke performClick().
    override fun performClick(): Boolean {
        if (!isEnabled) return false
        val itemsAdapter = adapter ?: return false
        dismissPicker(cancelPreview = false)
        onDismissPreview?.invoke()

        var pendingSelection = selectedItemPosition
        val dialog = Dialog(context, R.style.SoundPickerDialog)
        dialog.setContentView(R.layout.sound_picker_dialog)
        dialog.findViewById<TextView>(R.id.picker_title).text = prompt ?: context.getString(R.string.app_name)

        val cancelAction = { dialog.dismiss() }
        dialog.findViewById<View>(R.id.picker_close).setOnClickListener { cancelAction() }
        dialog.findViewById<View>(R.id.picker_cancel).setOnClickListener { cancelAction() }
        dialog.findViewById<View>(R.id.picker_confirm).setOnClickListener {
            val chosen = pendingSelection
            // Clear the dismiss callback first so confirming commits cleanly without a redundant cancel.
            dialog.setOnDismissListener(null)
            pickerDialog = null
            pickerAdapter = null
            dialog.dismiss()
            onDismissPreview?.invoke()
            commitSelection(chosen)
        }

        val listView = dialog.findViewById<ListView>(R.id.picker_list)
        val mediumFace = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val regularFace = Typeface.create("sans-serif", Typeface.NORMAL)
        val accentTint = ColorStateList.valueOf(context.getColor(R.color.accent))
        val listAdapter = object : BaseAdapter() {
            override fun getCount(): Int = itemsAdapter.count
            override fun getItem(position: Int): Any? = itemsAdapter.getItem(position)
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
                row.text = itemsAdapter.getItem(position)?.toString().orEmpty()
                row.setBackgroundResource(if (isCurrent) R.drawable.picker_item_selected else R.drawable.picker_item_unselected)
                row.setTextColor(context.getColor(if (isCurrent) R.color.accent else R.color.ink))
                row.typeface = if (isCurrent) mediumFace else regularFace
                row.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, iconRes, 0)
                row.compoundDrawableTintList = if (iconRes != 0) accentTint else null
                row.isSelected = isCurrent
                if (Build.VERSION.SDK_INT >= 30) {
                    row.stateDescription = if (isCurrent) context.getString(R.string.sound_selected) else null
                }
                row.setOnClickListener {
                    pendingSelection = position
                    notifyDataSetChanged()
                    onPreview?.invoke(position)
                }
                return row
            }
        }
        pickerAdapter = listAdapter
        listView.adapter = listAdapter
        listView.setOnItemClickListener { _, _, position, _ ->
            pendingSelection = position
            listAdapter.notifyDataSetChanged()
            onPreview?.invoke(position)
        }

        dialog.setOnDismissListener {
            if (pickerDialog === dialog) {
                pickerDialog = null
                pickerAdapter = null
                onDismissPreview?.invoke()
            }
        }
        pickerDialog = dialog
        dialog.show()

        val density = context.resources.displayMetrics.density
        val width = minOf(context.resources.displayMetrics.widthPixels - (40 * density).toInt(), (400 * density).toInt())
        val maxHeight = (context.resources.displayMetrics.heightPixels * 0.78f).toInt()
        dialog.window?.setLayout(width, ViewGroup.LayoutParams.WRAP_CONTENT)
        listView.post {
            val content = listView.parent as? View ?: return@post
            val chromeHeight = content.height - listView.height
            if (content.height > maxHeight && maxHeight > chromeHeight) {
                listView.layoutParams = listView.layoutParams.apply { height = maxHeight - chromeHeight }
                dialog.window?.setLayout(width, maxHeight)
            }
            if (pendingSelection >= 0) {
                listView.setSelectionFromTop(pendingSelection, listView.height / 3)
            }
        }
        return true
    }

    fun dismissPicker(cancelPreview: Boolean = true) {
        val hadDialog = pickerDialog != null
        pickerDialog?.setOnDismissListener(null)
        pickerDialog?.dismiss()
        pickerDialog = null
        pickerAdapter = null
        if (hadDialog && cancelPreview) onDismissPreview?.invoke()
    }

    override fun onDetachedFromWindow() {
        dismissPicker()
        super.onDetachedFromWindow()
    }
}
