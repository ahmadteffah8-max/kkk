package com.nexa.files.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import coil.load
import com.google.android.material.tabs.TabLayout
import com.nexa.files.R
import com.nexa.files.core.*
import com.nexa.files.data.Favs
import com.nexa.files.databinding.FragmentGalleryBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class GalleryFragment : Fragment() {
    private var _b: FragmentGalleryBinding? = null
    private val b get() = _b!!
    private var images: List<MediaItem> = emptyList()
    private var videos: List<MediaItem> = emptyList()
    private lateinit var mediaAdapter: MediaAdapter
    private val albumAdapter = AlbumAdapter { a -> startActivity(Intent(requireContext(), AlbumActivity::class.java).putExtra(AlbumActivity.EXTRA_BUCKET, a.name)) }
    private var tab = 0

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { reload() }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentGalleryBinding.inflate(i, c, false)
        return b.root
    }

    override fun onViewCreated(v: View, s: Bundle?) {
        mediaAdapter = MediaAdapter({ m -> openItem(m) }, { m -> toggleFav(m) })
        b.tabs.addTab(b.tabs.newTab().setText(R.string.photos))
        b.tabs.addTab(b.tabs.newTab().setText(R.string.videos))
        b.tabs.addTab(b.tabs.newTab().setText(R.string.albums))
        b.tabs.addOnTabSelectedListener(object : TabLayout.OnTabSelectedListener {
            override fun onTabSelected(t: TabLayout.Tab) { tab = t.position; render() }
            override fun onTabUnselected(t: TabLayout.Tab?) {}
            override fun onTabReselected(t: TabLayout.Tab?) { b.grid.scrollToPosition(0) }
        })
        b.btnGrant.setOnClickListener { Perms.explainAndRequest(requireContext(), permLauncher) }
    }

    override fun onResume() {
        super.onResume()
        if (requestedTab >= 0) { b.tabs.getTabAt(requestedTab)?.select(); tab = requestedTab; requestedTab = -1 }
        reload()
    }

    override fun onHiddenChanged(hidden: Boolean) {
        super.onHiddenChanged(hidden)
        if (!hidden) {
            if (requestedTab >= 0) { b.tabs.getTabAt(requestedTab)?.select(); tab = requestedTab; requestedTab = -1 }
            reload()
        }
    }

    override fun onDestroyView() { _b = null; super.onDestroyView() }

    private fun spans(): Int = (resources.displayMetrics.widthPixels / resources.displayMetrics.density / 110f).toInt().coerceIn(3, 8)

    private fun reload() {
        val ctx = context ?: return
        if (!Perm.hasMediaAccess(ctx) && !Perm.hasFullAccess(ctx)) {
            b.empty.show(true); b.btnGrant.show(true); b.emptyText.setText(R.string.gallery_need_perm); b.grid.show(false)
            return
        }
        b.progress.show(images.isEmpty() && videos.isEmpty())
        viewLifecycleOwner.lifecycleScope.launch {
            val (i, v, fav) = withContext(Dispatchers.IO) { Triple(Media.images(ctx), Media.videos(ctx), Favs.keys()) }
            images = i; videos = v; mediaAdapter.favKeys = fav
            _b?.let { b.progress.show(false); render() }
        }
    }

    private fun render() {
        if (_b == null) return
        b.btnGrant.show(false)
        when (tab) {
            0, 1 -> {
                val list = if (tab == 0) images else videos
                val lm = GridLayoutManager(requireContext(), spans())
                lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
                    override fun getSpanSize(p: Int) = if (mediaAdapter.isHeader(p)) lm.spanCount else 1
                }
                b.grid.layoutManager = lm
                b.grid.adapter = mediaAdapter
                val out = ArrayList<GEntry>()
                var last = ""
                for (m in list) {
                    val d = Fmt.day(m.dateMs)
                    if (d != last) { out.add(GEntry.Header(d)); last = d }
                    out.add(GEntry.Item(m))
                }
                mediaAdapter.submit(out)
                b.empty.show(list.isEmpty()); b.emptyText.setText(R.string.gallery_empty)
                b.grid.show(list.isNotEmpty())
            }
            else -> {
                val all = (images + videos)
                val groups = all.groupBy { it.bucket ?: "?" }.map { (k, v) -> Album(k, v.size, v.maxByOrNull { it.dateMs }!!) }.sortedByDescending { it.cover.dateMs }
                b.grid.layoutManager = GridLayoutManager(requireContext(), (spans() / 1.6f).toInt().coerceAtLeast(2))
                b.grid.adapter = albumAdapter
                albumAdapter.items = groups
                b.empty.show(groups.isEmpty()); b.emptyText.setText(R.string.gallery_empty)
                b.grid.show(groups.isNotEmpty())
            }
        }
    }

    private fun openItem(m: MediaItem) {
        val ctx = requireContext()
        if (m.isVideo) { Opener.openMedia(ctx, m); return }
        val list = images
        val uris = ArrayList(list.map { x -> x.path?.takeIf { File(it).exists() }?.let { Uri.fromFile(File(it)).toString() } ?: x.uri.toString() })
        val idx = list.indexOfFirst { it.id == m.id }.coerceAtLeast(0)
        startActivity(Intent(ctx, ViewerActivity::class.java).putStringArrayListExtra(ViewerActivity.EXTRA_URIS, uris).putExtra(ViewerActivity.EXTRA_INDEX, idx))
    }

    private fun toggleFav(m: MediaItem) {
        val f = m.path?.let { File(it) } ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val now = Favs.toggle(Node.of(f))
            requireContext().toast(if (now) R.string.added_fav else R.string.removed_fav)
            mediaAdapter.favKeys = Favs.keys(); mediaAdapter.notifyDataSetChanged()
        }
    }

    companion object { var requestedTab = -1 }
}

class Album(val name: String, val count: Int, val cover: MediaItem)

class AlbumAdapter(private val onClick: (Album) -> Unit) : RecyclerView.Adapter<AlbumAdapter.VH>() {
    var items: List<Album> = emptyList()
        set(v) { field = v; notifyDataSetChanged() }
    override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(LayoutInflater.from(p.context).inflate(R.layout.item_album, p, false))
    override fun getItemCount() = items.size
    override fun onBindViewHolder(h: VH, i: Int) {
        val a = items[i]
        h.cover.load(a.cover.uri) { size(384); crossfade(true) }
        h.name.text = a.name
        h.count.text = a.count.toString()
        h.itemView.setOnClickListener { onClick(a) }
    }
    class VH(v: View) : RecyclerView.ViewHolder(v) {
        val cover: ImageView = v.findViewById(R.id.cover)
        val name: TextView = v.findViewById(R.id.albumName)
        val count: TextView = v.findViewById(R.id.albumCount)
    }
}
