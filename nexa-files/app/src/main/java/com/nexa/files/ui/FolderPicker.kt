package com.nexa.files.ui

import android.content.Context
import android.widget.ArrayAdapter
import android.widget.ListView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nexa.files.R
import com.nexa.files.core.Fs
import java.io.File

/** Minimal in-app folder chooser (java.io.File based) used to choose an extraction destination. */
object FolderPicker {
    fun show(c: Context, start: File, onPick: (File) -> Unit) {
        var cur = start
        val lv = ListView(c)
        val names = ArrayList<String>()
        val dirs = ArrayList<File?>()
        val ad = ArrayAdapter(c, android.R.layout.simple_list_item_1, names)
        lv.adapter = ad
        lateinit var dlg: AlertDialog
        fun refresh() {
            names.clear(); dirs.clear()
            val root = Fs.internalRoot()
            if (cur.absolutePath != root.absolutePath && cur.parentFile != null) { names.add("⬆  .."); dirs.add(cur.parentFile) }
            cur.listFiles { f -> f.isDirectory && !f.name.startsWith(".") }?.sortedBy { it.name.lowercase() }?.forEach { names.add("📁  " + it.name); dirs.add(it) }
            ad.notifyDataSetChanged()
            dlg.setTitle(cur.absolutePath)
        }
        dlg = MaterialAlertDialogBuilder(c).setTitle(cur.absolutePath).setView(lv)
            .setNegativeButton(R.string.cancel, null)
            .setNeutralButton(R.string.new_folder) { _, _ -> }
            .setPositiveButton(R.string.choose_this_folder) { _, _ -> onPick(cur) }.create()
        dlg.show()
        lv.setOnItemClickListener { _, _, i, _ -> dirs[i]?.let { cur = it; refresh() } }
        dlg.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener {
            c.inputDialog(c.getString(R.string.new_folder)) { n ->
                val f = File(cur, n.trim().replace("/", "_"))
                if (n.isNotBlank() && (f.mkdirs() || f.isDirectory)) { cur = f; refresh() }
            }
        }
        refresh()
    }
}
