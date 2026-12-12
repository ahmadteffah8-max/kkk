package com.nexa.files

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat
import coil.Coil
import coil.ImageLoader
import coil.decode.VideoFrameDecoder
import coil.disk.DiskCache
import coil.memory.MemoryCache
import com.nexa.files.data.AppDatabase

class App : Application() {
    lateinit var db: AppDatabase
        private set

    override fun onCreate() {
        super.onCreate()
        instance = this
        db = AppDatabase.get(this)
        registerLockCallbacks()
        Prefs.init(this)
        Prefs.applyTheme()
        Prefs.applyLanguage()
        Coil.setImageLoader(
            ImageLoader.Builder(this)
                .components { add(VideoFrameDecoder.Factory()) }
                .memoryCache { MemoryCache.Builder(this).maxSizePercent(0.15).build() }
                .diskCache {
                    DiskCache.Builder().directory(cacheDir.resolve("thumbs")).maxSizeBytes(64L * 1024 * 1024).build()
                }
                .crossfade(true)
                .build()
        )
    }

    /** Locks the vault as soon as the app is no longer visible (home button, app switch, screen off). */
    private fun registerLockCallbacks() {
        val handler = android.os.Handler(android.os.Looper.getMainLooper())
        val lock = Runnable { if (started == 0 && !com.nexa.files.vault.Vault.suppressAutoLock) com.nexa.files.vault.Vault.lock() }
        registerActivityLifecycleCallbacks(object : android.app.Application.ActivityLifecycleCallbacks {
            override fun onActivityStarted(a: android.app.Activity) { started++; handler.removeCallbacks(lock) }
            override fun onActivityStopped(a: android.app.Activity) {
                started--
                if (started <= 0 && com.nexa.files.vault.Vault.isUnlocked()) handler.postDelayed(lock, 400)
            }
            override fun onActivityCreated(a: android.app.Activity, b: android.os.Bundle?) {}
            override fun onActivityResumed(a: android.app.Activity) {}
            override fun onActivityPaused(a: android.app.Activity) {}
            override fun onActivitySaveInstanceState(a: android.app.Activity, b: android.os.Bundle) {}
            override fun onActivityDestroyed(a: android.app.Activity) {}
        })
        // leftovers from a crash / kill while a vault file was being viewed
        Thread { com.nexa.files.vault.Vault.purgeTemp() }.start()
    }

    private var started = 0

    companion object {
        lateinit var instance: App
            private set
    }
}
