package com.nexa.files.core

import android.content.Context
import android.net.Uri
import android.os.Environment
import androidx.core.content.ContextCompat
import androidx.documentfile.provider.DocumentFile
import java.io.File
import java.io.InputStream
import java.io.OutputStream

class OpCancelled : Exception()

object Fs {
    // ---------- storage roots ----------
    fun internalRoot(): File = Environment.getExternalStorageDirectory()

    /** Root of removable volumes (SD cards / USB), if mounted. */
    fun removableRoots(c: Context): List<File> {
        val internal = internalRoot().absolutePath
        return ContextCompat.getExternalFilesDirs(c, null).filterNotNull().mapNotNull { f ->
            val p = f.absolutePath
            val i = p.indexOf("/Android/data")
            if (i > 0) File(p.substring(0, i)) else null
        }.filter { it.absolutePath != internal && it.exists() }.distinct()
    }

    // ---------- listing ----------
    fun list(c: Context, dir: Node, showHidden: Boolean): List<Node> {
        val out = ArrayList<Node>()
        if (dir.file != null) {
            dir.file.listFiles()?.forEach { f ->
                if (!showHidden && f.name.startsWith(".")) return@forEach
                out.add(Node.of(f))
            }
        } else if (dir.doc != null) {
            dir.doc.listFiles().forEach { d ->
                val n = d.name ?: return@forEach
                if (!showHidden && n.startsWith(".")) return@forEach
                out.add(Node.of(d))
            }
        }
        return out
    }

    fun sort(list: List<Node>, key: String, asc: Boolean): List<Node> {
        val cmp: Comparator<Node> = when (key) {
            "size" -> compareBy { it.size }
            "date" -> compareBy { it.modified }
            "type" -> compareBy<Node> { it.kind.order }.thenBy { FileKind.ext(it.name) }
            else -> compareBy { it.name.lowercase() }
        }
        val c2 = if (asc) cmp else cmp.reversed()
        val dirs = list.filter { it.isDir }.sortedWith(if (key == "name" || key == "type") c2 else compareBy { it.name.lowercase() })
        val files = list.filter { !it.isDir }.sortedWith(c2)
        return dirs + files
    }

    fun children(c: Context, dir: Node): List<Node> = list(c, dir, true)

    // ---------- create / rename / delete ----------
    fun mkdir(parent: Node, name: String): Node? {
        val clean = name.trim().replace("/", "_")
        if (clean.isEmpty()) return null
        return if (parent.file != null) {
            val f = File(parent.file, clean)
            if (f.exists()) null else if (f.mkdirs()) Node.of(f) else null
        } else {
            parent.doc?.createDirectory(clean)?.let { Node.of(it) }
        }
    }

    fun rename(n: Node, newName: String): Boolean {
        val clean = newName.trim().replace("/", "_")
        if (clean.isEmpty()) return false
        return if (n.file != null) {
            val dest = File(n.file.parentFile, clean)
            !dest.exists() && n.file.renameTo(dest)
        } else n.doc?.renameTo(clean) ?: false
    }

    fun deletePermanent(n: Node): Boolean =
        if (n.file != null) n.file.deleteRecursively() else n.doc?.delete() ?: false

    fun sizeOf(n: Node): Long {
        if (!n.isDir) return n.size
        var t = 0L
        if (n.file != null) n.file.walkTopDown().forEach { if (it.isFile) t += it.length() }
        else n.doc?.listFiles()?.forEach { t += sizeOf(Node.of(it)) }
        return t
    }

    fun countChildren(c: Context, n: Node): Int = if (n.isDir) list(c, n, true).size else 0

    // ---------- copy / move ----------
    private fun uniqueName(c: Context, destDir: Node, name: String): String {
        val existing = list(c, destDir, true).map { it.name }.toSet()
        if (name !in existing) return name
        val base = name.substringBeforeLast('.', name)
        val ext = if (name.contains('.')) "." + name.substringAfterLast('.') else ""
        var i = 1
        while ("$base ($i)$ext" in existing) i++
        return "$base ($i)$ext"
    }

    private fun openIn(c: Context, n: Node): InputStream? =
        if (n.file != null) n.file.inputStream() else n.doc?.uri?.let { c.contentResolver.openInputStream(it) }

    fun copy(c: Context, src: Node, destDir: Node, progress: (Long) -> Unit, cancelled: () -> Boolean): Node? {
        if (cancelled()) throw OpCancelled()
        // copying a folder into itself would loop forever
        if (src.file != null && destDir.file != null && src.isDir) {
            val s = src.file.canonicalPath
            val d = destDir.file.canonicalPath
            if (d == s || d.startsWith("$s/")) throw IllegalArgumentException("dest inside source")
        }
        val name = uniqueName(c, destDir, src.name)
        if (src.isDir) {
            val nd = mkdirExact(destDir, name) ?: return null
            list(c, src, true).forEach { copy(c, it, nd, progress, cancelled) }
            return nd
        }
        val outNode: Node
        val out: OutputStream
        if (destDir.file != null) {
            val f = File(destDir.file, name)
            out = f.outputStream()
            outNode = Node.of(f)
        } else {
            val d = destDir.doc?.createFile(src.mime, name) ?: return null
            out = c.contentResolver.openOutputStream(d.uri) ?: return null
            outNode = Node.of(d)
        }
        var ok = false
        try {
            openIn(c, src)?.use { input ->
                out.use { o ->
                    val buf = ByteArray(128 * 1024)
                    while (true) {
                        if (cancelled()) throw OpCancelled()
                        val r = input.read(buf)
                        if (r < 0) break
                        o.write(buf, 0, r)
                        progress(r.toLong())
                    }
                }
            } ?: return null
            ok = true
        } finally {
            if (!ok) deletePermanent(outNode)
        }
        return outNode
    }

    private fun mkdirExact(parent: Node, name: String): Node? =
        if (parent.file != null) File(parent.file, name).let { if (it.mkdirs() || it.isDirectory) Node.of(it) else null }
        else parent.doc?.createDirectory(name)?.let { Node.of(it) }

    /** Move = rename when possible, otherwise copy then delete the source. */
    fun move(c: Context, src: Node, destDir: Node, progress: (Long) -> Unit, cancelled: () -> Boolean): Boolean {
        if (src.file != null && destDir.file != null) {
            val target = File(destDir.file, uniqueName(c, destDir, src.name))
            val sp = src.file.canonicalPath
            if (destDir.file.canonicalPath == sp || destDir.file.canonicalPath.startsWith("$sp/")) return false
            if (src.file.renameTo(target)) { progress(sizeOf(src)); return true }
        }
        val copied = copy(c, src, destDir, progress, cancelled) ?: return false
        // verify the copy before removing the original
        if (!src.isDir && Fs.sizeOf(copied) != src.size) { deletePermanent(copied); return false }
        return deletePermanent(src)
    }

    fun treeNode(c: Context, uri: Uri): Node? =
        DocumentFile.fromTreeUri(c, uri)?.let { Node.of(it) }
}
