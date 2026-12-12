package com.nexa.files.ui

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.appcompat.app.AppCompatActivity
import com.nexa.files.Prefs
import com.nexa.files.vault.Vault

/** Base for every vault screen: blocks screenshots / recents preview and enforces idle auto-lock. */
abstract class VaultBase : AppCompatActivity() {
    private val handler = Handler(Looper.getMainLooper())
    private val idleLock = Runnable { if (Vault.isUnlocked()) Vault.lock() }

    override fun onCreate(savedInstanceState: Bundle?) {
        secureWindow()
        super.onCreate(savedInstanceState)
    }

    override fun onResume() { super.onResume(); Vault.suppressAutoLock = false; resetIdle() }
    override fun onPause() { super.onPause(); handler.removeCallbacks(idleLock) }
    override fun onUserInteraction() { super.onUserInteraction(); resetIdle() }

    private fun resetIdle() {
        handler.removeCallbacks(idleLock)
        val s = Prefs.vaultIdleSeconds
        if (s > 0 && Vault.isUnlocked()) handler.postDelayed(idleLock, s * 1000L)
    }
}
