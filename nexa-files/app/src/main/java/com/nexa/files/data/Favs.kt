package com.nexa.files.data

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import com.nexa.files.App
import com.nexa.files.core.Node
import java.io.File

object Favs {
    private val dao get() = App.instance.db.favorites()

    suspend fun keys(): Set<String> = dao.keys().toSet()
    suspend fun isFav(n: Node) = dao.has(n.key) > 0

    /** @return true if the node is now a favorite */
    suspend fun toggle(n: Node): Boolean {
        return if (dao.has(n.key) > 0) { dao.remove(n.key); false } else {
            dao.put(FavoriteEntity(n.key, n.name, n.isDir, n.file?.absolutePath, n.doc?.uri?.toString(), n.mime, System.currentTimeMillis()))
            true
        }
    }

    suspend fun remove(key: String) = dao.remove(key)

    fun toNode(c: Context, path: String?, uri: String?, isDir: Boolean): Node? {
        if (path != null) { val f = File(path); return if (f.exists()) Node.of(f) else null }
        if (uri != null) {
            val u = Uri.parse(uri)
            val d = (if (isDir) DocumentFile.fromTreeUri(c, u) else DocumentFile.fromSingleUri(c, u)) ?: return null
            return if (d.exists()) Node.of(d) else null
        }
        return null
    }
}
