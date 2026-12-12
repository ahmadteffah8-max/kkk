package com.nexa.files.ui

import android.content.Intent
import android.os.Bundle
import android.provider.MediaStore
import android.text.Editable
import android.text.TextWatcher
import android.view.View
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.chip.Chip
import com.nexa.files.Prefs
import com.nexa.files.R
import com.nexa.files.core.*
import com.nexa.files.databinding.ActivitySearchBinding
import kotlinx.coroutines.*
import java.io.File

class SearchActivity : AppCompatActivity() {
    private lateinit var b: ActivitySearchBinding
    private lateinit var adapter: NodeAdapter
    private var job: Job? = null
    private var filter = Scanner.Filter.ALL
    private val results = ArrayList<Node>()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        b = ActivitySearchBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.btnBack.setOnClickListener { finish() }
        adapter = NodeAdapter(false, { n, _ -> Opener.open(this, n, results.filter { !it.isDir }) }, { n, _ -> showLocation(n) },
            { n -> (n.file?.parent ?: "") + "  •  " + (if (n.isDir) "" else Fmt.size(n.size)) })
        b.results.layoutManager = LinearLayoutManager(this)
        b.results.adapter = adapter
        val chips = listOf(
            Scanner.Filter.ALL to R.string.filter_all, Scanner.Filter.PDF to R.string.filter_pdf, Scanner.Filter.IMAGE to R.string.filter_images,
            Scanner.Filter.VIDEO to R.string.filter_videos, Scanner.Filter.APK to R.string.filter_apk, Scanner.Filter.LARGE to R.string.filter_large
        )
        chips.forEachIndexed { i, (f, r) ->
            val c = Chip(this); c.setText(r); c.isCheckable = true; c.id = View.generateViewId(); c.tag = f
            b.filters.addView(c); if (i == 0) c.isChecked = true
        }
        b.filters.setOnCheckedStateChangeListener { g, ids ->
            val id = ids.firstOrNull() ?: return@setOnCheckedStateChangeListener
            filter = g.findViewById<View>(id).tag as Scanner.Filter; run()
        }
        b.query.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(a: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun onTextChanged(a: CharSequence?, x: Int, y: Int, z: Int) {}
            override fun afterTextChanged(e: Editable?) { run() }
        })
        b.query.requestFocus()
    }

    /** Live search: every keystroke cancels the previous scan and starts a new one on a background thread. */
    private fun run() {
        job?.cancel()
        val q = b.query.text.toString().trim()
        results.clear(); adapter.submit(emptyList())
        if (q.isEmpty() && filter == Scanner.Filter.ALL) { b.status.text = ""; return }
        b.status.setText(R.string.searching)
        job = lifecycleScope.launch {
            delay(200)
            val full = Perm.hasFullAccess(this@SearchActivity)
            withContext(Dispatchers.IO) {
                if (full) {
                    val roots = listOf(Fs.internalRoot()) + Fs.removableRoots(this@SearchActivity)
                    for (r in roots) Scanner.search(r, q, filter, Prefs.showHidden, 1000, { !isActive }) { batch ->
                        val nodes = batch.map { Node.of(it) }
                        launch(Dispatchers.Main) { results.addAll(nodes); adapter.submit(ArrayList(results)); b.status.text = getString(R.string.results_fmt, results.size) }
                    }
                } else {
                    mediaSearch(q).forEach { results.add(it) }
                    withContext(Dispatchers.Main) { adapter.submit(ArrayList(results)) }
                }
            }
            b.status.text = if (results.isEmpty()) getString(R.string.no_results) else getString(R.string.results_fmt, results.size)
        }
    }

    /** Without All-files access: search what MediaStore is allowed to show us. */
    private fun mediaSearch(q: String): List<Node> {
        val items = when (filter) {
            Scanner.Filter.IMAGE -> Media.images(this)
            Scanner.Filter.VIDEO -> Media.videos(this)
            Scanner.Filter.PDF -> Media.byExtensions(this, setOf("pdf"))
            Scanner.Filter.APK -> Media.byExtensions(this, FileKind.APKS)
            else -> Media.images(this) + Media.videos(this) + Media.audio(this) + Media.byExtensions(this, FileKind.DOCS + FileKind.APKS + FileKind.ARCH)
        }
        return items.asSequence().filter { q.isEmpty() || it.name.contains(q, true) }
            .filter { filter != Scanner.Filter.LARGE || it.size >= Scanner.LARGE_BYTES }
            .mapNotNull { m -> m.path?.let { File(it) }?.takeIf { it.exists() }?.let { Node.of(it) } }.take(1000).toList()
    }

    private fun showLocation(n: Node) {
        val parent = n.file?.parentFile ?: return
        startActivity(Intent(this, BrowserActivity::class.java).putExtra(BrowserActivity.EXTRA_PATH, parent.absolutePath))
    }
}
