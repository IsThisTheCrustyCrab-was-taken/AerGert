package de.seemoo.at_tracking_detection.util

import androidx.annotation.ColorRes
import androidx.core.content.ContextCompat
import androidx.databinding.BindingAdapter
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.card.MaterialCardView

@BindingAdapter("setAdapter")
fun RecyclerView.bindRecyclerViewAdapter(adapter: RecyclerView.Adapter<*>) {
    this.run {
        this.setHasFixedSize(false)
        this.adapter = adapter
    }
}

@BindingAdapter("riskColorRes")
fun setCardBackgroundColor(view: MaterialCardView, @ColorRes colorRes: Int) {
    if (colorRes != 0) {
        val color = ContextCompat.getColor(view.context, colorRes)
        view.setCardBackgroundColor(color)
    }
}