@file:OptIn(UnstableApi::class)

package com.nexa.files.ui

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.nexa.files.R
import com.nexa.files.archive.ArchiveException
import com.nexa.files.archive.ArchiveManager
import com.nexa.files.core.FileKind
import com.nexa.files.core.Fmt
import com.nexa.files.databinding.ActivityVaultViewerBinding
import com.nexa.files.vault.Vault
import com.nexa.files.vault.VaultCodec
import com.nexa.files.vault.VaultDataSource
import com.nexa.files.vault.VaultException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/**
 * Shows vault content straight from the encrypted container:
 * images are decoded in memory, audio/video are streamed through [VaultDataSource] (no file on disk),
 * PDFs / archives use a private temp file that is wiped when the screen closes.
 */
class VaultViewerActivity : VaultBase() {
    private lateinit var b: ActivityVaultViewerBinding
    private var ids: List<String> = emptyList()
    private var player: ExoPlayer? = null
    private var tempFile: File? = null
    private var pdf: PdfRenderer? = null
    private var pdfFd: ParcelFileDescriptor? = null
    private var currentId = ""

    private val saveAs = registerForActivityResult(ActivityResultContracts.CreateDocument("*/*")) { uri ->
        Vault.suppressAutoLock = false
        if (uri != null) exportTo(uri)
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        b = ActivityVaultViewerBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.btnBack.setOnClickListener { finish() }
        ids = intent.getStringArrayListExtra(EXTRA_IDS) ?: emptyList()
        if (ids.isEmpty() || !Vault.isUnlocked()) { finish(); return }
        Vault.unlocked.observe(this) { u -> if (!u) finish() }
        val idx = intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, ids.size - 1)
        currentId = ids[idx]
        b.btnExport.setOnClickListener {
            val e = Vault.entry(currentId) ?: return@setOnClickListener
            Vault.suppressAutoLock = true
            saveAs.launch(e.name)
        }
        show(idx)
    }

    private fun show(idx: Int) {
        val e = Vault.entry(ids[idx])
        if (e == null || e.corrupted) { message(getString(R.string.err_tampered)); return }
        b.title.text = e.name
        when (FileKind.of(e.name, false)) {
            FileKind.IMAGE -> showImages(idx)
            FileKind.VIDEO, FileKind.AUDIO -> playMedia(e.id)
            FileKind.ARCHIVE -> showArchive(e.id, e.name)
            else -> when {
                e.name.lowercase().endsWith(".pdf") -> showPdf(e.id)
                FileKind.ext(e.name) in TEXT_EXT -> showText(e.id)
                else -> message(getString(R.string.vault_no_preview))
            }
        }
    }

    private fun message(t: String) { hideAll(); b.message.text = t; b.message.show(true) }

    private fun hideAll() { listOf<View>(b.pager, b.player, b.pdfList, b.textScroll, b.entryList, b.message, b.progress).forEach { it.show(false) } }

    private fun fail(e: Throwable) {
        message(getString(if (e is VaultException && e.kind == VaultException.Kind.TAMPERED || e is VaultCodec.FormatException) R.string.err_tampered else R.string.err_generic))
    }

    // ---------------------------------------------------------------- images
    private fun showImages(start: Int) {
        hideAll(); b.pager.show(true)
        b.pager.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
            override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
                val z = ZoomImageView(p.context)
                z.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
                return object : RecyclerView.ViewHolder(z) {}
            }
            override fun getItemCount() = ids.size
            override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                val z = h.itemView as ZoomImageView
                z.setImageDrawable(null)
                val id = ids[i]
                lifecycleScope.launch {
                    val bmp = withContext(Dispatchers.IO) { try { decode(id) } catch (e: Exception) { null } }
                    if (bmp != null && h.bindingAdapterPosition == i) z.setImageBitmap(bmp)
                    else if (bmp == null) toast(R.string.err_tampered)
                }
            }
        }
        b.pager.setCurrentItem(start, false)
        b.pager.registerOnPageChangeCallback(object : androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) { currentId = ids[position]; b.title.text = Vault.entry(currentId)?.name ?: "" }
        })
    }

    /** Decrypt + decode in memory with down-sampling; nothing touches the disk. */
    private fun decode(id: String): Bitmap? {
        Vault.reader(id).use { r ->
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeStream(r.stream(), null, o)
            var sample = 1
            val max = maxOf(o.outWidth, o.outHeight)
            while (max / sample > 2048) sample *= 2
            val o2 = BitmapFactory.Options().apply { inSampleSize = sample }
            var bmp = BitmapFactory.decodeStream(r.stream(), null, o2) ?: return null
            val rot = try { ExifInterface(r.stream()).rotationDegrees } catch (e: Exception) { 0 }
            if (rot != 0) {
                val m = Matrix(); m.postRotate(rot.toFloat())
                bmp = Bitmap.createBitmap(bmp, 0, 0, bmp.width, bmp.height, m, true)
            }
            return bmp
        }
    }

    // ----------------------------------------------------------------- media
    private fun playMedia(id: String) {
        hideAll(); b.player.show(true)
        val p = ExoPlayer.Builder(this).build()
        player = p
        b.player.player = p
        val src = ProgressiveMediaSource.Factory(VaultDataSource.factory()).createMediaSource(MediaItem.fromUri(VaultDataSource.uriFor(id)))
        p.setMediaSource(src)
        p.prepare()
        p.playWhenReady = true
        b.player.setControllerVisibilityListener(androidx.media3.ui.PlayerView.ControllerVisibilityListener { v -> b.topBar.visibility = if (v == View.VISIBLE) View.VISIBLE else View.GONE })
    }

    // ------------------------------------------------------------------- pdf
    private fun decryptToTemp(id: String, suffix: String): File {
        val f = Vault.newTemp(suffix)
        tempFile = f
        try { f.outputStream().use { Vault.export(id, it) } } catch (e: Exception) { Vault.wipe(f); tempFile = null; throw e }
        return f
    }

    private fun showPdf(id: String) {
        hideAll(); b.progress.show(true)
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                try {
                    val f = decryptToTemp(id, ".pdf")
                    val fd = ParcelFileDescriptor.open(f, ParcelFileDescriptor.MODE_READ_ONLY)
                    pdfFd = fd
                    pdf = PdfRenderer(fd)
                    null
                } catch (e: Exception) { e }
            }
            b.progress.show(false)
            if (r != null) { fail(r); return@launch }
            val renderer = pdf ?: return@launch
            b.pdfList.show(true)
            b.pdfList.layoutManager = LinearLayoutManager(this@VaultViewerActivity)
            val width = resources.displayMetrics.widthPixels
            b.pdfList.adapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                override fun onCreateViewHolder(p: ViewGroup, t: Int): RecyclerView.ViewHolder {
                    val iv = ImageView(p.context)
                    iv.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                    iv.adjustViewBounds = true; iv.setBackgroundColor(0xFFFFFFFF.toInt()); iv.setPadding(0, 0, 0, dp(6))
                    return object : RecyclerView.ViewHolder(iv) {}
                }
                override fun getItemCount() = renderer.pageCount
                override fun onBindViewHolder(h: RecyclerView.ViewHolder, i: Int) {
                    val iv = h.itemView as ImageView
                    iv.setImageDrawable(null)
                    lifecycleScope.launch {
                        val bmp = withContext(Dispatchers.IO) {
                            try {
                                synchronized(renderer) {
                                    renderer.openPage(i).use { pg ->
                                        val bm = Bitmap.createBitmap(width, (width.toFloat() * pg.height / pg.width).toInt().coerceAtLeast(1), Bitmap.Config.ARGB_8888)
                                        bm.eraseColor(0xFFFFFFFF.toInt())
                                        pg.render(bm, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)
                                        bm
                                    }
                                }
                            } catch (e: Exception) { null }
                        }
                        if (bmp != null && h.bindingAdapterPosition == i) iv.setImageBitmap(bmp)
                    }
                }
            }
        }
    }

    // ------------------------------------------------------------ text/archive
    private fun showText(id: String) {
        hideAll(); b.progress.show(true)
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                try {
                    Vault.reader(id).use { rd ->
                        val n = minOf(rd.plainSize, 2L * 1024 * 1024).toInt()
                        val buf = ByteArray(n)
                        var pos = 0
                        while (pos < n) { val k = rd.readAt(pos.toLong(), buf, pos, n - pos); if (k <= 0) break; pos += k }
                        Result.success(String(buf, 0, pos, Charsets.UTF_8) + if (rd.plainSize > n) "\n\n…" else "")
                    }
                } catch (e: Exception) { Result.failure(e) }
            }
            b.progress.show(false)
            r.onSuccess { b.textView.text = it; b.textScroll.show(true) }.onFailure { fail(it) }
        }
    }

    private fun showArchive(id: String, name: String) {
        hideAll(); b.progress.show(true)
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                try {
                    val f = decryptToTemp(id, "_" + name.replace('/', '_'))
                    val list = ArchiveManager.list(f)
                    Result.success(list.joinToString("\n") { (if (it.isDir) "📁 " else "📄 ") + it.path + (if (!it.isDir && it.size >= 0) "   (" + Fmt.size(it.size) + ")" else "") })
                } catch (e: ArchiveException) { Result.failure(e) } catch (e: Exception) { Result.failure(e) }
                finally { tempFile?.let { Vault.wipe(it) }; tempFile = null }
            }
            b.progress.show(false)
            r.onSuccess { b.textView.text = it; b.textScroll.show(true) }
                .onFailure { e -> if (e is ArchiveException) message(ArchiveUi.message(this@VaultViewerActivity, e)) else fail(e) }
        }
    }

    // ---------------------------------------------------------------- export
    private fun exportTo(uri: Uri) {
        val id = currentId
        lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                try { contentResolver.openOutputStream(uri)!!.use { Vault.export(id, it) }; true } catch (e: Exception) { try { androidx.documentfile.provider.DocumentFile.fromSingleUri(this@VaultViewerActivity, uri)?.delete() } catch (x: Exception) { }; false }
            }
            toast(if (ok) R.string.done else R.string.err_generic)
        }
    }

    // -------------------------------------------------------------- lifecycle
    private fun cleanup() {
        player?.release(); player = null
        try { pdf?.close() } catch (e: Exception) { }
        try { pdfFd?.close() } catch (e: Exception) { }
        pdf = null; pdfFd = null
        tempFile?.let { Vault.wipe(it) }; tempFile = null
    }

    override fun onStop() { super.onStop(); if (isFinishing) cleanup() else { player?.pause() } }
    override fun onDestroy() { cleanup(); super.onDestroy() }

    companion object {
        const val EXTRA_IDS = "ids"
        const val EXTRA_INDEX = "index"
        private val TEXT_EXT = setOf("txt", "md", "csv", "json", "xml", "html", "log", "ini", "conf", "yml", "yaml", "srt")
    }
}
