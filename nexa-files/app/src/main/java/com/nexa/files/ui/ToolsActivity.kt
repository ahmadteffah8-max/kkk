package com.nexa.files.ui

import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nexa.files.R
import com.nexa.files.core.*
import com.nexa.files.databinding.ActivityToolsBinding
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Storage Analyzer, Large Files, Duplicate Files, APK Manager, Empty Folders. Nothing is ever deleted automatically. */
class ToolsActivity : AppCompatActivity() {
    private lateinit var b: ActivityToolsBinding
    private val menuAdapter = RowAdapter()
    private val adapter = CheckAdapter()
    private var job: Job? = null
    private var tool = -1

    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    class CheckRow(val file: File?, val title: String, val sub: String, val header: Boolean = false, val icon: Int = R.drawable.ic_file) { var checked = false }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        b = ActivityToolsBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.btnBack.setOnClickListener { onBackPressedDispatcher.onBackPressed() }
        b.menu.layoutManager = LinearLayoutManager(this)
        b.menu.adapter = menuAdapter
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter
        b.btnDeleteSelected.setOnClickListener { deleteChecked() }
        menuAdapter.rows = listOf(
            Row(R.drawable.ic_storage, getString(R.string.tool_analyzer)) { run(TOOL_ANALYZER) },
            Row(R.drawable.ic_file, getString(R.string.tool_large)) { run(TOOL_LARGE) },
            Row(R.drawable.ic_copy, getString(R.string.tool_duplicates)) { run(TOOL_DUPES) },
            Row(R.drawable.ic_apk, getString(R.string.tool_apk)) { run(TOOL_APK) },
            Row(R.drawable.ic_folder, getString(R.string.tool_empty)) { run(TOOL_EMPTY) },
            Row(R.drawable.ic_trash, getString(R.string.recently_deleted)) { startActivity(Intent(this, TrashActivity::class.java)) },
            Row(R.drawable.ic_lock, getString(R.string.vault_title)) { startActivity(Intent(this, VaultActivity::class.java)) }
        )
        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                if (b.resultPane.visibility == View.VISIBLE) { job?.cancel(); showMenu() } else finish()
            }
        })
        val t = intent.getIntExtra(EXTRA_TOOL, -1)
        if (t >= 0) run(t)
    }

    private fun showMenu() { b.resultPane.show(false); b.menu.show(true); b.title.setText(R.string.tools) }

    private fun run(t: Int) {
        if (!Perm.hasFullAccess(this)) {
            MaterialAlertDialogBuilder(this).setTitle(R.string.perm_title).setMessage(R.string.tools_need_all_files)
                .setNegativeButton(R.string.not_now, null)
                .setPositiveButton(R.string.grant_all_files) { _, _ -> Perms.explainAndRequest(this, permLauncher) }.show()
            return
        }
        tool = t
        b.menu.show(false); b.resultPane.show(true)
        b.title.setText(when (t) { TOOL_ANALYZER -> R.string.tool_analyzer; TOOL_LARGE -> R.string.tool_large; TOOL_DUPES -> R.string.tool_duplicates; TOOL_APK -> R.string.tool_apk; else -> R.string.tool_empty })
        b.progress.show(true); b.empty.show(false); b.btnDeleteSelected.show(false)
        b.summary.setText(R.string.scanning)
        adapter.rows = emptyList()
        job?.cancel()
        val root = Fs.internalRoot()
        job = lifecycleScope.launch {
            val rows: List<CheckRow> = withContext(Dispatchers.IO) {
                val cancelled = { !isActive }
                when (t) {
                    TOOL_ANALYZER -> {
                        val st = Scanner.storage()
                        val m = Scanner.categorySizes(root, cancelled)
                        val sum = m.values.sum().coerceAtLeast(1)
                        listOf(CheckRow(null, getString(R.string.storage_used_fmt, Fmt.size(st.used), Fmt.size(st.total)), getString(R.string.free_fmt, Fmt.size(st.free)), true)) +
                            m.entries.sortedByDescending { it.value }.map { (k, v) ->
                                CheckRow(null, categoryName(k), Fmt.size(v) + "  •  " + (v * 100 / sum) + "%", false, k.iconRes)
                            }
                    }
                    TOOL_LARGE -> Scanner.largeFiles(root, 100, cancelled).map { CheckRow(it, it.name, Fmt.size(it.length()) + "  •  " + it.parent, false, FileKind.of(it.name, false).iconRes) }
                    TOOL_DUPES -> {
                        val out = ArrayList<CheckRow>()
                        Scanner.duplicates(root, cancelled).forEachIndexed { i, g ->
                            out.add(CheckRow(null, getString(R.string.dup_group_fmt, i + 1, g.size), getString(R.string.dup_wasted_fmt, Fmt.size(g[0].length() * (g.size - 1))), true))
                            g.forEach { f -> out.add(CheckRow(f, f.name, Fmt.date(f.lastModified()) + "  •  " + f.parent, false, FileKind.of(f.name, false).iconRes)) }
                        }
                        out
                    }
                    TOOL_APK -> {
                        val out = ArrayList<CheckRow>()
                        Scanner.walk(root, true, cancelled) { f ->
                            if (f.isFile && FileKind.ext(f.name) in FileKind.APKS) {
                                var label = f.name
                                var extra = ""
                                try {
                                    @Suppress("DEPRECATION")
                                    val pi = packageManager.getPackageArchiveInfo(f.absolutePath, 0)
                                    if (pi != null) {
                                        pi.applicationInfo?.let { ai -> ai.sourceDir = f.absolutePath; ai.publicSourceDir = f.absolutePath; label = ai.loadLabel(packageManager).toString() }
                                        extra = "  •  v" + (pi.versionName ?: "") + "  •  " + pi.packageName
                                    }
                                } catch (e: Exception) { }
                                out.add(CheckRow(f, label, Fmt.size(f.length()) + extra + "\n" + f.parent, false, R.drawable.ic_apk))
                            }
                        }
                        out.sortedByDescending { it.file?.lastModified() ?: 0L }
                    }
                    else -> Scanner.emptyFolders(root, cancelled).map { CheckRow(it, it.name, it.parent ?: "", false, R.drawable.ic_folder) }
                }
            }
            adapter.rows = rows
            b.progress.show(false)
            val items = rows.count { !it.header && it.file != null }
            b.empty.setText(R.string.nothing_found); b.empty.show(rows.isEmpty())
            b.summary.text = if (t == TOOL_ANALYZER) getString(R.string.analyzer_hint) else getString(R.string.tool_hint_fmt, items)
            b.btnDeleteSelected.show(t != TOOL_ANALYZER && items > 0)
        }
    }

    private fun categoryName(k: FileKind) = getString(when (k) {
        FileKind.IMAGE -> R.string.photos; FileKind.VIDEO -> R.string.videos; FileKind.AUDIO -> R.string.audio
        FileKind.DOC -> R.string.documents; FileKind.APK -> R.string.apks; FileKind.ARCHIVE -> R.string.archives; else -> R.string.other_files
    })

    private fun deleteChecked() {
        val sel = adapter.rows.filter { it.checked && it.file != null }.mapNotNull { it.file }
        if (sel.isEmpty()) { toast(R.string.nothing_selected); return }
        val total = sel.sumOf { if (it.isFile) it.length() else 0L }
        val b2 = MaterialAlertDialogBuilder(this).setTitle(R.string.delete).setMessage(getString(R.string.delete_confirm_many_size, sel.size, Fmt.size(total)))
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.delete_permanently) { _, _ -> doDelete(sel, true) }
        if (tool != TOOL_EMPTY) b2.setPositiveButton(R.string.move_to_trash) { _, _ -> doDelete(sel, false) } else b2.setPositiveButton(R.string.delete) { _, _ -> doDelete(sel, true) }
        b2.show()
    }

    private fun doDelete(files: List<File>, permanent: Boolean) {
        b.progress.show(true)
        lifecycleScope.launch {
            var failed = 0
            withContext(Dispatchers.IO) {
                for (f in files) {
                    val ok = try { if (permanent) f.deleteRecursively() else Trash.moveToTrash(this@ToolsActivity, Node.of(f)) } catch (e: Exception) { false }
                    if (!ok) failed++
                }
            }
            Media.scan(this@ToolsActivity, files.map { it.absolutePath })
            toast(if (failed == 0) getString(R.string.done) else getString(R.string.failed_fmt, failed))
            run(tool)
        }
    }

    private inner class CheckAdapter : RecyclerView.Adapter<CheckAdapter.VH>() {
        var rows: List<CheckRow> = emptyList()
            set(v) { field = v; notifyDataSetChanged() }
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cb: CheckBox = v.findViewById(R.id.cb); val icon: ImageView = v.findViewById(R.id.icon)
            val name: TextView = v.findViewById(R.id.name); val sub: TextView = v.findViewById(R.id.sub)
        }
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(LayoutInflater.from(p.context).inflate(R.layout.item_check_row, p, false))
        override fun getItemCount() = rows.size
        override fun onBindViewHolder(h: VH, i: Int) {
            val r = rows[i]
            h.name.text = r.title; h.sub.text = r.sub
            h.sub.isSingleLine = false; h.sub.maxLines = 2
            val checkable = r.file != null
            h.cb.visibility = if (checkable) View.VISIBLE else View.INVISIBLE
            h.cb.isChecked = r.checked
            h.icon.setImageResource(r.icon); h.icon.show(!r.header)
            h.name.setTypeface(null, if (r.header) android.graphics.Typeface.BOLD else android.graphics.Typeface.NORMAL)
            h.itemView.setOnClickListener {
                if (checkable) { r.checked = !r.checked; notifyItemChanged(h.bindingAdapterPosition) }
            }
            h.itemView.setOnLongClickListener {
                r.file?.takeIf { it.isFile }?.let { Opener.open(this@ToolsActivity, Node.of(it)) }; true
            }
        }
    }

    companion object {
        const val EXTRA_TOOL = "tool"
        const val TOOL_ANALYZER = 0
        const val TOOL_LARGE = 1
        const val TOOL_DUPES = 2
        const val TOOL_APK = 3
        const val TOOL_EMPTY = 4
    }
}
