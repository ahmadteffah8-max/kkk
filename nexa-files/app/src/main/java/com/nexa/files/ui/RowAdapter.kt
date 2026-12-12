package com.nexa.files.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.nexa.files.R

class Row(val icon: Int, val title: String, val subtitle: String? = null, val bg: Int = R.drawable.bg_circle_blue, val onClick: () -> Unit)

/** Rounded-icon row used for "Sources" and the extras card on Home, and the Tools menu. */
class RowAdapter : RecyclerView.Adapter<RowAdapter.VH>() {
    var rows: List<Row> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }

    override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(LayoutInflater.from(p.context).inflate(R.layout.item_source, p, false))
    override fun getItemCount() = rows.size
    override fun onBindViewHolder(h: VH, i: Int) {
        val r = rows[i]
        h.icon.setImageResource(r.icon)
        h.bg.setBackgroundResource(r.bg)
        h.title.text = r.title
        h.sub.show(r.subtitle != null)
        h.sub.text = r.subtitle
        h.itemView.setOnClickListener { r.onClick() }
        h.chevron.scaleX = if (h.itemView.layoutDirection == View.LAYOUT_DIRECTION_RTL) -1f else 1f
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val icon: ImageView = v.findViewById(R.id.icon)
        val bg: FrameLayout = v.findViewById(R.id.iconBg)
        val title: TextView = v.findViewById(R.id.title)
        val sub: TextView = v.findViewById(R.id.subtitle)
        val chevron: ImageView = v.findViewById(R.id.chevron)
    }
}
