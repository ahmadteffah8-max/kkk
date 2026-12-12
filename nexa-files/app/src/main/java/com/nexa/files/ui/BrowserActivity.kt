package com.nexa.files.ui

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.PopupMenu
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nexa.files.Prefs
import com.nexa.files.R
import com.nexa.files.archive.ArchiveException
import com.nexa.files.archive.ArchiveManager
import com.nexa.files.core.*
import com.nexa.files.data.Favs
import com.nexa.files.databinding.ActivityBrowserBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong

class BrowserActivity : AppCompatActivity() {
    private lateinit var b: ActivityBrowserBinding
    private lateinit var adapter: NodeAdapter
    private val stack = ArrayList<Node>()
    private val cur: Node get() = stack.last()

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { load() }
    private val treePicker = registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
        if (uri != null) {
            contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            val s = uri.toString()
            if (s !in Prefs.safTrees) Prefs.safTrees = Prefs.safTrees + s
            Fs.treeNode(this, uri)?.let { stack.clear(); stack.add(it); load() }
        }
    }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        b = ActivityBrowserBinding.inflate(layoutInflater)
        setContentView(b.root)
        val start: Node? = intent.getStringExtra(EXTRA_PATH)?.let { Node.of(File(it)) }
            ?: intent.getStringExtra(EXTRA_TREE)?.let { Fs.treeNode(this, Uri.parse(it)) }
        if (start == null) { finish(); return }
        stack.add(start)

        adapter = NodeAdapter(Prefs.defaultGrid, { n, p -> onItemClick(n, p) }, { _, p -> onItemLong(p) })
        applyLayout()
        b.btnBack.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        b.btnView.setOnClickListener { Prefs.defaultGrid = !Prefs.defaultGrid; applyLayout() }
        b.btnSort.setOnClickListener { sortDialog() }
        b.btnMore.setOnClickListener { topMenu(it) }
        b.btnSelectAll.setOnClickListener { adapter.selectAll(); updateSelectionUi() }
        b.fab.setOnClickListener { newFolder() }
        b.btnGate.setOnClickListener { Perms.explainAndRequest(this, permLauncher) }
        b.btnPickFolder.setOnClickListener { treePicker.launch(null) }
        b.actCopy.setOnClickListener { setClip(false) }
        b.actCut.setOnClickListener { setClip(true) }
        b.actShare.setOnClickListener { Opener.share(this, adapter.selectedNodes()); exitSelection() }
        b.actDelete.setOnClickListener { deleteSelected() }
        b.actMore.setOnClickListener { selectionMenu(it) }
        b.btnPaste.setOnClickListener { paste() }
        b.btnCancelPaste.setOnClickListener { ClipState.clear(); updatePasteBar() }

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    adapter.selecting -> exitSelection()
                    stack.size > 1 -> { stack.removeAt(stack.size - 1); load() }
                    else -> finish()
                }
            }
        })
    }

    override fun onResume() { super.onResume(); load(); updatePasteBar() }

    private fun applyLayout() {
        adapter.grid = Prefs.defaultGrid
        b.btnView.setImageResource(if (adapter.grid) R.drawable.ic_list else R.drawable.ic_grid)
        val cols = (resources.displayMetrics.widthPixels / resources.displayMetrics.density / 112f).toInt().coerceAtLeast(3)
        b.list.layoutManager = if (adapter.grid) GridLayoutManager(this, cols) else LinearLayoutManager(this)
        b.list.adapter = adapter
    }

    private fun needsGate(): Boolean {
        val f = cur.file ?: return false
        val p = f.absolutePath
        val shared = p.startsWith(Fs.internalRoot().absolutePath) || p.startsWith("/storage/")
        val own = p.contains("/Android/data/$packageName") || p.startsWith(filesDir.absolutePath)
        return shared && !own && !Perm.hasFullAccess(this)
    }

    private fun load() {
        if (isFinishing) return
        b.title.text = cur.name
        b.path.text = if (cur.file != null) cur.file!!.absolutePath else stack.joinToString(" / ") { it.name }
        b.pathScroll.post { b.pathScroll.fullScroll(View.FOCUS_RIGHT) }
        if (needsGate()) { b.gate.show(true); b.progress.show(false); return }
        b.gate.show(false)
        b.progress.show(adapter.items.isEmpty())
        val dir = cur
        lifecycleScope.launch {
            val (list, fav) = withContext(Dispatchers.IO) {
                Fs.sort(Fs.list(this@BrowserActivity, dir, Prefs.showHidden), Prefs.sortKey, Prefs.sortAsc) to Favs.keys()
            }
            if (dir !== cur) return@launch
            adapter.favKeys = fav
            adapter.submit(list)
            b.progress.show(false)
            b.empty.show(list.isEmpty())
            b.list.scrollToPosition(0)
            updateSelectionUi()
        }
    }

    // ------------------------------------------------------------ interaction
    private fun onItemClick(n: Node, pos: Int) {
        if (adapter.selecting) { adapter.toggle(pos); updateSelectionUi(); return }
        if (n.isDir) { stack.add(n); load() } else Opener.open(this, n, adapter.items.filter { !it.isDir })
    }

    private fun onItemLong(pos: Int) {
        adapter.selecting = true
        if (adapter.items[pos].key !in adapter.selected) adapter.toggle(pos)
        updateSelectionUi()
    }

    private fun exitSelection() { adapter.selecting = false; adapter.clearSelection(); updateSelectionUi() }

    private fun updateSelectionUi() {
        val n = adapter.selected.size
        if (n == 0 && adapter.selecting) adapter.selecting = false
        b.actionBar.show(n > 0)
        b.btnSelectAll.show(adapter.selecting)
        b.fab.show(!adapter.selecting && cur.canWrite())
        b.title.text = if (n > 0) getString(R.string.selected_fmt, n) else cur.name
    }

    private fun Node.canWrite() = file?.canWrite() ?: doc?.canWrite() ?: false

    private fun updatePasteBar() {
        b.pasteBar.show(ClipState.has())
        if (ClipState.has()) b.pasteInfo.text = getString(if (ClipState.cut) R.string.paste_move_fmt else R.string.paste_copy_fmt, ClipState.nodes.size)
    }

    private fun setClip(cut: Boolean) {
        ClipState.set(adapter.selectedNodes(), cut)
        exitSelection(); updatePasteBar()
        toast(if (cut) R.string.cut_done else R.string.copy_done)
    }

    private fun scanNodes(nodes: List<Node>) {
        val paths = ArrayList<String>()
        nodes.forEach { n -> n.file?.let { f -> if (f.isDirectory) f.walkTopDown().filter { it.isFile }.forEach { paths.add(it.absolutePath) } else paths.add(f.absolutePath) } }
        Media.scan(this, paths)
    }

    private fun paste() {
        val items = ClipState.nodes
        val cut = ClipState.cut
        val dest = cur
        val cancel = AtomicBoolean(false)
        val pd = Progress(this, getString(if (cut) R.string.moving else R.string.copying)) { cancel.set(true) }
        lifecycleScope.launch {
            var failed = 0
            val results = ArrayList<Node>()
            withContext(Dispatchers.IO) {
                val total = items.sumOf { Fs.sizeOf(it) }
                val done = AtomicLong(0)
                val last = AtomicLong(0)
                val prog: (Long) -> Unit = { d ->
                    val v = done.addAndGet(d)
                    val now = System.currentTimeMillis()
                    if (now - last.get() > 120) { last.set(now); runOnUiThread { pd.update(v, total, "${Fmt.size(v)} / ${Fmt.size(total)}") } }
                }
                for (n in items) {
                    if (cancel.get()) break
                    try {
                        if (cut) { if (Fs.move(this@BrowserActivity, n, dest, prog) { cancel.get() }) results.add(dest) else failed++ }
                        else { val r = Fs.copy(this@BrowserActivity, n, dest, prog) { cancel.get() }; if (r != null) results.add(r) else failed++ }
                    } catch (e: OpCancelled) { break } catch (e: Exception) { failed++ }
                }
            }
            pd.dismiss()
            if (cut) { scanNodes(items); ClipState.clear() }
            scanNodes(results)
            updatePasteBar(); load()
            toast(if (failed == 0) getString(R.string.done) else getString(R.string.failed_fmt, failed))
        }
    }

    private fun deleteSelected() {
        val nodes = adapter.selectedNodes()
        if (nodes.isEmpty()) return
        val msg = if (nodes.size == 1) getString(R.string.delete_confirm_one, nodes[0].name) else getString(R.string.delete_confirm_many, nodes.size)
        val allFiles = nodes.all { it.file != null }
        val b2 = MaterialAlertDialogBuilder(this).setTitle(R.string.delete).setMessage(msg).setNegativeButton(R.string.cancel, null)
        if (allFiles) {
            b2.setPositiveButton(R.string.move_to_trash) { _, _ -> runDelete(nodes, false) }
            b2.setNeutralButton(R.string.delete_permanently) { _, _ -> runDelete(nodes, true) }
        } else b2.setPositiveButton(R.string.delete_permanently) { _, _ -> runDelete(nodes, true) }
        b2.show()
    }

    private fun runDelete(nodes: List<Node>, permanent: Boolean) {
        b.progress.show(true)
        lifecycleScope.launch {
            var failed = 0
            withContext(Dispatchers.IO) {
                for (n in nodes) {
                    val ok = try { if (permanent || n.file == null) Fs.deletePermanent(n) else Trash.moveToTrash(this@BrowserActivity, n) } catch (e: Exception) { false }
                    if (!ok) failed++
                }
            }
            Media.scan(this@BrowserActivity, nodes.mapNotNull { it.file?.absolutePath })
            exitSelection(); load()
            toast(if (failed == 0) getString(R.string.done) else getString(R.string.failed_fmt, failed))
        }
    }

    private fun newFolder() {
        inputDialog(getString(R.string.new_folder), "", getString(R.string.folder_name)) { name ->
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { Fs.mkdir(cur, name) }
                if (r == null) toast(R.string.err_create_folder) else load()
            }
        }
    }

    private fun rename(n: Node) {
        inputDialog(getString(R.string.rename), n.name) { name ->
            lifecycleScope.launch {
                val ok = withContext(Dispatchers.IO) { Fs.rename(n, name) }
                if (!ok) toast(R.string.err_rename) else { Media.scan(this@BrowserActivity, listOfNotNull(n.file?.absolutePath, n.file?.parentFile?.let { File(it, name).absolutePath })); exitSelection(); load() }
            }
        }
    }

    // ------------------------------------------------------------------ menus
    private fun topMenu(anchor: View) {
        val m = PopupMenu(this, anchor)
        m.menu.add(0, 1, 0, R.string.select)
        m.menu.add(0, 2, 1, R.string.select_all)
        m.menu.add(0, 3, 2, R.string.new_folder)
        m.menu.add(0, 4, 3, if (Prefs.showHidden) R.string.hide_hidden else R.string.show_hidden)
        m.menu.add(0, 5, 4, R.string.search)
        m.menu.add(0, 6, 5, R.string.folder_details)
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> { adapter.selecting = true; updateSelectionUi(); toast(R.string.tap_to_select) }
                2 -> { adapter.selecting = true; adapter.selectAll(); updateSelectionUi() }
                3 -> newFolder()
                4 -> { Prefs.showHidden = !Prefs.showHidden; load() }
                5 -> startActivity(Intent(this, SearchActivity::class.java))
                6 -> details(cur)
            }
            true
        }
        m.show()
    }

    private fun selectionMenu(anchor: View) {
        val sel = adapter.selectedNodes()
        if (sel.isEmpty()) return
        val m = PopupMenu(this, anchor)
        if (sel.size == 1) { m.menu.add(0, 1, 0, R.string.rename); m.menu.add(0, 2, 1, R.string.details); m.menu.add(0, 3, 2, R.string.favorite) }
        if (sel.all { it.file != null }) { m.menu.add(0, 4, 3, R.string.compress_zip); m.menu.add(0, 6, 5, R.string.protect_vault) }
        if (sel.size == 1 && sel[0].kind == FileKind.ARCHIVE && sel[0].file != null) m.menu.add(0, 5, 4, R.string.extract)
        m.setOnMenuItemClickListener {
            when (it.itemId) {
                1 -> rename(sel[0])
                2 -> details(sel[0])
                3 -> lifecycleScope.launch { val now = Favs.toggle(sel[0]); toast(if (now) R.string.added_fav else R.string.removed_fav); exitSelection(); load() }
                4 -> compress(sel)
                5 -> { startActivity(Intent(this, ArchiveActivity::class.java).putExtra(ArchiveActivity.EXTRA_PATH, sel[0].file!!.absolutePath)); exitSelection() }
                6 -> { startActivity(Intent(this, VaultActivity::class.java).putStringArrayListExtra(VaultActivity.EXTRA_PATHS, ArrayList(sel.map { n -> n.file!!.absolutePath }))); exitSelection() }
            }
            true
        }
        m.show()
    }

    private fun sortDialog() {
        val keys = listOf("name", "size", "date", "type")
        val labels = arrayOf(getString(R.string.sort_name), getString(R.string.sort_size), getString(R.string.sort_date), getString(R.string.sort_type))
        MaterialAlertDialogBuilder(this).setTitle(R.string.sort_by)
            .setSingleChoiceItems(labels, keys.indexOf(Prefs.sortKey)) { d, i ->
                if (keys[i] == Prefs.sortKey) Prefs.sortAsc = !Prefs.sortAsc else { Prefs.sortKey = keys[i]; Prefs.sortAsc = keys[i] == "name" || keys[i] == "type" }
                d.dismiss(); load()
                toast(if (Prefs.sortAsc) R.string.ascending else R.string.descending)
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun details(n: Node) {
        val sb = StringBuilder()
        sb.append(getString(R.string.name)).append(": ").append(n.name).append('\n')
        sb.append(getString(R.string.path)).append(": ").append(n.displayPath).append('\n')
        sb.append(getString(R.string.type)).append(": ").append(if (n.isDir) getString(R.string.folder) else n.mime).append('\n')
        sb.append(getString(R.string.modified)).append(": ").append(Fmt.date(n.modified)).append('\n')
        val base = sb.toString()
        val dlg = MaterialAlertDialogBuilder(this).setTitle(R.string.details).setMessage(base + getString(R.string.size) + ": …").setPositiveButton(R.string.ok, null).show()
        lifecycleScope.launch {
            val (size, cnt) = withContext(Dispatchers.IO) { Fs.sizeOf(n) to Fs.countChildren(this@BrowserActivity, n) }
            val extra = getString(R.string.size) + ": " + Fmt.size(size) + (if (n.isDir) "\n" + getString(R.string.items) + ": " + cnt else "") +
                (n.file?.let { "\n" + getString(R.string.permissions) + ": " + (if (it.canRead()) "r" else "-") + (if (it.canWrite()) "w" else "-") + (if (it.isHidden) " (hidden)" else "") } ?: "")
            dlg.setMessage(base + extra)
        }
    }

    // ----------------------------------------------------------------- zip
    private fun compress(sel: List<Node>) {
        val files = sel.mapNotNull { it.file }
        val defName = (if (files.size == 1) files[0].nameWithoutExtension else cur.name.ifEmpty { "Archive" }) + ".zip"
        inputDialog(getString(R.string.archive_name), defName) { raw ->
            var name = raw.trim().replace("/", "_")
            if (name.isEmpty()) return@inputDialog
            if (!name.lowercase().endsWith(".zip")) name += ".zip"
            MaterialAlertDialogBuilder(this).setTitle(R.string.zip_password_q).setMessage(R.string.zip_password_msg)
                .setNegativeButton(R.string.no_password) { _, _ -> runZip(files, name, null) }
                .setPositiveButton(R.string.set_password) { _, _ ->
                    inputDialog(getString(R.string.password), "", null, true) { pw -> if (pw.length < 4) toast(R.string.pw_too_short) else runZip(files, name, pw.toCharArray()) }
                }.show()
        }
    }

    private fun runZip(files: List<File>, name: String, pw: CharArray?) {
        val dir = cur.file ?: return
        val out = File(dir, name)
        if (out.exists()) { toast(R.string.err_exists); return }
        val cancel = AtomicBoolean(false)
        val pd = Progress(this, getString(R.string.compressing)) { cancel.set(true) }
        lifecycleScope.launch {
            val err = withContext(Dispatchers.IO) {
                try {
                    ArchiveManager.createZip(files, out, pw, { d, t -> runOnUiThread { pd.update(d, t) } }, { cancel.get() })
                    null
                } catch (e: ArchiveException) { e } catch (e: Exception) { ArchiveException(ArchiveException.Kind.IO, e.message) }
            }
            pd.dismiss()
            if (err == null) { Media.scan(this@BrowserActivity, listOf(out.absolutePath)); toast(R.string.done) }
            else if (err.kind != ArchiveException.Kind.CANCELLED) MaterialAlertDialogBuilder(this@BrowserActivity).setTitle(R.string.error).setMessage(ArchiveUi.message(this@BrowserActivity, err)).setPositiveButton(R.string.ok, null).show()
            exitSelection(); load()
        }
    }

    companion object {
        const val EXTRA_PATH = "path"
        const val EXTRA_TREE = "tree"
    }
}
