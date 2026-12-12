package com.nexa.files.ui

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nexa.files.App
import com.nexa.files.R
import com.nexa.files.core.*
import com.nexa.files.data.TrashEntity
import com.nexa.files.databinding.ActivitySimpleListBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Recently deleted: nothing here is removed automatically; the user restores or empties it explicitly. */
class TrashActivity : AppCompatActivity() {
    private lateinit var b: ActivitySimpleListBinding
    private lateinit var adapter: NodeAdapter
    private var entries: List<TrashEntity> = emptyList()

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        b = ActivitySimpleListBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.title.setText(R.string.recently_deleted)
        b.btnBack.setOnClickListener { finish() }
        b.btnTopAction.setText(R.string.empty_trash); b.btnTopAction.show(true)
        b.btnTopAction.setOnClickListener {
            if (entries.isNotEmpty()) confirm(getString(R.string.empty_trash), getString(R.string.empty_trash_q)) {
                lifecycleScope.launch { withContext(Dispatchers.IO) { entries.forEach { Trash.deleteForever(it) } }; load() }
            }
        }
        adapter = NodeAdapter(false, { _, p -> ask(entries[p]) }, { _, p -> ask(entries[p]) },
            { n -> entries.firstOrNull { it.trashPath == n.key }?.let { e -> e.originalPath + "\n" + Fmt.size(e.size) + "  •  " + Fmt.date(e.deletedAt) } ?: "" })
        b.list.layoutManager = LinearLayoutManager(this)
        b.list.adapter = adapter
        load()
    }

    private fun ask(e: TrashEntity) {
        MaterialAlertDialogBuilder(this).setTitle(e.name).setMessage(e.originalPath)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.delete_permanently) { _, _ -> confirm(getString(R.string.delete_permanently), getString(R.string.delete_confirm_one, e.name)) { lifecycleScope.launch { withContext(Dispatchers.IO) { Trash.deleteForever(e) }; load() } } }
            .setPositiveButton(R.string.restore) { _, _ ->
                lifecycleScope.launch { val ok = withContext(Dispatchers.IO) { Trash.restore(this@TrashActivity, e) }; toast(if (ok) R.string.restored else R.string.err_generic); load() }
            }.show()
    }

    private fun load() {
        lifecycleScope.launch {
            entries = withContext(Dispatchers.IO) { App.instance.db.trash().all() }
            val nodes = entries.map { e -> Node(e.name, e.isDir, e.size, e.deletedAt, file = File(e.trashPath)) }
            adapter.submit(nodes)
            b.empty.setText(R.string.trash_empty); b.empty.show(nodes.isEmpty())
            b.summary.show(nodes.isNotEmpty()); b.summary.text = getString(R.string.items_size_fmt, entries.size, Fmt.size(entries.sumOf { it.size }))
        }
    }
}
