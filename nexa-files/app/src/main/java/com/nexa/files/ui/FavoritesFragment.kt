package com.nexa.files.ui

import android.content.Intent
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.fragment.app.Fragment
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nexa.files.App
import com.nexa.files.R
import com.nexa.files.core.Node
import com.nexa.files.core.Opener
import com.nexa.files.data.Favs
import com.nexa.files.databinding.FragmentListBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FavoritesFragment : Fragment() {
    private var _b: FragmentListBinding? = null
    private val b get() = _b!!
    private lateinit var adapter: NodeAdapter

    override fun onCreateView(i: LayoutInflater, c: ViewGroup?, s: Bundle?): View {
        _b = FragmentListBinding.inflate(i, c, false); return b.root
    }

    override fun onViewCreated(v: View, s: Bundle?) {
        b.pageTitle.setText(R.string.nav_favorites)
        b.chipScroll.show(false)
        adapter = NodeAdapter(false, { n, _ -> open(n) }, { n, _ -> askRemove(n) })
        b.list.layoutManager = LinearLayoutManager(requireContext())
        b.list.adapter = adapter
    }

    private fun open(n: Node) {
        if (n.isDir) startActivity(Intent(requireContext(), BrowserActivity::class.java).apply {
            if (n.file != null) putExtra(BrowserActivity.EXTRA_PATH, n.file.absolutePath) else putExtra(BrowserActivity.EXTRA_TREE, n.doc!!.uri.toString())
        }) else Opener.open(requireContext(), n)
    }

    private fun askRemove(n: Node) {
        MaterialAlertDialogBuilder(requireContext()).setTitle(n.name).setMessage(R.string.remove_fav_q)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.remove) { _, _ -> viewLifecycleOwner.lifecycleScope.launch { Favs.remove(n.key); load() } }.show()
    }

    override fun onResume() { super.onResume(); load() }
    override fun onHiddenChanged(h: Boolean) { super.onHiddenChanged(h); if (!h) load() }
    override fun onDestroyView() { _b = null; super.onDestroyView() }

    private fun load() {
        val ctx = context ?: return
        viewLifecycleOwner.lifecycleScope.launch {
            val nodes = withContext(Dispatchers.IO) {
                App.instance.db.favorites().all().mapNotNull { Favs.toNode(ctx, it.path, it.uri, it.isDir) }
            }
            _b?.let {
                adapter.favKeys = nodes.map { n -> n.key }.toSet()
                adapter.submit(nodes)
                b.empty.setText(R.string.favorites_empty); b.empty.show(nodes.isEmpty())
            }
        }
    }
}
