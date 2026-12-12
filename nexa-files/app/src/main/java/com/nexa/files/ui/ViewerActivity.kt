package com.nexa.files.ui

import android.app.WallpaperManager
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.MediaStore
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.documentfile.provider.DocumentFile
import androidx.exifinterface.media.ExifInterface
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import coil.load
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nexa.files.R
import com.nexa.files.core.*
import com.nexa.files.data.Favs
import com.nexa.files.databinding.ActivityViewerBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

class ViewerActivity : AppCompatActivity() {
    private lateinit var b: ActivityViewerBinding
    private val uris = ArrayList<String>()
    private var barsVisible = true
    private var pendingDeleteUri: String? = null

    private val deleteRequest = registerForActivityResult(ActivityResultContracts.StartIntentSenderForResult()) { r ->
        if (r.resultCode == RESULT_OK) pendingDeleteUri?.let { removeFromList(it) }
        pendingDeleteUri = null
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        WindowCompat.setDecorFitsSystemWindows(window, false)
        b = ActivityViewerBinding.inflate(layoutInflater)
        setContentView(b.root)
        uris.addAll(intent.getStringArrayListExtra(EXTRA_URIS) ?: arrayListOf())
        if (uris.isEmpty()) { finish(); return }
        b.pager.adapter = PagerAdapter()
        b.pager.setCurrentItem(intent.getIntExtra(EXTRA_INDEX, 0).coerceIn(0, uris.size - 1), false)
        b.pager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            override fun onPageSelected(position: Int) { updateTitle() }
        })
        b.btnBack.setOnClickListener { finish() }
        b.actShare.setOnClickListener { share() }
        b.actFav.setOnClickListener { toggleFav() }
        b.actInfo.setOnClickListener { info() }
        b.actWallpaper.setOnClickListener { wallpaper() }
        b.actDelete.setOnClickListener { delete() }
        updateTitle()
    }

    private fun cur(): String = uris[b.pager.currentItem.coerceIn(0, uris.size - 1)]
    private fun fileOf(u: String): File? = Uri.parse(u).takeIf { it.scheme == "file" }?.path?.let { File(it) }

    private fun nodeOf(u: String): Node? {
        fileOf(u)?.let { return Node.of(it) }
        return DocumentFile.fromSingleUri(this, Uri.parse(u))?.let { Node.of(it) }
    }

    private fun shareUri(u: String): Uri? = fileOf(u)?.let { Opener.uriForFile(this, it) } ?: Uri.parse(u)

    private fun nameOf(u: String): String = fileOf(u)?.name ?: nodeOf(u)?.name ?: ""

    private fun updateTitle() {
        b.title.text = nameOf(cur())
        b.counter.text = "${b.pager.currentItem + 1} / ${uris.size}"
        lifecycleScope.launch {
            val n = nodeOf(cur())
            val fav = n != null && Favs.isFav(n)
            b.actFav.setImageResource(if (fav) R.drawable.ic_star else R.drawable.ic_star_o)
        }
    }

    private fun toggleBars() {
        barsVisible = !barsVisible
        val v = if (barsVisible) View.VISIBLE else View.GONE
        b.topBar.visibility = v; b.bottomBar.visibility = v
    }

    private fun share() {
        val u = shareUri(cur()) ?: return
        Opener.shareUris(this, listOf(u), "image/*")
    }

    private fun toggleFav() = lifecycleScope.launch {
        val n = nodeOf(cur()) ?: return@launch
        val now = Favs.toggle(n)
        toast(if (now) R.string.added_fav else R.string.removed_fav)
        updateTitle()
    }

    private fun wallpaper() {
        confirm(getString(R.string.set_wallpaper), getString(R.string.set_wallpaper_q)) {
            val u = cur()
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) {
                    try {
                        val ins = if (fileOf(u) != null) fileOf(u)!!.inputStream() else contentResolver.openInputStream(Uri.parse(u))
                        ins?.use { WallpaperManager.getInstance(this@ViewerActivity).setStream(it) }
                        ins != null
                    } catch (e: Exception) { false }
                }
                toast(if (ok) R.string.wallpaper_set else R.string.err_generic)
            }
        }
    }

    private fun info() {
        val u = cur()
        lifecycleScope.launch {
            val text = withContext(Dispatchers.IO) {
                val sb = StringBuilder()
                val n = nodeOf(u)
                sb.append(getString(R.string.name)).append(": ").append(n?.name ?: "").append('\n')
                val f = fileOf(u)
                if (f != null) sb.append(getString(R.string.path)).append(": ").append(f.absolutePath).append('\n')
                sb.append(getString(R.string.size)).append(": ").append(Fmt.size(n?.size ?: 0)).append('\n')
                sb.append(getString(R.string.modified)).append(": ").append(Fmt.date(n?.modified ?: 0)).append('\n')
                try {
                    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    openStream(u)?.use { BitmapFactory.decodeStream(it, null, o) }
                    if (o.outWidth > 0) sb.append(getString(R.string.dimensions)).append(": ").append(o.outWidth).append(" × ").append(o.outHeight).append('\n')
                    openStream(u)?.use { ins ->
                        val ex = ExifInterface(ins)
                        val ll = ex.latLong
                        sb.append(getString(R.string.location)).append(": ")
                        if (ll != null) sb.append(String.format(java.util.Locale.US, "%.5f, %.5f", ll[0], ll[1])) else sb.append(getString(R.string.not_available))
                        ex.getAttribute(ExifInterface.TAG_MAKE)?.let { sb.append('\n').append(getString(R.string.camera)).append(": ").append(it).append(' ').append(ex.getAttribute(ExifInterface.TAG_MODEL) ?: "") }
                    }
                } catch (e: Exception) { }
                sb.toString()
            }
            MaterialAlertDialogBuilder(this@ViewerActivity).setTitle(R.string.details).setMessage(text).setPositiveButton(R.string.ok, null).show()
        }
    }

    private fun openStream(u: String) = fileOf(u)?.inputStream() ?: contentResolver.openInputStream(Uri.parse(u))

    private fun delete() {
        val u = cur()
        val f = fileOf(u)
        if (f != null) {
            MaterialAlertDialogBuilder(this).setTitle(R.string.delete).setMessage(getString(R.string.delete_confirm_one, f.name))
                .setNegativeButton(R.string.cancel, null)
                .setNeutralButton(R.string.delete_permanently) { _, _ ->
                    lifecycleScope.launch { val ok = withContext(Dispatchers.IO) { f.delete() }; if (ok) { Media.scan(this@ViewerActivity, listOf(f.absolutePath)); removeFromList(u) } else toast(R.string.err_generic) }
                }
                .setPositiveButton(R.string.move_to_trash) { _, _ ->
                    lifecycleScope.launch { val ok = withContext(Dispatchers.IO) { Trash.moveToTrash(this@ViewerActivity, Node.of(f)) }; if (ok) { Media.scan(this@ViewerActivity, listOf(f.absolutePath)); removeFromList(u) } else toast(R.string.err_generic) }
                }.show()
        } else {
            val uri = Uri.parse(u)
            confirm(getString(R.string.delete), getString(R.string.delete_confirm_one, nameOf(u))) {
                if (Build.VERSION.SDK_INT >= 30) {
                    pendingDeleteUri = u
                    deleteRequest.launch(IntentSenderRequest.Builder(MediaStore.createDeleteRequest(contentResolver, listOf(uri)).intentSender).build())
                } else {
                    try { contentResolver.delete(uri, null, null); removeFromList(u) } catch (e: Exception) { toast(R.string.err_generic) }
                }
            }
        }
    }

    private fun removeFromList(u: String) {
        val i = uris.indexOf(u)
        if (i < 0) return
        uris.removeAt(i)
        if (uris.isEmpty()) { finish(); return }
        b.pager.adapter?.notifyItemRemoved(i)
        updateTitle()
    }

    private inner class PagerAdapter : RecyclerView.Adapter<PagerAdapter.VH>() {
        inner class VH(val z: ZoomImageView) : RecyclerView.ViewHolder(z)
        override fun onCreateViewHolder(p: ViewGroup, t: Int): VH {
            val z = ZoomImageView(p.context)
            z.layoutParams = ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            z.onTap = { toggleBars() }
            return VH(z)
        }
        override fun getItemCount() = uris.size
        override fun onBindViewHolder(h: VH, i: Int) {
            h.z.load(Uri.parse(uris[i])) { size(2048); crossfade(true) }
        }
    }

    companion object {
        const val EXTRA_URIS = "uris"
        const val EXTRA_INDEX = "index"
    }
}
