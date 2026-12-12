package com.nexa.files.ui

import android.content.Intent
import android.os.Bundle
import android.os.Environment
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.nexa.files.App
import com.nexa.files.R
import com.nexa.files.core.*
import com.nexa.files.data.Favs
import com.nexa.files.databinding.FragmentListBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class RecentFragment : Fragment() {
    private var _b: FragmentListBinding? = null
    private val b get() = _b!!
    private lateinit var adapter: NodeAdapter
    private var mode = 0

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentListBinding.inflate(i, c, false); return b.root
    }

    override fun onViewCreated(v: View, s: Bundle?) {
        b.pageTitle.setText(R.string.nav_recent)
        listOf(R.string.recent_opened, R.string.recent_added, R.string.recent_downloaded).forEachIndexed { i, r ->
            val c = Chip(requireContext()); c.setText(r); c.isCheckable = true; c.id = View.generateViewId(); c.tag = i
            b.chips.addView(c)
            if (i == 0) c.isChecked = true
        }
        b.chips.setOnCheckedStateChangeListener { g, ids ->
            val id = ids.firstOrNull() ?: return@setOnCheckedStateChangeListener
            mode = (g.findViewById<View>(id).tag as Int); load()
        }
        adapter = NodeAdapter(false, { n, _ -> open(n) }, { n, _ -> })
        b.list.layoutManager = LinearLayoutManager(requireContext())
        b.list.adapter = adapter
    }

    private fun open(n: Node) {
        if (n.isDir) startActivity(Intent(requireContext(), BrowserActivity::class.java).apply {
            if (n.file != null) putExtra(BrowserActivity.EXTRA_PATH, n.file.absolutePath) else putExtra(BrowserActivity.EXTRA_TREE, n.doc!!.uri.toString())
        }) else Opener.open(requireContext(), n)
    }

    override fun onResume() { super.onResume(); load() }
    override fun onHiddenChanged(h: Boolean) { super.onHiddenChanged(h); if (!h) load() }
    override fun onDestroyView() { _b = null; super.onDestroyView() }

    private fun load() {
        val ctx = context ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val nodes = withContext(Dispatchers.IO) {
                when (mode) {
                    0 -> App.instance.db.recents().all().mapNotNull { Favs.toNode(ctx, it.path, it.uri, it.isDir) }
                    1 -> recentlyAdded(ctx)
                    else -> downloads(ctx)
                }
            }
            val fav = Favs.keys()
            _b?.let {
                adapter.favKeys = fav
                adapter.submit(nodes)
                b.empty.setText(R.string.nothing_here); b.empty.show(nodes.isEmpty())
            }
        }
    }

    private fun recentlyAdded(ctx: android.content.Context): List<Node> {
        val since = System.currentTimeMillis() - 7L * 24 * 3600 * 1000
        if (Perm.hasFullAccess(ctx)) {
            val out = ArrayList<File>()
            Scanner.walk(Fs.internalRoot(), false) { f -> if (f.isFile && f.lastModified() >= since) out.add(f) }
            return out.sortedByDescending { it.lastModified() }.take(150).map { Node.of(it) }
        }
        val all = Media.images(ctx) + Media.videos(ctx) + Media.audio(ctx)
        return all.filter { it.dateMs >= since }.sortedByDescending { it.dateMs }.take(150).mapNotNull { m -> m.path?.let { File(it) }?.takeIf { it.exists() }?.let { Node.of(it) } }
    }

    private fun downloads(ctx: android.content.Context): List<Node> {
        val d = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS)
        val out = ArrayList<File>()
        if (Perm.hasFullAccess(ctx)) Scanner.walk(d, false) { f -> if (f.isFile) out.add(f) }
        else {
            val p = d.absolutePath
            (Media.images(ctx) + Media.videos(ctx) + Media.audio(ctx) + Media.byExtensions(ctx, FileKind.DOCS + FileKind.APKS + FileKind.ARCH)).forEach { m ->
                if (m.path?.startsWith(p) == true) File(m.path).takeIf { it.exists() }?.let { out.add(it) }
            }
        }
        return out.sortedByDescending { it.lastModified() }.take(200).map { Node.of(it) }
    }
}
