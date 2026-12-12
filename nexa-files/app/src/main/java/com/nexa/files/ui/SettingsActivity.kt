package com.nexa.files.ui

import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.materialswitch.MaterialSwitch
import com.nexa.files.App
import com.nexa.files.Prefs
import com.nexa.files.R
import com.nexa.files.core.Perm
import com.nexa.files.databinding.ActivitySettingsBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class SettingsActivity : AppCompatActivity() {
    private lateinit var b: ActivitySettingsBinding
    private val permLauncher = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { build() }

    override fun onCreate(s: Bundle?) {
        super.onCreate(s)
        b = ActivitySettingsBinding.inflate(layoutInflater)
        setContentView(b.root)
        b.btnBack.setOnClickListener { finish() }
    }

    override fun onResume() { super.onResume(); build() }

    private fun row(title: String, value: String?, sw: Boolean? = null, onSwitch: ((Boolean) -> Unit)? = null, click: (() -> Unit)? = null) {
        val v = LayoutInflater.from(this).inflate(R.layout.item_setting, b.content, false)
        v.findViewById<TextView>(R.id.sTitle).text = title
        val tv = v.findViewById<TextView>(R.id.sValue)
        tv.text = value ?: ""; tv.show(value != null)
        val s = v.findViewById<MaterialSwitch>(R.id.sSwitch)
        if (sw != null) {
            s.show(true); s.isChecked = sw
            s.setOnCheckedChangeListener { _, c -> onSwitch?.invoke(c) }
            v.setOnClickListener { s.toggle() }
        } else v.setOnClickListener { click?.invoke() }
        b.content.addView(v)
    }

    private fun choose(title: Int, labels: List<String>, current: Int, onPick: (Int) -> Unit) {
        MaterialAlertDialogBuilder(this).setTitle(title).setSingleChoiceItems(labels.toTypedArray(), current) { d, i -> d.dismiss(); onPick(i) }
            .setNegativeButton(R.string.cancel, null).show()
    }

    private fun build() {
        b.content.removeAllViews()
        val themes = listOf("dark", "light", "system")
        row(getString(R.string.dark_mode) + " / " + getString(R.string.light_mode), getString(when (Prefs.theme) { "light" -> R.string.light_mode; "system" -> R.string.follow_system; else -> R.string.dark_mode })) {
            choose(R.string.theme, listOf(getString(R.string.dark_mode), getString(R.string.light_mode), getString(R.string.follow_system)), themes.indexOf(Prefs.theme)) { i ->
                Prefs.theme = themes[i]; Prefs.applyTheme()
            }
        }
        val langs = listOf("system", "en", "ar", "fr")
        val langNames = listOf(getString(R.string.follow_system), "English", "العربية", "Français")
        row(getString(R.string.language), langNames[langs.indexOf(Prefs.lang).coerceAtLeast(0)]) {
            choose(R.string.language, langNames, langs.indexOf(Prefs.lang).coerceAtLeast(0)) { i -> Prefs.lang = langs[i]; Prefs.applyLanguage() }
        }
        row(getString(R.string.default_view), getString(if (Prefs.defaultGrid) R.string.view_grid else R.string.view_list)) {
            choose(R.string.default_view, listOf(getString(R.string.view_list), getString(R.string.view_grid)), if (Prefs.defaultGrid) 1 else 0) { i -> Prefs.defaultGrid = i == 1; build() }
        }
        row(getString(R.string.show_hidden_files), null, Prefs.showHidden, { Prefs.showHidden = it })
        row(getString(R.string.clear_recent), getString(R.string.clear_recent_sub)) {
            confirm(getString(R.string.clear_recent), getString(R.string.clear_recent_q)) {
                lifecycleScope.launch { withContext(Dispatchers.IO) { App.instance.db.recents().clear() }; toast(R.string.done) }
            }
        }
        val idle = listOf(0, 30, 60, 300)
        val idleNames = listOf(getString(R.string.lock_on_leave), "30 s", "1 min", "5 min")
        row(getString(R.string.vault_autolock), idleNames[idle.indexOf(Prefs.vaultIdleSeconds).coerceAtLeast(0)]) {
            choose(R.string.vault_autolock, idleNames, idle.indexOf(Prefs.vaultIdleSeconds).coerceAtLeast(0)) { i -> Prefs.vaultIdleSeconds = idle[i]; build() }
        }
        val granted = Perm.hasFullAccess(this) || Perm.hasMediaAccess(this)
        row(getString(R.string.storage_access), getString(if (Perm.hasFullAccess(this)) R.string.access_full else if (granted) R.string.access_media else R.string.access_none)) {
            Perms.explainAndRequest(this, permLauncher)
        }
        val ver = try { packageManager.getPackageInfo(packageName, 0).versionName } catch (e: Exception) { "1.0" }
        row(getString(R.string.about), getString(R.string.app_name) + " " + ver + "\n" + getString(R.string.about_text))
    }
}
