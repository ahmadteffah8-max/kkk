package com.nexa.files.ui

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.nexa.files.R
import com.nexa.files.core.Fmt
import com.nexa.files.core.MediaItem

sealed class GEntry {
    class Header(val text: String) : GEntry()
    class Item(val m: MediaItem) : GEntry()
}

class MediaAdapter(
    private val onClick: (MediaItem) -> Unit,
    private val onLong: (MediaItem) -> Unit
) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
    var entries: List<GEntry> = emptyList()
        private set
    var favKeys: Set<String> = emptySet()

    fun submit(l: List<GEntry>) { entries = l; notifyDataSetChanged() }

    fun isHeader(pos: Int) = entries[pos] is GEntry.Header
    override fun getItemViewType(position: Int) = if (entries[position] is GEntry.Header) 0 else 1
    override fun getItemCount() = entries.size

    override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
        val i = LayoutInflater.from(p.context)
        return if (t == 0) HVH(i.inflate(R.layout.item_header, p, false)) else MVH(i.inflate(R.layout.item_media, p, false))
    }

    override fun onBindViewHolder(h: RecyclerView.ViewHolder, pos: Int) {
        when (val e = entries[pos]) {
            is GEntry.Header -> (h as HVH).t.text = e.text
            is GEntry.Item -> {
                h as MVH
                val m = e.m
                h.thumb.load(m.uri) { size(256); crossfade(true) }
                h.dur.show(m.isVideo); h.play.show(m.isVideo); h.shade.show(m.isVideo)
                if (m.isVideo) h.dur.text = Fmt.duration(m.durationMs)
                h.fav.show(m.key in favKeys)
                h.itemView.setOnClickListener { onClick(m) }
                h.itemView.setOnLongClickListener { onLong(m); true }
            }
        }
    }

    class HVH(v: View) : RecyclerView.ViewHolder(v) { val t: TextView = v.findViewById(R.id.headerText) }
    class MVH(v: View) : RecyclerView.ViewHolder(v) {
        val thumb: ImageView = v.findViewById(R.id.thumb)
        val dur: TextView = v.findViewById(R.id.duration)
        val play: ImageView = v.findViewById(R.id.playIcon)
        val shade: View = v.findViewById(R.id.shade)
        val fav: ImageView = v.findViewById(R.id.fav)
    }
}
