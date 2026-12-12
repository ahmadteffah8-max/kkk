package com.nexa.files.archive

import com.github.junrar.Archive
import net.lingala.zip4j.ZipFile
import net.lingala.zip4j.model.ZipParameters
import net.lingala.zip4j.model.enums.AesKeyStrength
import net.lingala.zip4j.model.enums.EncryptionMethod
import org.apache.commons.compress.archivers.sevenz.SevenZFile
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream
import org.apache.commons.compress.compressors.bzip2.BZip2CompressorInputStream
import org.apache.commons.compress.compressors.gzip.GzipCompressorInputStream
import org.apache.commons.compress.compressors.xz.XZCompressorInputStream
import java.io.*

enum class ArchFormat { ZIP, RAR, SEVENZ, TAR, TAR_GZ, TAR_BZ2, TAR_XZ, GZ, UNKNOWN }

data class ArchEntry(val path: String, val isDir: Boolean, val size: Long, val modified: Long)

class ArchiveException(val kind: Kind, message: String? = null, cause: Throwable? = null) : Exception(message, cause) {
    enum class Kind { UNSUPPORTED, PASSWORD_REQUIRED, WRONG_PASSWORD, CORRUPT, IO, CANCELLED, UNSAFE }
}

object ArchiveManager {
    fun format(name: String): ArchFormat {
        val n = name.lowercase()
        return when {
            n.endsWith(".zip") -> ArchFormat.ZIP
            n.endsWith(".rar") -> ArchFormat.RAR
            n.endsWith(".7z") -> ArchFormat.SEVENZ
            n.endsWith(".tar.gz") || n.endsWith(".tgz") -> ArchFormat.TAR_GZ
            n.endsWith(".tar.bz2") || n.endsWith(".tbz2") -> ArchFormat.TAR_BZ2
            n.endsWith(".tar.xz") || n.endsWith(".txz") -> ArchFormat.TAR_XZ
            n.endsWith(".tar") -> ArchFormat.TAR
            n.endsWith(".gz") -> ArchFormat.GZ
            else -> ArchFormat.UNKNOWN
        }
    }

    /** Whether the archive needs a password to list/extract (best effort, true only when certain). */
    fun needsPassword(file: File): Boolean = try {
        when (format(file.name)) {
            ArchFormat.ZIP -> ZipFile(file).isEncrypted
            ArchFormat.RAR -> Archive(file).use { a -> a.isEncrypted || a.fileHeaders.any { it.isEncrypted } }
            else -> false
        }
    } catch (e: Exception) { false }

    // ------------------------------------------------------------------ list
    fun list(file: File, password: CharArray? = null): List<ArchEntry> {
        try {
            return when (format(file.name)) {
                ArchFormat.ZIP -> {
                    val z = ZipFile(file)
                    if (z.isEncrypted && password == null) throw ArchiveException(ArchiveException.Kind.PASSWORD_REQUIRED)
                    z.fileHeaders.map { ArchEntry(it.fileName, it.isDirectory, it.uncompressedSize, it.lastModifiedTimeEpoch) }
                }
                ArchFormat.RAR -> Archive(file).use { a ->
                    if (a.isEncrypted && password == null) throw ArchiveException(ArchiveException.Kind.PASSWORD_REQUIRED)
                    a.fileHeaders.map { ArchEntry(it.fileName.replace('\\', '/'), it.isDirectory, it.fullUnpackSize, it.mTime?.time ?: 0L) }
                }
                ArchFormat.SEVENZ -> open7z(file, password).use { s ->
                    s.entries.map { ArchEntry(it.name, it.isDirectory, it.size, if (it.hasLastModifiedDate) it.lastModifiedDate.time else 0L) }
                }
                ArchFormat.TAR, ArchFormat.TAR_GZ, ArchFormat.TAR_BZ2, ArchFormat.TAR_XZ -> {
                    val out = ArrayList<ArchEntry>()
                    TarArchiveInputStream(tarStream(file)).use { t ->
                        var e = t.nextTarEntry
                        while (e != null) {
                            out.add(ArchEntry(e.name, e.isDirectory, e.size, e.modTime?.time ?: 0L))
                            e = t.nextTarEntry
                        }
                    }
                    out
                }
                ArchFormat.GZ -> listOf(ArchEntry(file.name.removeSuffix(".gz").removeSuffix(".GZ").ifEmpty { "file" }, false, -1, file.lastModified()))
                ArchFormat.UNKNOWN -> throw ArchiveException(ArchiveException.Kind.UNSUPPORTED)
            }
        } catch (e: ArchiveException) { throw e }
        catch (e: Throwable) { throw map(e, password != null) }
    }

