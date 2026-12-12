package com.nexa.files.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.nexa.files.App
import com.nexa.files.Prefs
import com.nexa.files.R
import com.nexa.files.core.*
import com.nexa.files.databinding.FragmentHomeBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

class HomeFragment : Fragment() {
    private var _b: FragmentHomeBinding? = null
    private val b get() = _b!!
    private val tilesAdapter = TileAdapter()
    private val sourcesAdapter = RowAdapter()
    private val extrasAdapter = RowAdapter()
    private var counts: Map<FileKind, Int> = emptyMap()

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { res ->
        if (res.values.any { !it } && !Perm.hasMediaAccess(requireContext())) Perms.showDeniedHelp(requireContext())
        refresh()
    }

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentHomeBinding.inflate(i, c, false)
        return b.root
    }

    override fun onViewCreated(v: View, s: Bundle?) {
        b.tiles.layoutManager = GridLayoutManager(requireContext(), 3)
        b.tiles.adapter = tilesAdapter
        b.sources.layoutManager = LinearLayoutManager(requireContext())
        b.sources.adapter = sourcesAdapter
        b.extras.layoutManager = LinearLayoutManager(requireContext())
        b.extras.adapter = extrasAdapter
        b.searchBox.setOnClickListener { startActivity(Intent(requireContext(), SearchActivity::class.java)) }
        b.btnCleanup.setOnClickListener { openTools() }
        b.cardSmart.setOnClickListener { openTools() }
        b.cardStorage.setOnClickListener { openTools(ToolsActivity.TOOL_ANALYZER) }
        b.btnGrant.setOnClickListener { Perms.explainAndRequest(requireContext(), permLauncher) }
        b.btnMore.setOnClickListener { showMenu(it) }
    }

    override fun onResume() { super.onResume(); refresh() }

    override fun onDestroyView() { _b = null; super.onDestroyView() }

    private fun openTools(tool: Int = -1) =
        startActivity(Intent(requireContext(), ToolsActivity::class.java).putExtra(ToolsActivity.EXTRA_TOOL, tool))

    private fun showMenu(anchor: View) {
        val m = PopupMenu(requireContext(), anchor)
        m.menu.add(0, 1, 0, R.string.tools)
        m.menu.add(0, 2, 1, R.string.vault_title)
        m.menu.add(0, 3, 2, R.string.settings)
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> openTools()
                2 -> startActivity(Intent(requireContext(), VaultActivity::class.java))
                3 -> startActivity(Intent(requireContext(), SettingsActivity::class.java))
            }
            true
        }
        m.show()
    }

    private fun refresh() {
        val ctx = context ?: return
        val full = Perm.hasFullAccess(ctx)
        val media = Perm.hasMediaAccess(ctx)
        b.permBanner.show(!full && !media)
        // storage card
        val st = Scanner.storage()
        b.txtUsed.text = Fmt.size(st.used)
        b.txtTotal.text = "| " + Fmt.size(st.total)
        b.barStorage.progress = (st.fraction * 1000).toInt()
        b.txtFree.text = getString(R.string.free_fmt, Fmt.size(st.free))
        buildSources(ctx)
        buildTiles(counts)
        viewLifecycleOwner.lifecycleScope.launch {
            val c = withContext(Dispatchers.IO) { computeCounts(ctx, full) }
            counts = c
            _b?.let { buildTiles(c) }
        }
    }

    private fun computeCounts(ctx: android.content.Context, full: Boolean): Map<FileKind, Int> {
        if (full) {
            return Scanner.categoryCounts(Fs.internalRoot(), Prefs.showHidden) { false }
        }
        val m = HashMap<FileKind, Int>()
        for (k in listOf(FileKind.IMAGE, FileKind.VIDEO, FileKind.AUDIO, FileKind.DOC, FileKind.APK, FileKind.ARCHIVE)) m[k] = Media.categoryCount(ctx, k)
        return m
    }

    private fun buildTiles(c: Map<FileKind, Int>) {
        val defs = listOf(
            Triple(FileKind.IMAGE, R.string.photos, R.drawable.ic_photo),
            Triple(FileKind.VIDEO, R.string.videos, R.drawable.ic_video),
            Triple(FileKind.AUDIO, R.string.audio, R.drawable.ic_audio),
            Triple(FileKind.DOC, R.string.documents, R.drawable.ic_doc),
            Triple(FileKind.APK, R.string.apks, R.drawable.ic_apk),
            Triple(FileKind.ARCHIVE, R.string.archives, R.drawable.ic_archive)
        )
        tilesAdapter.items = defs.map { (k, label, icon) ->
            Tile(icon, getString(label), c[k]?.let { String.format(Locale.getDefault(), "%d", it) } ?: "…") {
                if (k == FileKind.IMAGE || k == FileKind.VIDEO) {
                    val nav = requireActivity().findViewById<BottomNavigationView>(R.id.bottomNav)
                    GalleryFragment.requestedTab = if (k == FileKind.VIDEO) 1 else 0
                    nav.selectedItemId = R.id.nav_gallery
                } else startActivity(Intent(requireContext(), CategoryActivity::class.java).putExtra(CategoryActivity.EXTRA_KIND, k.name))
            }
        }
    }

    private fun buildSources(ctx: android.content.Context) {
        val rows = ArrayList<Row>()
        rows += Row(R.drawable.ic_phone, getString(R.string.internal_storage)) { openPath(Fs.internalRoot()) }
        rows += Row(R.drawable.ic_download, getString(R.string.downloads), null, R.drawable.bg_circle_green) {
            openPath(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS))
        }
        Fs.removableRoots(ctx).forEach { r ->
            rows += Row(R.drawable.ic_sdcard, getString(R.string.sd_card), r.name) { openPath(r) }
        }
        val bt = listOf(File(Environment.getExternalStorageDirectory(), "Bluetooth"), File(Environment.getExternalStorageDirectory(), "Download/Bluetooth")).firstOrNull { it.exists() }
        rows += Row(R.drawable.ic_bluetooth, getString(R.string.bluetooth)) {
            val f = bt ?: File(Environment.getExternalStorageDirectory(), "Bluetooth")
            f.mkdirs(); openPath(f)
        }
        listOf(Environment.DIRECTORY_DCIM, Environment.DIRECTORY_DOCUMENTS, Environment.DIRECTORY_MUSIC, Environment.DIRECTORY_MOVIES, Environment.DIRECTORY_PICTURES).forEach { d ->
            val f = Environment.getExternalStoragePublicDirectory(d)
            if (f.exists()) rows += Row(R.drawable.ic_folder, f.name) { openPath(f) }
        }
        Prefs.safTrees.forEach { s ->
            val node = try { Fs.treeNode(ctx, Uri.parse(s)) } catch (e: Exception) { null }
            if (node != null && node.doc?.canRead() == true) rows += Row(R.drawable.ic_folder, node.name, getString(R.string.chosen_folder)) {
                startActivity(Intent(ctx, BrowserActivity::class.java).putExtra(BrowserActivity.EXTRA_TREE, s))
            }
        }
        sourcesAdapter.rows = rows

        extrasAdapter.rows = listOf(
            Row(R.drawable.ic_lock, getString(R.string.vault_title), getString(R.string.vault_sub)) { startActivity(Intent(ctx, VaultActivity::class.java)) },
            Row(R.drawable.ic_trash, getString(R.string.recently_deleted), null) { startActivity(Intent(ctx, TrashActivity::class.java)) },
            Row(R.drawable.ic_tools, getString(R.string.tools), null) { openTools() }
        )
    }

    private fun openPath(f: File) =
        startActivity(Intent(requireContext(), BrowserActivity::class.java).putExtra(BrowserActivity.EXTRA_PATH, f.absolutePath))

    // ---- tiles
    class Tile(val icon: Int, val label: String, val count: String, val onClick: () -> Unit)

    class TileAdapter : RecyclerView.Adapter<TileAdapter.VH>() {
        var items: List<Tile> = emptyList()
            set(v) { field = v; notifyDataSetChanged() }
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(LayoutInflater.from(p.context).inflate(R.layout.item_tile, p, false))
        override fun getItemCount() = items.size
        override fun onBindViewHolder(h: VH, i: Int) {
            val t = items[i]
            h.icon.setImageResource(t.icon); h.label.text = t.label; h.count.text = t.count
            h.itemView.setOnClickListener { t.onClick() }
        }
        class VH(v: View) : RecyclerView.ViewHolder(v) {
            val icon: ImageView = v.findViewById(R.id.icon)
            val label: TextView = v.findViewById(R.id.label)
            val count: TextView = v.findViewById(R.id.count)
        }
    }
}
