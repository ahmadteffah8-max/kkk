package com.nexa.files

import android.content.Context
import android.content.SharedPreferences
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

object Prefs {
    private lateinit var sp: SharedPreferences

    fun init(c: Context) {
        sp = c.applicationContext.getSharedPreferences("nexa_prefs", Context.MODE_PRIVATE)
    }

    /** "dark" (default) | "light" | "system" */
    var theme: String
        get() = sp.getString("theme", "dark") ?: "dark"
        set(v) = sp.edit().putString("theme", v).apply()

    /** "system" | "en" | "ar" | "fr" */
    var lang: String
        get() = sp.getString("lang", "system") ?: "system"
        set(v) = sp.edit().putString("lang", v).apply()

    var defaultGrid: Boolean
        get() = sp.getBoolean("grid", false)
        set(v) = sp.edit().putBoolean("grid", v).apply()

    var showHidden: Boolean
        get() = sp.getBoolean("hidden", false)
        set(v) = sp.edit().putBoolean("hidden", v).apply()

    var sortKey: String
        get() = sp.getString("sort_key", "name") ?: "name"
        set(v) = sp.edit().putString("sort_key", v).apply()

    var sortAsc: Boolean
        get() = sp.getBoolean("sort_asc", true)
        set(v) = sp.edit().putBoolean("sort_asc", v).apply()

    /** Vault auto-lock after idle seconds (0 = only on leaving the app). */
    var vaultIdleSeconds: Int
        get() = sp.getInt("vault_idle", 60)
        set(v) = sp.edit().putInt("vault_idle", v).apply()

    var vaultBiometric: Boolean
        get() = sp.getBoolean("vault_bio", false)
        set(v) = sp.edit().putBoolean("vault_bio", v).apply()

    var permAsked: Boolean
        get() = sp.getBoolean("perm_asked", false)
        set(v) = sp.edit().putBoolean("perm_asked", v).apply()

    /** Persisted SAF tree URIs chosen by the user, newline separated. */
    var safTrees: List<String>
        get() = (sp.getString("saf_trees", "") ?: "").split("\n").filter { it.isNotBlank() }
        set(v) = sp.edit().putString("saf_trees", v.joinToString("\n")).apply()

    fun applyTheme() {
        AppCompatDelegate.setDefaultNightMode(
            when (theme) {
                "light" -> AppCompatDelegate.MODE_NIGHT_NO
                "system" -> AppCompatDelegate.MODE_NIGHT_FOLLOW_SYSTEM
                else -> AppCompatDelegate.MODE_NIGHT_YES
            }
        )
    }

    fun applyLanguage() {
        val l = lang
        AppCompatDelegate.setApplicationLocales(
            if (l == "system") LocaleListCompat.getEmptyLocaleList() else LocaleListCompat.forLanguageTags(l)
        )
    }
}
