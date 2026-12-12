package com.nexa.files.ui

import android.content.Context
import com.nexa.files.R
import com.nexa.files.archive.ArchiveException

object ArchiveUi {
    fun message(c: Context, e: ArchiveException): String = when (e.kind) {
        ArchiveException.Kind.UNSUPPORTED -> c.getString(R.string.arch_unsupported)
        ArchiveException.Kind.PASSWORD_REQUIRED -> c.getString(R.string.arch_password_required)
        ArchiveException.Kind.WRONG_PASSWORD -> c.getString(R.string.arch_wrong_password)
        ArchiveException.Kind.CORRUPT -> c.getString(R.string.arch_corrupt)
        ArchiveException.Kind.UNSAFE -> c.getString(R.string.arch_unsafe)
        ArchiveException.Kind.CANCELLED -> c.getString(R.string.cancelled)
        ArchiveException.Kind.IO -> c.getString(R.string.arch_io) + (e.message?.let { "\n$it" } ?: "")
    }
}
