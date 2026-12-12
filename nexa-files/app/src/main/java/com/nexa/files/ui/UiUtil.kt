package com.nexa.files.ui

import android.content.Context
import android.content.res.ColorStateList
import android.view.View
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import coil.dispose
import coil.load
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nexa.files.R
import com.nexa.files.core.FileKind
import com.nexa.files.core.Node
import java.io.File

fun Context.toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
fun Context.toast(res: Int) = Toast.makeText(this, res, Toast.LENGTH_SHORT).show()
fun Context.dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

/** Prevents screenshots and hides the window from the recent-apps preview. */
fun AppCompatActivity.secureWindow() {
    window.setFlags(WindowManager.LayoutParams.FLAG_SECURE, WindowManager.LayoutParams.FLAG_SECURE)
}

fun Context.confirm(title: String, msg: String, positive: Int = R.string.ok, onYes: () -> Unit) {
    MaterialAlertDialogBuilder(this).setTitle(title).setMessage(msg)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(positive) { _, _ -> onYes() }.show()
}

fun Context.inputDialog(title: String, initial: String = "", hint: String? = null, password: Boolean = false, onOk: (String) -> Unit) {
    val et = EditText(this)
    et.setText(initial)
    et.hint = hint
    et.setSingleLine()
    if (password) et.inputType = android.text.InputType.TYPE_CLASS_TEXT or android.text.InputType.TYPE_TEXT_VARIATION_PASSWORD
    et.setSelection(0, initial.substringBeforeLast('.', initial).length)
    val box = android.widget.FrameLayout(this)
    box.setPadding(dp(22), dp(8), dp(22), 0)
    box.addView(et)
    MaterialAlertDialogBuilder(this).setTitle(title).setView(box)
        .setNegativeButton(R.string.cancel, null)
        .setPositiveButton(R.string.ok) { _, _ -> onOk(et.text.toString()) }.show()
}

object Thumbs {
    /** Loads a real thumbnail for images/videos (lazy, cached by Coil) and a tinted icon for everything else. */
    fun bind(iv: ImageView, n: Node) {
        val k = n.kind
        if (k == FileKind.IMAGE || k == FileKind.VIDEO) {
            iv.imageTintList = null
            iv.setPadding(0, 0, 0, 0)
            iv.scaleType = ImageView.ScaleType.CENTER_CROP
            val data: Any? = n.file ?: n.doc?.uri
            iv.load(data) {
                size(256)
                crossfade(true)
                error(R.drawable.ic_photo)
            }
        } else {
            iv.dispose()
            iconStyle(iv, k.iconRes)
        }
    }

    fun iconStyle(iv: ImageView, res: Int) {
        val p = iv.context.dp(10)
        iv.setPadding(p, p, p, p)
        iv.scaleType = ImageView.ScaleType.FIT_CENTER
        iv.imageTintList = ColorStateList.valueOf(ContextCompat.getColor(iv.context, R.color.nx_blue_soft))
        iv.setImageResource(res)
    }
}

fun View.show(v: Boolean) { visibility = if (v) View.VISIBLE else View.GONE }

fun File.node() = Node.of(this)
