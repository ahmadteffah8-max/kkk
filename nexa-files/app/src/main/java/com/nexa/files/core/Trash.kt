package com.nexa.files.core

import android.content.Context
import com.nexa.files.App
import com.nexa.files.data.TrashEntity
import java.io.File

/** "Recently deleted": files are moved to app-private storage and can be restored. Nothing is deleted automatically. */
object Trash {
    fun dir(c: Context): File = File(c.filesDir, "trash").also { it.mkdirs() }

    suspend fun moveToTrash(c: Context, n: Node): Boolean {
        val f = n.file ?: return false
        val size = Fs.sizeOf(n)
        val id = System.currentTimeMillis().toString() + "_" + (Math.random() * 1000).toInt()
        val target = File(dir(c), id + "_" + f.name)
        val ok = if (f.renameTo(target)) true else {
            val moved = try {
                Fs.copy(c, n, Node.of(dir(c)), {}, { false })?.file?.renameTo(target) == true && f.deleteRecursively()
            } catch (e: Exception) { false }
            moved
        }
        if (ok) App.instance.db.trash().put(TrashEntity(originalPath = f.absolutePath, trashPath = target.absolutePath, name = f.name, isDir = n.isDir, size = size, deletedAt = System.currentTimeMillis()))
        return ok
    }

    suspend fun restore(c: Context, e: TrashEntity): Boolean {
        val src = File(e.trashPath)
        if (!src.exists()) { App.instance.db.trash().remove(e); return false }
        var dest = File(e.originalPath)
        dest.parentFile?.mkdirs()
        if (dest.exists()) {
            val base = dest.nameWithoutExtension
            val ext = if (dest.extension.isNotEmpty()) "." + dest.extension else ""
            var i = 1
            while (File(dest.parentFile, "$base (restored $i)$ext").exists()) i++
            dest = File(dest.parentFile, "$base (restored $i)$ext")
        }
        val ok = src.renameTo(dest) || (Fs.copy(c, Node.of(src), Node.of(dest.parentFile!!), {}, { false }) != null && src.deleteRecursively())
        if (ok) { App.instance.db.trash().remove(e); Media.scan(c, listOf(dest.absolutePath)) }
        return ok
    }

    suspend fun deleteForever(e: TrashEntity) {
        File(e.trashPath).deleteRecursively()
        App.instance.db.trash().remove(e)
    }
}
