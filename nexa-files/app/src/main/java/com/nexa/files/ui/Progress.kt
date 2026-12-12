package com.nexa.files.ui

import android.content.Context
import android.view.LayoutInflater
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.nexa.files.R

/** Small determinate progress dialog with a Cancel button. All methods must be called on the main thread. */
class Progress(c: Context, title: String, private val onCancel: () -> Unit) {
    private val bar = LinearProgressIndicator(c).apply { max = 1000; isIndeterminate = true }
    private val text = TextView(c).apply { setPadding(0, c.dp(8), 0, 0); textSize = 12f }
    private val dlg: AlertDialog

    init {
        val box = android.widget.LinearLayout(c).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            setPadding(c.dp(24), c.dp(12), c.dp(24), 0)
            addView(bar); addView(text)
        }
        dlg = MaterialAlertDialogBuilder(c).setTitle(title).setView(box).setCancelable(false)
            .setNegativeButton(R.string.cancel) { _, _ -> onCancel() }.create()
        dlg.show()
    }

    fun update(done: Long, total: Long, label: String? = null) {
        if (total > 0) {
            bar.isIndeterminate = false
            bar.progress = (done * 1000 / total).toInt().coerceIn(0, 1000)
        }
        if (label != null) text.text = label
    }

    fun dismiss() { try { dlg.dismiss() } catch (e: Exception) { } }
}
