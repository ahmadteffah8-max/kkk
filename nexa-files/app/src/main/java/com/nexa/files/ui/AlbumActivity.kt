package com.nexa.files.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import com.nexa.files.R
import com.nexa.files.core.*
import com.nexa.files.data.Favs
import com.nexa.files.databinding.ActivitySimpleListBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class AlbumActivity : AppCompatActivity() {
    private lateinit var b: ActivitySimpleListBinding
    private lateinit var adapter: MediaAdapter
    private var items: List<MediaItem> = emptyList()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        b = ActivitySimpleListBinding.inflate(layoutInflater)
        setContentView(b.root)
        val bucket = intent.getStringExtra(EXTRA_BUCKET) ?: ""
        b.title.text = bucket
        b.btnBack.setOnClickListener { finish() }
        adapter = MediaAdapter({ open(it) }, { })
        val spans = (resources.displayMetrics.widthPixels / resources.displayMetrics.density / 110f).toInt().coerceIn(3, 8)
        val lm = GridLayoutManager(this, spans)
        lm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() { override fun getSpanSize(p: Int) = if (adapter.isHeader(p)) spans else 1 }
        b.list.layoutManager = lm
        b.list.adapter = adapter
        b.progress.show(true)
        lifecycleScope.launch {
            val (list, fav) = withContext(Dispatchers.IO) {
                (Media.images(this@AlbumActivity) + Media.videos(this@AlbumActivity)).filter { it.bucket == bucket }.sortedByDescending { it.dateMs } to Favs.keys()
            }
            items = list; adapter.favKeys = fav
            val out = ArrayList<GEntry>(); var last = ""
            for (m in list) { val d = Fmt.day(m.dateMs); if (d != last) { out.add(GEntry.Header(d)); last = d }; out.add(GEntry.Item(m)) }
            adapter.submit(out)
            b.progress.show(false)
            b.empty.setText(R.string.gallery_empty); b.empty.show(list.isEmpty())
        }
    }

    private fun open(m: MediaItem) {
        if (m.isVideo) { Opener.openMedia(this, m); return }
        val imgs = items.filter { !it.isVideo }
        val uris = ArrayList(imgs.map { x -> x.path?.takeIf { File(it).exists() }?.let { Uri.fromFile(File(it)).toString() } ?: x.uri.toString() })
        startActivity(Intent(this, ViewerActivity::class.java).putStringArrayListExtra(ViewerActivity.EXTRA_URIS, uris).putExtra(ViewerActivity.EXTRA_INDEX, imgs.indexOfFirst { it.id == m.id }.coerceAtLeast(0)))
    }

    companion object { const val EXTRA_BUCKET = "bucket" }
}
