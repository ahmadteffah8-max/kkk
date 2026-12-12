package com.nexa.files.core

import android.os.Environment
import android.os.StatFs
import java.io.File
import java.io.FileInputStream
import java.security.MessageDigest

object Scanner {
    const val LARGE_BYTES = 50L * 1024 * 1024

    data class Storage(val total: Long, val free: Long) {
        val used: Long get() = total - free
        val fraction: Float get() = if (total <= 0) 0f else used.toFloat() / total
    }

    fun storage(): Storage {
        val s = StatFs(Environment.getExternalStorageDirectory().path)
        return Storage(s.totalBytes, s.availableBytes)
    }

    private fun skip(f: File): Boolean {
        val p = f.absolutePath
        return p.contains("/Android/data") || p.contains("/Android/obb")
    }

    /** Iterative depth-first walk (no recursion -> no stack overflow on deep trees). */
    fun walk(root: File, showHidden: Boolean = true, cancelled: () -> Boolean = { false }, visit: (File) -> Unit) {
        val stack = ArrayDeque<File>()
        stack.add(root)
        while (stack.isNotEmpty()) {
            if (cancelled()) return
            val d = stack.removeLast()
            val kids = d.listFiles() ?: continue
            for (k in kids) {
                if (!showHidden && k.name.startsWith(".")) continue
                if (k.isDirectory) { if (!skip(k)) stack.add(k); visit(k) }
                else visit(k)
            }
        }
    }

    enum class Filter { ALL, PDF, IMAGE, VIDEO, APK, LARGE }

    fun matches(f: File, q: String, filter: Filter): Boolean {
        if (f.isDirectory) return filter == Filter.ALL && q.isNotEmpty() && f.name.contains(q, true)
        val ext = FileKind.ext(f.name)
        val typeOk = when (filter) {
            Filter.ALL -> true
            Filter.PDF -> ext == "pdf"
            Filter.IMAGE -> ext in FileKind.IMG
            Filter.VIDEO -> ext in FileKind.VID
            Filter.APK -> ext in FileKind.APKS
            Filter.LARGE -> f.length() >= LARGE_BYTES
        }
        if (!typeOk) return false
        if (q.isEmpty()) return filter != Filter.ALL
        // "pdf" or ".pdf" => extension search; otherwise name contains
        val qq = q.trim().lowercase()
        return f.name.lowercase().contains(qq) || (qq.startsWith(".") && ext == qq.removePrefix("."))
    }

    fun search(root: File, q: String, filter: Filter, showHidden: Boolean, limit: Int, cancelled: () -> Boolean, onBatch: (List<File>) -> Unit) {
        val batch = ArrayList<File>()
        var total = 0
        walk(root, showHidden, cancelled) { f ->
            if (total < limit && matches(f, q, filter)) {
                batch.add(f); total++
                if (batch.size >= 40) { onBatch(ArrayList(batch)); batch.clear() }
            }
        }
        if (batch.isNotEmpty()) onBatch(batch)
    }

    fun largeFiles(root: File, top: Int, cancelled: () -> Boolean): List<File> {
        val pq = java.util.PriorityQueue<File>(compareBy { it.length() })
        walk(root, true, cancelled) { f ->
            if (f.isFile && f.length() >= 10L * 1024 * 1024) {
                pq.add(f); if (pq.size > top) pq.poll()
            }
        }
        return pq.sortedByDescending { it.length() }
    }

    fun emptyFolders(root: File, cancelled: () -> Boolean): List<File> {
        val out = ArrayList<File>()
        walk(root, true, cancelled) { f ->
            if (f.isDirectory) { val k = f.listFiles(); if (k != null && k.isEmpty()) out.add(f) }
        }
        return out.sortedBy { it.absolutePath }
    }

    fun categorySizes(root: File, cancelled: () -> Boolean): Map<FileKind, Long> {
        val m = HashMap<FileKind, Long>()
        walk(root, true, cancelled) { f ->
            if (f.isFile) { val k = FileKind.of(f.name, false); m[k] = (m[k] ?: 0L) + f.length() }
        }
        return m
    }

    /** Groups of identical files (same size, same SHA-256). Nothing is ever deleted here. */
    fun duplicates(root: File, cancelled: () -> Boolean): List<List<File>> {
        val bySize = HashMap<Long, MutableList<File>>()
        walk(root, true, cancelled) { f -> if (f.isFile && f.length() >= 10 * 1024) bySize.getOrPut(f.length()) { ArrayList() }.add(f) }
        val result = ArrayList<List<File>>()
        for ((_, group) in bySize) {
            if (cancelled()) break
            if (group.size < 2) continue
            val byHash = HashMap<String, MutableList<File>>()
            for (f in group) {
                val h = try { sha256(f) } catch (e: Exception) { continue }
                byHash.getOrPut(h) { ArrayList() }.add(f)
            }
            byHash.values.filter { it.size > 1 }.forEach { result.add(it.sortedBy { f -> f.lastModified() }) }
        }
        return result.sortedByDescending { it[0].length() * (it.size - 1) }
    }

    private fun sha256(f: File): String {
        val md = MessageDigest.getInstance("SHA-256")
        FileInputStream(f).use { i ->
            val b = ByteArray(64 * 1024)
            while (true) { val r = i.read(b); if (r < 0) break; md.update(b, 0, r) }
        }
        return md.digest().joinToString("") { "%02x".format(it) }
    }

    fun categoryCounts(root: File, showHidden: Boolean, cancelled: () -> Boolean): Map<FileKind, Int> {
        val m = HashMap<FileKind, Int>()
        walk(root, showHidden, cancelled) { f ->
            if (f.isFile) { val k = FileKind.of(f.name, false); m[k] = (m[k] ?: 0) + 1 }
        }
        return m
    }
}