    // --------------------------------------------------------------- extract
    /**
     * Extract [selected] entries (null = everything) into [dest].
     * Returns the number of files written. [progress] gets (doneBytes, totalBytes).
     */
    fun extract(
        file: File, dest: File, selected: Set<String>?, password: CharArray?,
        progress: (Long, Long) -> Unit, cancelled: () -> Boolean
    ): Int {
        dest.mkdirs()
        val entries = list(file, password)
        val total = entries.filter { !it.isDir && (selected == null || matches(it.path, selected)) }.sumOf { maxOf(it.size, 0L) }
        var done = 0L
        var count = 0
        val report: (Int) -> Unit = { n -> done += n; progress(done, total) }
        try {
            when (format(file.name)) {
                ArchFormat.ZIP -> {
                    val z = ZipFile(file)
                    if (password != null) z.setPassword(password)
                    for (h in z.fileHeaders) {
                        if (cancelled()) throw ArchiveException(ArchiveException.Kind.CANCELLED)
                        if (selected != null && !matches(h.fileName, selected)) continue
                        val target = safe(dest, h.fileName)
                        if (h.isDirectory) { target.mkdirs(); continue }
                        target.parentFile?.mkdirs()
                        z.getInputStream(h).use { writeOut(it, target, report, cancelled) }
                        count++
                    }
                }
                ArchFormat.RAR -> Archive(file, password?.let { String(it) }).use { a ->
                    for (h in a.fileHeaders) {
                        if (cancelled()) throw ArchiveException(ArchiveException.Kind.CANCELLED)
                        val name = h.fileName.replace('\\', '/')
                        if (selected != null && !matches(name, selected)) continue
                        val target = safe(dest, name)
                        if (h.isDirectory) { target.mkdirs(); continue }
                        target.parentFile?.mkdirs()
                        FileOutputStream(target).use { o -> a.extractFile(h, CountingOut(o, report, cancelled)) }
                        count++
                    }
                }
                ArchFormat.SEVENZ -> open7z(file, password).use { s ->
                    var e = s.nextEntry
                    val buf = ByteArray(64 * 1024)
                    while (e != null) {
                        if (cancelled()) throw ArchiveException(ArchiveException.Kind.CANCELLED)
                        if (selected == null || matches(e.name, selected)) {
                            val target = safe(dest, e.name)
                            if (e.isDirectory) target.mkdirs() else {
                                target.parentFile?.mkdirs()
                                FileOutputStream(target).use { o ->
                                    while (true) {
                                        val r = s.read(buf)
                                        if (r < 0) break
                                        o.write(buf, 0, r); report(r)
                                        if (cancelled()) throw ArchiveException(ArchiveException.Kind.CANCELLED)
                                    }
                                }
                                count++
                            }
                        }
                        e = s.nextEntry
                    }
                }
                ArchFormat.TAR, ArchFormat.TAR_GZ, ArchFormat.TAR_BZ2, ArchFormat.TAR_XZ ->
                    TarArchiveInputStream(tarStream(file)).use { t ->
                        var e = t.nextTarEntry
                        while (e != null) {
                            if (cancelled()) throw ArchiveException(ArchiveException.Kind.CANCELLED)
                            if (selected == null || matches(e.name, selected)) {
                                val target = safe(dest, e.name)
                                if (e.isDirectory) target.mkdirs() else if (e.isFile) {
                                    target.parentFile?.mkdirs()
                                    writeOut(t, target, report, cancelled)
                                    count++
                                }
                            }
                            e = t.nextTarEntry
                        }
                    }
                ArchFormat.GZ -> {
                    val name = list(file)[0].path
                    GzipCompressorInputStream(BufferedInputStream(FileInputStream(file))).use { g ->
                        writeOut(g, safe(dest, name), report, cancelled)
                    }
                    count++
                }
                ArchFormat.UNKNOWN -> throw ArchiveException(ArchiveException.Kind.UNSUPPORTED)
            }
        } catch (e: ArchiveException) { throw e }
        catch (e: Throwable) { throw map(e, password != null) }
        progress(total, total)
        return count
    }

