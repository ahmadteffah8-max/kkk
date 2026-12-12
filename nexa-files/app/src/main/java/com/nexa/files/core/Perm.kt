package com.nexa.files.core

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.Settings
import androidx.core.content.ContextCompat

object Perm {
    /** Direct java.io.File access to shared storage. */
    fun hasFullAccess(c: Context): Boolean =
        if (Build.VERSION.SDK_INT >= 30) Environment.isExternalStorageManager()
        else granted(c, Manifest.permission.READ_EXTERNAL_STORAGE) && (Build.VERSION.SDK_INT >= 30 || granted(c, Manifest.permission.WRITE_EXTERNAL_STORAGE))

    /** Access to images / videos via MediaStore. */
    fun hasMediaAccess(c: Context): Boolean = when {
        Build.VERSION.SDK_INT >= 33 ->
            granted(c, Manifest.permission.READ_MEDIA_IMAGES) || granted(c, Manifest.permission.READ_MEDIA_VIDEO)
        else -> granted(c, Manifest.permission.READ_EXTERNAL_STORAGE)
    }

    fun runtimePermissions(): Array<String> = when {
        Build.VERSION.SDK_INT >= 33 -> arrayOf(
            Manifest.permission.READ_MEDIA_IMAGES, Manifest.permission.READ_MEDIA_VIDEO, Manifest.permission.READ_MEDIA_AUDIO
        )
        Build.VERSION.SDK_INT >= 30 -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE)
        else -> arrayOf(Manifest.permission.READ_EXTERNAL_STORAGE, Manifest.permission.WRITE_EXTERNAL_STORAGE)
    }

    fun allFilesIntent(c: Context): Intent =
        if (Build.VERSION.SDK_INT >= 30) {
            Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION, Uri.parse("package:${c.packageName}"))
        } else appSettingsIntent(c)

    fun appSettingsIntent(c: Context): Intent =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}"))

    /** True when the system lets us ask for "All files access" (Android 11+). */
    fun needsAllFilesGrant(): Boolean = Build.VERSION.SDK_INT >= 30

    private fun granted(c: Context, p: String) =
        ContextCompat.checkSelfPermission(c, p) == PackageManager.PERMISSION_GRANTED
}
