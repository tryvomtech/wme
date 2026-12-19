package com.wme.player

import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import androidx.annotation.DrawableRes
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.wme.player.databinding.ItemOptionBinding
import com.wme.player.databinding.SheetOptionsBinding

/** Modern bottom sheet with a list of options (replaces old popup dialogs). */
object OptionSheet {

    data class Option(
        val label: String,
        val sub: String? = null,
        @DrawableRes val icon: Int? = null,
        val selected: Boolean = false,
    )

    fun show(context: Context, title: String, options: List<Option>, onPick: (Int) -> Unit): BottomSheetDialog {
        val dialog = BottomSheetDialog(context)
        val inflater = LayoutInflater.from(context)
        val b = SheetOptionsBinding.inflate(inflater)
        b.sheetTitle.text = title
        options.forEachIndexed { i, o ->
            val ib = ItemOptionBinding.inflate(inflater, b.items, false)
            ib.optLabel.text = o.label
            if (o.sub != null) {
                ib.optSub.text = o.sub
                ib.optSub.visibility = View.VISIBLE
            }
            if (o.icon != null) {
                ib.optIcon.setImageResource(o.icon)
                ib.optIcon.visibility = View.VISIBLE
            }
            ib.optCheck.visibility = if (o.selected) View.VISIBLE else View.INVISIBLE
            if (o.selected) ib.optLabel.setTextColor(context.getColor(R.color.wme_blue_light))
            ib.root.setOnClickListener {
                dialog.dismiss()
                onPick(i)
            }
            b.items.addView(ib.root)
        }
        b.root.setBackgroundResource(R.drawable.bg_sheet)
        dialog.setContentView(b.root)
        // Solid background (the default container can look see-through over video).
        (b.root.parent as? View)?.setBackgroundColor(Color.TRANSPARENT)
        if (context is PlayerActivity) {
            // Keep the player full screen while the sheet is open.
            dialog.window?.let { w ->
                WindowInsetsControllerCompat(w, w.decorView).apply {
                    hide(WindowInsetsCompat.Type.systemBars())
                    systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                }
            }
        }
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.behavior.skipCollapsed = true
        dialog.show()
        return dialog
    }
}
