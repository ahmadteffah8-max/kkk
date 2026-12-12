package com.nexa.files.core

import android.content.Context
import android.content.ContentUris
import android.media.MediaScannerConnection
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import java.io.File

object Media {
    private fun filesUri(): Uri = MediaStore.Files.getContentUri("external")

    fun scan(c: Context, paths: List<String>) {
        if (paths.isNotEmpty()) MediaScannerConnection.scanFile(c, paths.toTypedArray(), null, null)
    }

    fun images(c: Context): List<MediaItem> = query(c, MediaStore.Images.Media.EXTERNAL_CONTENT_URI, false)
    fun videos(c: Context): List<MediaItem> = query(c, MediaStore.Video.Media.EXTERNAL_CONTENT_URI, true)

    @Suppress("DEPRECATION")
    private fun query(c: Context, base: Uri, video: Boolean): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        val proj = mutableListOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.MIME_TYPE,
            MediaStore.MediaColumns.DATE_ADDED
        )
        if (video) {
            proj += MediaStore.Video.Media.BUCKET_DISPLAY_NAME; proj += MediaStore.Video.Media.DURATION; proj += MediaStore.Video.Media.DATE_TAKEN
        } else {
            proj += MediaStore.Images.Media.BUCKET_DISPLAY_NAME; proj += MediaStore.Images.Media.DATE_TAKEN
        }
        try {
            c.contentResolver.query(base, proj.toTypedArray(), null, null, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { cur ->
                val iId = cur.getColumnIndexOrThrow(MediaStore.MediaColumns._ID)
                val iName = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.DISPLAY_NAME)
                val iSize = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.SIZE)
                val iMod = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.DATE_MODIFIED)
                val iData = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.DATA)
                val iMime = cur.getColumnIndexOrThrow(MediaStore.MediaColumns.MIME_TYPE)
                val iBucket = cur.getColumnIndex(if (video) MediaStore.Video.Media.BUCKET_DISPLAY_NAME else MediaStore.Images.Media.BUCKET_DISPLAY_NAME)
                val iDur = if (video) cur.getColumnIndex(MediaStore.Video.Media.DURATION) else -1
                val iTaken = cur.getColumnIndex(if (video) MediaStore.Video.Media.DATE_TAKEN else MediaStore.Images.Media.DATE_TAKEN)
                while (cur.moveToNext()) {
                    val id = cur.getLong(iId)
                    val taken = if (iTaken >= 0) cur.getLong(iTaken) else 0L
                    val date = if (taken > 0) taken else cur.getLong(iMod) * 1000
                    out.add(
                        MediaItem(
                            id, ContentUris.withAppendedId(base, id), cur.getString(iName) ?: "?", cur.getLong(iSize), date,
                            cur.getString(iData), cur.getString(iMime), if (iBucket >= 0) cur.getString(iBucket) else null,
                            if (iDur >= 0) cur.getLong(iDur) else 0L, video
                        )
                    )
                }
            }
        } catch (e: SecurityException) {
            // permission missing -> empty list; UI explains how to grant it
        } catch (e: Exception) {
        }
        out.sortByDescending { it.dateMs }
        return out
    }

    /** Count/list files of a category through MediaStore.Files (needs media or all-files access). */
    @Suppress("DEPRECATION")
    fun byExtensions(c: Context, exts: Set<String>, limit: Int = Int.MAX_VALUE): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        if (exts.isEmpty()) return out
        val sel = exts.joinToString(" OR ") { "LOWER(${MediaStore.MediaColumns.DISPLAY_NAME}) LIKE ?" }
        val args = exts.map { "%.$it" }.toTypedArray()
        val proj = arrayOf(
            MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE,
            MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.MIME_TYPE
        )
        try {
            c.contentResolver.query(filesUri(), proj, sel, args, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { cur ->
                while (cur.moveToNext() && out.size < limit) {
                    val id = cur.getLong(0)
                    val path = cur.getString(4)
                    if (path != null && !File(path).exists()) continue
                    out.add(MediaItem(id, ContentUris.withAppendedId(filesUri(), id), cur.getString(1) ?: "?", cur.getLong(2), cur.getLong(3) * 1000, path, cur.getString(5), null, 0, false))
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun audio(c: Context): List<MediaItem> {
        val out = ArrayList<MediaItem>()
        val base = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        @Suppress("DEPRECATION")
        val proj = arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME, MediaStore.MediaColumns.SIZE, MediaStore.MediaColumns.DATE_MODIFIED, MediaStore.MediaColumns.DATA, MediaStore.MediaColumns.MIME_TYPE)
        try {
            c.contentResolver.query(base, proj, "${MediaStore.Audio.Media.IS_MUSIC}!=0 OR 1=1", null, "${MediaStore.MediaColumns.DATE_MODIFIED} DESC")?.use { cur ->
                while (cur.moveToNext()) {
                    val id = cur.getLong(0)
                    out.add(MediaItem(id, ContentUris.withAppendedId(base, id), cur.getString(1) ?: "?", cur.getLong(2), cur.getLong(3) * 1000, cur.getString(4), cur.getString(5), null, 0, false))
                }
            }
        } catch (e: Exception) {
        }
        return out
    }

    fun categoryCount(c: Context, kind: FileKind): Int = when (kind) {
        FileKind.IMAGE -> countQuery(c, MediaStore.Images.Media.EXTERNAL_CONTENT_URI)
        FileKind.VIDEO -> countQuery(c, MediaStore.Video.Media.EXTERNAL_CONTENT_URI)
        FileKind.AUDIO -> countQuery(c, MediaStore.Audio.Media.EXTERNAL_CONTENT_URI)
        FileKind.DOC -> byExtensions(c, FileKind.DOCS).size
        FileKind.APK -> byExtensions(c, FileKind.APKS).size
        FileKind.ARCHIVE -> byExtensions(c, FileKind.ARCH).size
        else -> 0
    }

    private fun countQuery(c: Context, uri: Uri): Int = try {
        c.contentResolver.query(uri, arrayOf(MediaStore.MediaColumns._ID), null, null, null)?.use { it.count } ?: 0
    } catch (e: Exception) { 0 }

    fun itemsOfKind(c: Context, kind: FileKind): List<MediaItem> = when (kind) {
        FileKind.IMAGE -> images(c)
        FileKind.VIDEO -> videos(c)
        FileKind.AUDIO -> audio(c)
        FileKind.DOC -> byExtensions(c, FileKind.DOCS)
        FileKind.APK -> byExtensions(c, FileKind.APKS)
        FileKind.ARCHIVE -> byExtensions(c, FileKind.ARCH)
        else -> emptyList()
    }
}
