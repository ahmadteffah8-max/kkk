package com.nexa.files.core

import android.net.Uri
import android.webkit.MimeTypeMap
import androidx.documentfile.provider.DocumentFile
import com.nexa.files.R
import java.io.File
import java.util.Locale

enum class FileKind(val iconRes: Int, val order: Int) {
    FOLDER(R.drawable.ic_folder, 0),
    IMAGE(R.drawable.ic_photo, 1),
    VIDEO(R.drawable.ic_video, 2),
    AUDIO(R.drawable.ic_audio, 3),
    DOC(R.drawable.ic_doc, 4),
    APK(R.drawable.ic_apk, 5),
    ARCHIVE(R.drawable.ic_archive, 6),
    OTHER(R.drawable.ic_file, 7);

    companion object {
        val IMG = setOf("jpg", "jpeg", "png", "gif", "webp", "bmp", "heic", "heif", "avif")
        val VID = setOf("mp4", "mkv", "webm", "3gp", "avi", "mov", "m4v", "ts", "flv", "wmv")
        val AUD = setOf("mp3", "m4a", "aac", "wav", "ogg", "oga", "opus", "flac", "amr", "wma", "mid")
        val DOCS = setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "txt", "csv", "rtf", "odt", "ods", "odp", "epub", "md", "html", "xml", "json")
        val APKS = setOf("apk", "xapk", "apks", "apkm")
        val ARCH = setOf("zip", "rar", "7z", "tar", "gz", "tgz", "bz2", "xz", "tbz2", "txz")

        fun ext(name: String): String = name.substringAfterLast('.', "").lowercase(Locale.ROOT)

        fun of(name: String, isDir: Boolean): FileKind {
            if (isDir) return FOLDER
            val e = ext(name)
            return when {
                e in IMG -> IMAGE
                e in VID -> VIDEO
                e in AUD -> AUDIO
                e in APKS -> APK
                e in ARCH -> ARCHIVE
                e in DOCS -> DOC
                else -> OTHER
            }
        }

        fun mimeOf(name: String): String =
            MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext(name)) ?: "*/*"
    }
}

/** A file-system node backed either by java.io.File or by a Storage Access Framework document. */
class Node(
    val name: String,
    val isDir: Boolean,
    val size: Long,
    val modified: Long,
    val file: File? = null,
    val doc: DocumentFile? = null
) {
    val kind: FileKind get() = FileKind.of(name, isDir)
    val key: String get() = file?.absolutePath ?: doc!!.uri.toString()
    val uri: Uri? get() = doc?.uri
    val displayPath: String get() = file?.absolutePath ?: (doc?.uri?.lastPathSegment ?: name)
    val mime: String get() = FileKind.mimeOf(name)

    companion object {
        fun of(f: File) = Node(f.name.ifEmpty { f.absolutePath }, f.isDirectory, if (f.isDirectory) 0 else f.length(), f.lastModified(), file = f)
        fun of(d: DocumentFile) = Node(d.name ?: "?", d.isDirectory, d.length(), d.lastModified(), doc = d)
    }
}

/** Item that came out of MediaStore. */
data class MediaItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val size: Long,
    val dateMs: Long,
    val path: String?,
    val mime: String?,
    val bucket: String?,
    val durationMs: Long,
    val isVideo: Boolean
) {
    val key: String get() = path ?: uri.toString()
}
