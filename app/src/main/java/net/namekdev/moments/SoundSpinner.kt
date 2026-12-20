package net.namekdev.moments

import android.annotation.SuppressLint
import android.app.Dialog
import android.content.Context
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
 * Spinner backed by a sage-themed modal list so every sound has generous padding,
 * the active sound is clearly highlighted, and re-selecting it replays a preview.
 */
class SoundSpinner(context: Context, attrs: AttributeSet) : Spinner(context, attrs) {
    var onSelection: ((Int) -> Unit)? = null
    private var pickerDialog: Dialog? = null

    override fun setSelection(position: Int) {
        super.setSelection(position)
        onSelection?.invoke(position)
    }

    @SuppressLint("ClickableViewAccessibility") // Delegates to the modal dialog; keyboard & TalkBack invoke performClick().
    override fun performClick(): Boolean {
        if (!isEnabled) return false
        val itemsAdapter = adapter ?: return false
        dismissPicker()

        val selected = selectedItemPosition
        val dialog = Dialog(context, R.style.SoundPickerDialog)
        dialog.setContentView(R.layout.sound_picker_dialog)
        dialog.findViewById<TextView>(R.id.picker_title).text = prompt ?: context.getString(R.string.app_name)
        dialog.findViewById<View>(R.id.picker_close).setOnClickListener { dialog.dismiss() }

        val listView = dialog.findViewById<ListView>(R.id.picker_list)
        val mediumFace = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        val regularFace = Typeface.create("sans-serif", Typeface.NORMAL)
        listView.adapter = object : BaseAdapter() {
            override fun getCount(): Int = itemsAdapter.count
            override fun getItem(position: Int): Any? = itemsAdapter.getItem(position)
            override fun getItemId(position: Int): Long = position.toLong()

            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = (convertView ?: LayoutInflater.from(context)
                    .inflate(R.layout.sound_picker_item, parent, false)) as TextView
                val isCurrent = position == selected
                row.text = itemsAdapter.getItem(position)?.toString().orEmpty()
                row.setBackgroundResource(if (isCurrent) R.drawable.picker_item_selected else R.drawable.picker_item_unselected)
                row.setTextColor(context.getColor(if (isCurrent) R.color.accent else R.color.ink))
                row.typeface = if (isCurrent) mediumFace else regularFace
                row.setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, if (isCurrent) R.drawable.ic_check else 0, 0)
                row.isSelected = isCurrent
                if (Build.VERSION.SDK_INT >= 30) {
                    row.stateDescription = if (isCurrent) context.getString(R.string.sound_selected) else null
                }
                row.setOnClickListener {
                    setSelection(position)
                    dialog.dismiss()
                }
                return row
            }
        }
        listView.setOnItemClickListener { _, _, position, _ ->
            setSelection(position)
            dialog.dismiss()
        }

        dialog.setOnDismissListener { if (pickerDialog === dialog) pickerDialog = null }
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
            if (selected >= 0) {
                listView.setSelectionFromTop(selected, listView.height / 3)
            }
        }
        return true
    }

    fun dismissPicker() {
        pickerDialog?.setOnDismissListener(null)
        pickerDialog?.dismiss()
        pickerDialog = null
    }

    override fun onDetachedFromWindow() {
        dismissPicker()
        super.onDetachedFromWindow()
    }
}
