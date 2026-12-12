package com.nexa.files.core

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.widget.Toast
import androidx.core.content.FileProvider
import com.nexa.files.App
import com.nexa.files.R
import com.nexa.files.data.RecentEntity
import com.nexa.files.ui.ArchiveActivity
import com.nexa.files.ui.VideoActivity
import com.nexa.files.ui.ViewerActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.io.File

object Opener {
    fun uriFor(c: Context, n: Node): Uri? =
        n.doc?.uri ?: n.file?.let { uriForFile(c, it) }

    fun uriForFile(c: Context, f: File): Uri? = try {
        FileProvider.getUriForFile(c, c.packageName + ".fileprovider", f)
    } catch (e: Exception) { null }

    fun record(n: Node) {
        CoroutineScope(Dispatchers.IO).launch {
            App.instance.db.recents().put(
                RecentEntity(n.key, n.name, n.isDir, n.file?.absolutePath, n.doc?.uri?.toString(), n.mime, System.currentTimeMillis())
            )
        }
    }

    /** Open a node with the best handler: internal viewer/player/archive manager or an external app. */
    fun open(c: Context, n: Node, siblings: List<Node> = emptyList()) {
        record(n)
        when (n.kind) {
            FileKind.IMAGE -> {
                val imgs = (siblings.ifEmpty { listOf(n) }).filter { it.kind == FileKind.IMAGE }
                val list = imgs.mapNotNull { x -> x.file?.let { Uri.fromFile(it).toString() } ?: x.doc?.uri?.toString() }
                val idx = imgs.indexOfFirst { it.key == n.key }.coerceAtLeast(0)
                c.startActivity(Intent(c, ViewerActivity::class.java).putStringArrayListExtra(ViewerActivity.EXTRA_URIS, ArrayList(list)).putExtra(ViewerActivity.EXTRA_INDEX, idx))
            }
            FileKind.VIDEO, FileKind.AUDIO -> {
                val u = n.file?.let { Uri.fromFile(it) } ?: n.doc?.uri
                if (u != null) c.startActivity(Intent(c, VideoActivity::class.java).putExtra(VideoActivity.EXTRA_URI, u.toString()).putExtra(VideoActivity.EXTRA_TITLE, n.name))
            }
            FileKind.ARCHIVE -> {
                if (n.file != null) c.startActivity(Intent(c, ArchiveActivity::class.java).putExtra(ArchiveActivity.EXTRA_PATH, n.file.absolutePath))
                else external(c, n)
            }
            FileKind.APK -> installApk(c, n)
            else -> external(c, n)
        }
    }

    fun openMedia(c: Context, m: MediaItem) {
        val f = m.path?.let { File(it) }
        if (f != null && f.exists()) open(c, Node.of(f)) else {
            // no direct path (scoped storage): hand the MediaStore uri to the proper handler
            val kind = FileKind.of(m.name, false)
            when (kind) {
                FileKind.IMAGE -> c.startActivity(Intent(c, ViewerActivity::class.java).putStringArrayListExtra(ViewerActivity.EXTRA_URIS, arrayListOf(m.uri.toString())).putExtra(ViewerActivity.EXTRA_INDEX, 0))
                FileKind.VIDEO, FileKind.AUDIO -> c.startActivity(Intent(c, VideoActivity::class.java).putExtra(VideoActivity.EXTRA_URI, m.uri.toString()).putExtra(VideoActivity.EXTRA_TITLE, m.name))
                else -> viewUri(c, m.uri, m.mime ?: FileKind.mimeOf(m.name))
            }
        }
    }

    fun external(c: Context, n: Node) {
        val u = uriFor(c, n)
        if (u == null) { Toast.makeText(c, R.string.err_cannot_open, Toast.LENGTH_SHORT).show(); return }
        viewUri(c, u, n.mime)
    }

    fun viewUri(c: Context, u: Uri, mime: String) {
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(u, mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        if (c !is Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        try { c.startActivity(i) } catch (e: ActivityNotFoundException) {
            Toast.makeText(c, R.string.err_no_app, Toast.LENGTH_SHORT).show()
        }
    }

    fun installApk(c: Context, n: Node) {
        val u = uriFor(c, n) ?: return
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(u, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        try { c.startActivity(i) } catch (e: Exception) { Toast.makeText(c, R.string.err_no_app, Toast.LENGTH_SHORT).show() }
    }

    fun share(c: Context, nodes: List<Node>) {
        val uris = ArrayList<Uri>(nodes.filter { !it.isDir }.mapNotNull { uriFor(c, it) })
        if (uris.isEmpty()) { Toast.makeText(c, R.string.err_share_none, Toast.LENGTH_SHORT).show(); return }
        shareUris(c, uris, if (nodes.size == 1) nodes[0].mime else "*/*")
    }

    fun shareUris(c: Context, uris: List<Uri>, mime: String) {
        val i = if (uris.size == 1) Intent(Intent.ACTION_SEND).putExtra(Intent.EXTRA_STREAM, uris[0])
        else Intent(Intent.ACTION_SEND_MULTIPLE).putParcelableArrayListExtra(Intent.EXTRA_STREAM, ArrayList(uris))
        i.type = if (uris.size == 1) mime else "*/*"
        i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        c.startActivity(Intent.createChooser(i, c.getString(R.string.share)))
    }
}
