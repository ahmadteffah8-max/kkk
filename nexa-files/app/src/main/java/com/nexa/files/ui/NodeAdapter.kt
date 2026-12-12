package com.nexa.files.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.nexa.files.R
import com.nexa.files.core.Fmt
import com.nexa.files.core.Node

class NodeAdapter(
    var grid: Boolean,
    private val onClick: (Node, Int) -> Unit,
    private val onLong: (Node, Int) -> Unit,
    private val subtitle: (Node) -> String = { n -> if (n.isDir) Fmt.date(n.modified) else Fmt.size(n.size) + "  •  " + Fmt.date(n.modified) }
) : RecyclerView.Adapter<NodeAdapter.VH>() {

    var items: List<Node> = emptyList()
        private set
    val selected = LinkedHashSet<String>()
    var favKeys: Set<String> = emptySet()
    var selecting = false

    fun submit(l: List<Node>) {
        items = l
        selected.retainAll(l.map { it.key }.toSet())
        notifyDataSetChanged()
    }

    fun toggle(pos: Int) {
        val k = items[pos].key
        if (!selected.add(k)) selected.remove(k)
        notifyItemChanged(pos)
    }

    fun selectAll() { selected.clear(); items.forEach { selected.add(it.key) }; notifyDataSetChanged() }
    fun clearSelection() { selected.clear(); notifyDataSetChanged() }
    fun selectedNodes(): List<Node> = items.filter { it.key in selected }

    override fun getItemViewType(position: Int) = if (grid) 1 else 0

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
        val v = LayoutInflater.from(parent.context).inflate(if (viewType == 1) R.layout.item_file_grid else R.layout.item_file, parent, false)
        return VH(v)
    }

    override fun getItemCount() = items.size

    override fun onBindViewHolder(h: VH, position: Int) {
        val n = items[position]
        h.name.text = n.name
        h.sub.text = subtitle(n)
        Thumbs.bind(h.thumb, n)
        val sel = n.key in selected
        h.check.show(sel)
        h.fav.show(n.key in favKeys)
        h.itemView.isActivated = sel
        h.itemView.alpha = if (selecting && !sel) 0.85f else 1f
        h.itemView.setOnClickListener { val p = h.bindingAdapterPosition; if (p >= 0) onClick(items[p], p) }
        h.itemView.setOnLongClickListener { val p = h.bindingAdapterPosition; if (p >= 0) onLong(items[p], p); true }
    }

    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val name: TextView = v.findViewById(R.id.name)
        val sub: TextView = v.findViewById(R.id.sub)
        val check: ImageView = v.findViewById(R.id.check)
        val fav: ImageView = v.findViewById(R.id.fav)
    }
}
