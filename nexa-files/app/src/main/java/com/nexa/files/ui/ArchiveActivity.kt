package com.nexa.files.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.TextView
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nexa.files.R
import com.nexa.files.archive.*
import com.nexa.files.core.*
import com.nexa.files.databinding.ActivitySimpleListBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

/** Browse the content of ZIP / RAR / 7Z / TAR / GZ archives and extract everything or a selection. */
class ArchiveActivity : AppCompatActivity() {
    private lateinit var b: ActivitySimpleListBinding
    private lateinit var file: File
    private var password: CharArray? = null
    private var entries: List<ArchEntry> = emptyList()
    private val selected = HashSet<String>()
    private lateinit var adapter: EntryAdapter

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        b = ActivitySimpleListBinding.inflate(layoutInflater)
        setContentView(b.root)
        file = File(intent.getStringExtra(EXTRA_PATH) ?: run { finish(); return })
        b.title.text = file.name
        b.btnBack.setOnClickListener { finish() }
        b.btnTopAction.setText(R.string.select_all); b.btnTopAction.show(true)
        b.btnTopAction.setOnClickListener {
            if (selected.size == entries.size) selected.clear() else { selected.clear(); selected.addAll(entries.map { it.path }) }
            adapter.notifyDataSetChanged(); updateButtons()
        }
        adapter = EntryAdapter()
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter
        b.bottomActions.show(true)
        b.btnAction1.setText(R.string.extract_selected)
        b.btnAction2.setText(R.string.extract_all)
        b.btnAction1.setOnClickListener { chooseDest(selected.toSet()) }
        b.btnAction2.setOnClickListener { chooseDest(null) }
        updateButtons()
        loadList()
    }

    private fun updateButtons() { b.btnAction1.isEnabled = selected.isNotEmpty() }

    private fun loadList() {
        b.progress.show(true)
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) { try { Result.success(ArchiveManager.list(file, password)) } catch (e: ArchiveException) { Result.failure(e) } }
            b.progress.show(false)
            r.onSuccess {
                entries = it.sortedBy { e -> e.path.lowercase() }
                adapter.notifyDataSetChanged()
                b.summary.show(true)
                b.summary.text = getString(R.string.archive_summary, ArchiveManager.format(file.name).name, entries.count { e -> !e.isDir }, Fmt.size(entries.filter { e -> e.size > 0 }.sumOf { e -> e.size }))
                b.empty.setText(R.string.archive_empty); b.empty.show(entries.isEmpty())
            }.onFailure { e ->
                val ae = e as ArchiveException
                if (ae.kind == ArchiveException.Kind.PASSWORD_REQUIRED || ae.kind == ArchiveException.Kind.WRONG_PASSWORD) askPassword(ae) else showError(ae, true)
            }
        }
    }

    private fun askPassword(e: ArchiveException) {
        inputDialog(getString(R.string.arch_enter_password) + if (e.kind == ArchiveException.Kind.WRONG_PASSWORD) "\n" + getString(R.string.arch_wrong_password) else "", "", null, true) { pw ->
            password = pw.toCharArray(); loadList()
        }
    }

    private fun showError(e: ArchiveException, finishAfter: Boolean) {
        MaterialAlertDialogBuilder(this).setTitle(R.string.error).setMessage(ArchiveUi.message(this, e)).setCancelable(!finishAfter)
            .setPositiveButton(R.string.ok) { _, _ -> if (finishAfter) finish() }.show()
    }

    private fun chooseDest(sel: Set<String>?) {
        val default = File(file.parentFile, file.nameWithoutExtension.removeSuffix(".tar"))
        MaterialAlertDialogBuilder(this).setTitle(R.string.extract_to)
            .setItems(arrayOf(getString(R.string.extract_here_folder, default.name), getString(R.string.extract_choose_folder))) { _, i ->
                if (i == 0) extract(default, sel) else {
                    if (!Perm.hasFullAccess(this)) { toast(R.string.gate_text); return@setItems }
                    FolderPicker.show(this, file.parentFile ?: Fs.internalRoot()) { extract(it, sel) }
                }
            }.setNegativeButton(R.string.cancel, null).show()
    }

    private fun extract(dest: File, sel: Set<String>?) {
        val cancel = AtomicBoolean(false)
        val pd = Progress(this, getString(R.string.extracting)) { cancel.set(true) }
        lifecycleScope.launch {
            val r = withContext(Dispatchers.IO) {
                try { Result.success(ArchiveManager.extract(file, dest, sel, password, { d, t -> runOnUiThread { pd.update(d, t, "${Fmt.size(d)} / ${Fmt.size(t)}") } }, { cancel.get() })) }
                catch (e: ArchiveException) { Result.failure(e) }
                catch (e: Exception) { Result.failure(ArchiveException(ArchiveException.Kind.IO, e.message)) }
            }
            pd.dismiss()
            Media.scan(this@ArchiveActivity, dest.walkTopDown().filter { it.isFile }.map { it.absolutePath }.toList())
            r.onSuccess { MaterialAlertDialogBuilder(this@ArchiveActivity).setTitle(R.string.done).setMessage(getString(R.string.extracted_fmt, it, dest.absolutePath)).setPositiveButton(R.string.ok, null).show() }
                .onFailure { e -> val ae = e as ArchiveException; if (ae.kind != ArchiveException.Kind.CANCELLED) showError(ae, false) }
        }
    }

    private inner class EntryAdapter : RecyclerView.Adapter<EntryAdapter.VH>() {
        inner class VH(v: View) : RecyclerView.ViewHolder(v) {
            val cb: CheckBox = v.findViewById(R.id.cb); val icon: ImageView = v.findViewById(R.id.icon)
            val name: TextView = v.findViewById(R.id.name); val sub: TextView = v.findViewById(R.id.sub)
        }
        override fun onCreateViewHolder(p: ViewGroup, t: Int) = VH(LayoutInflater.from(p.context).inflate(R.layout.item_check_row, p, false))
        override fun getItemCount() = entries.size
        override fun onBindViewHolder(h: VH, i: Int) {
            val e = entries[i]
            h.name.text = e.path
            h.sub.text = if (e.isDir) getString(R.string.folder) else (if (e.size >= 0) Fmt.size(e.size) else "") + (if (e.modified > 0) "  •  " + Fmt.date(e.modified) else "")
            h.icon.setImageResource(FileKind.of(e.path, e.isDir).iconRes)
            h.cb.isChecked = e.path in selected
            h.itemView.setOnClickListener {
                if (!selected.add(e.path)) selected.remove(e.path)
                notifyItemChanged(h.bindingAdapterPosition); updateButtons()
            }
        }
    }

    companion object { const val EXTRA_PATH = "path" }
}
