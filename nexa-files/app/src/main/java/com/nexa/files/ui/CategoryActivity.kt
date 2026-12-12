package com.nexa.files.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.nexa.files.Prefs
import com.nexa.files.R
import com.nexa.files.core.*
import com.nexa.files.data.Favs
import com.nexa.files.databinding.ActivitySimpleListBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Lists every file of a category (audio, documents, APKs, archives). */
class CategoryActivity : AppCompatActivity() {
    private lateinit var b: ActivitySimpleListBinding
    private lateinit var adapter: NodeAdapter
    private lateinit var kind: FileKind

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        b = ActivitySimpleListBinding.inflate(layoutInflater)
        setContentView(b.root)
        kind = FileKind.valueOf(intent.getStringExtra(EXTRA_KIND) ?: "DOC")
        b.title.setText(when (kind) {
            FileKind.AUDIO -> R.string.audio; FileKind.DOC -> R.string.documents
            FileKind.APK -> R.string.apks; FileKind.ARCHIVE -> R.string.archives; else -> R.string.files_title
        })
        b.btnBack.setOnClickListener { finish() }
        adapter = NodeAdapter(false, { n, _ -> Opener.open(this, n, adapter.items) }, { n, _ -> toggleFav(n) })
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter
        load()
    }

    private fun toggleFav(n: Node) = lifecycleScope.launch {
        val now = Favs.toggle(n)
        toast(if (now) R.string.added_fav else R.string.removed_fav)
        adapter.favKeys = Favs.keys(); adapter.notifyDataSetChanged()
    }

    private fun load() {
        b.progress.show(true)
        lifecycleScope.launch {
            val nodes = withContext(Dispatchers.IO) {
                val full = Perm.hasFullAccess(this@CategoryActivity)
                if (full) {
                    val exts = when (kind) { FileKind.AUDIO -> FileKind.AUD; FileKind.DOC -> FileKind.DOCS; FileKind.APK -> FileKind.APKS; else -> FileKind.ARCH }
                    val out = ArrayList<File>()
                    Scanner.walk(Fs.internalRoot(), Prefs.showHidden) { f -> if (f.isFile && FileKind.ext(f.name) in exts) out.add(f) }
                    out.sortedByDescending { it.lastModified() }.map { Node.of(it) }
                } else {
                    Media.itemsOfKind(this@CategoryActivity, kind).mapNotNull { m -> m.path?.let { File(it) }?.takeIf { it.exists() }?.let { Node.of(it) } }
                }
            }
            adapter.favKeys = Favs.keys()
            adapter.submit(nodes)
            b.progress.show(false)
            b.empty.setText(R.string.nothing_here)
            b.empty.show(nodes.isEmpty())
            b.summary.show(nodes.isNotEmpty())
            b.summary.text = getString(R.string.items_size_fmt, nodes.size, Fmt.size(nodes.sumOf { it.size }))
        }
    }

    companion object { const val EXTRA_KIND = "kind" }
}