    // ---------------------------------------------------------------- create
    /** Create a ZIP. With a password the entries are encrypted with AES-256. */
    fun createZip(
        sources: List<File>, out: File, password: CharArray?,
        progress: (Long, Long) -> Unit, cancelled: () -> Boolean
    ) {
        if (out.exists()) out.delete()
        val files = ArrayList<Pair<File, String>>()
        val emptyDirs = ArrayList<String>()
        val emptyDirFiles = HashMap<String, File>()
        for (s in sources) {
            if (s.isDirectory) {
                val base = s.parentFile ?: s
                s.walkTopDown().forEach { f ->
                    val rel = f.relativeTo(base).path.replace(File.separatorChar, '/')
                    if (f.isFile) files.add(f to rel)
                    else if (f.isDirectory && (f.listFiles()?.isEmpty() == true)) { emptyDirs.add("$rel/"); emptyDirFiles["$rel/"] = f }
                }
            } else files.add(s to s.name)
        }
        val total = files.sumOf { it.first.length() }
        var done = 0L
        val tmp = File(out.parentFile, out.name + ".part")
        tmp.delete()
        try {
            val zf = if (password != null) ZipFile(tmp, password) else ZipFile(tmp)
            for ((f, rel) in files) {
                if (cancelled()) throw ArchiveException(ArchiveException.Kind.CANCELLED)
                val p = ZipParameters()
                p.fileNameInZip = rel
                if (password != null) {
                    p.isEncryptFiles = true
                    p.encryptionMethod = EncryptionMethod.AES
                    p.aesKeyStrength = AesKeyStrength.KEY_STRENGTH_256
                }
                zf.addFile(f, p)
                done += f.length()
                progress(done, total)
            }
            for (d in emptyDirs) {
                if (cancelled()) throw ArchiveException(ArchiveException.Kind.CANCELLED)
                val rel = d.trimEnd('/')
                val p = ZipParameters()
                p.rootFolderNameInZip = if (rel.contains('/')) rel.substringBeforeLast('/') else ""
                zf.addFolder(File(emptyDirFiles[d]!!.path), p)
            }
            zf.close()
            if (!tmp.renameTo(out)) throw IOException("rename failed")
        } catch (e: ArchiveException) { tmp.delete(); throw e }
        catch (e: Throwable) { tmp.delete(); throw map(e, password != null) }
    }

    // --------------------------------------------------------------- helpers
    private fun open7z(file: File, password: CharArray?): SevenZFile =
        if (password != null) SevenZFile(file, password) else SevenZFile(file)

    private fun tarStream(file: File): InputStream {
        val raw = BufferedInputStream(FileInputStream(file))
        return when (format(file.name)) {
            ArchFormat.TAR_GZ -> GzipCompressorInputStream(raw)
            ArchFormat.TAR_BZ2 -> BZip2CompressorInputStream(raw)
            ArchFormat.TAR_XZ -> XZCompressorInputStream(raw)
            else -> raw
        }
    }

    private fun matches(path: String, selected: Set<String>): Boolean =
        selected.any { path == it || path.startsWith(it.trimEnd('/') + "/") }

    /** Zip-slip protection: the resolved path must stay inside [dest]. */
    private fun safe(dest: File, entry: String): File {
        val f = File(dest, entry)
        val d = dest.canonicalPath
        val c = f.canonicalPath
        if (c != d && !c.startsWith(d + File.separator)) throw ArchiveException(ArchiveException.Kind.UNSAFE, entry)
        return f
    }

    private fun writeOut(i: InputStream, target: File, report: (Int) -> Unit, cancelled: () -> Boolean) {
        FileOutputStream(target).use { o ->
            val buf = ByteArray(64 * 1024)
            while (true) {
                val r = i.read(buf)
                if (r < 0) break
                o.write(buf, 0, r); report(r)
                if (cancelled()) throw ArchiveException(ArchiveException.Kind.CANCELLED)
            }
        }
    }

    private class CountingOut(val o: OutputStream, val report: (Int) -> Unit, val cancelled: () -> Boolean) : OutputStream() {
        override fun write(b: Int) { o.write(b); report(1) }
        override fun write(b: ByteArray, off: Int, len: Int) {
            o.write(b, off, len); report(len)
            if (cancelled()) throw ArchiveException(ArchiveException.Kind.CANCELLED)
        }
    }

    private fun map(e: Throwable, hadPassword: Boolean): ArchiveException {
        val m = (e.message ?: "").lowercase()
        return when {
            e is ArchiveException -> e
            e is net.lingala.zip4j.exception.ZipException && e.type == net.lingala.zip4j.exception.ZipException.Type.WRONG_PASSWORD ->
                ArchiveException(if (hadPassword) ArchiveException.Kind.WRONG_PASSWORD else ArchiveException.Kind.PASSWORD_REQUIRED, e.message, e)
            m.contains("password") || m.contains("encrypted") ->
                ArchiveException(if (hadPassword) ArchiveException.Kind.WRONG_PASSWORD else ArchiveException.Kind.PASSWORD_REQUIRED, e.message, e)
            e is IOException || e is OutOfMemoryError -> ArchiveException(ArchiveException.Kind.IO, e.message, e)
            else -> ArchiveException(ArchiveException.Kind.CORRUPT, e.message, e)
        }
    }
}
