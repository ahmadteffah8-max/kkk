package com.nexa.files.ui

import android.content.Intent
import androidx.activity.result.ActivityResultLauncher
import androidx.appcompat.app.AppCompatActivity
import androidx.fragment.app.Fragment
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.nexa.files.R
import com.nexa.files.core.Perm

/** Explains why storage access is needed *before* asking, then requests the right permission for the Android version. */
object Perms {
    fun explainAndRequest(ctx: android.content.Context, runtime: ActivityResultLauncher<Array<String>>) {
        val b = MaterialAlertDialogBuilder(ctx)
            .setTitle(R.string.perm_title)
            .setMessage(if (Perm.needsAllFilesGrant()) R.string.perm_explain_all else R.string.perm_explain_legacy)
            .setNegativeButton(R.string.not_now, null)
        if (Perm.needsAllFilesGrant()) {
            b.setPositiveButton(R.string.grant_all_files) { _, _ ->
                try { ctx.startActivity(Perm.allFilesIntent(ctx)) }
                catch (e: Exception) { ctx.startActivity(Perm.appSettingsIntent(ctx)) }
            }
            b.setNeutralButton(R.string.media_only) { _, _ -> runtime.launch(Perm.runtimePermissions()) }
        } else {
            b.setPositiveButton(R.string.grant_access) { _, _ -> runtime.launch(Perm.runtimePermissions()) }
        }
        b.show()
    }

    /** After the user denied permanently, point to app settings. */
    fun showDeniedHelp(ctx: android.content.Context) {
        MaterialAlertDialogBuilder(ctx).setTitle(R.string.perm_denied_title).setMessage(R.string.perm_denied_msg)
            .setNegativeButton(R.string.cancel, null)
            .setPositiveButton(R.string.open_settings) { _, _ -> ctx.startActivity(Perm.appSettingsIntent(ctx)) }.show()
    }
}
